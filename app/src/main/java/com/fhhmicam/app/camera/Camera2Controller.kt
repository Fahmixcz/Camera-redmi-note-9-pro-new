package com.fhhmicam.app.camera

import android.annotation.SuppressLint
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface
import java.util.concurrent.Executor
import kotlin.math.roundToInt

class StillCapture(val jpeg: ByteArray?, val raw: Image?, val result: TotalCaptureResult)

/** All camera state is confined to [handler]'s thread. */
class Camera2Controller(
    private val manager: CameraManager,
    private val onError: (String) -> Unit,
    private val onSubject: (Subject?) -> Unit,
    private val onTiming: (exposureNs: Long, readoutNs: Long) -> Unit,
) {
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }

    private var generation = 0
    private var safety = 0
    private var dead = false
    private var reopen: () -> Unit = {}
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var lens: Lens? = null
    private var preview: Surface? = null
    private var params = CaptureParams()
    private var fps = Range(30, 30)
    private var video = false
    private var pending: Pending? = null
    private var onPrecaptureDone: (() -> Unit)? = null
    private var sawPrecapture = false
    private var precaptureFrames = 0

    private var lastExposure = 16_666_666L
    private var lastIso = 100
    private var lastTransform: ColorSpaceTransform? = null

    private class Pending(
        val wantsJpeg: Boolean,
        val wantsRaw: Boolean,
        val done: (StillCapture?) -> Unit,
    ) {
        var jpeg: ByteArray? = null
        var raw: Image? = null
        var result: TotalCaptureResult? = null
    }

    @SuppressLint("MissingPermission")
    fun open(lens: Lens, surface: Surface, stillSize: Size?, raw: Boolean, targetFps: Int, params: CaptureParams): Boolean = handler.post {
        closeNow()
        reopen = { open(lens, surface, stillSize, raw, targetFps, this.params) }
        val still = stillSize?.let { if (safety == 0) it else stillSize(lens.jpegSizes, safety) { size -> size.pixels } }
        // An unused RAW stream still costs the HAL memory, and some vendor HALs crash over it.
        val withRaw = still != null && raw && lens.raw && safety == 0
        val current = generation
        this.lens = lens
        this.preview = surface
        this.params = params
        video = still == null
        fps = lens.fpsRanges.filter { it.upper == targetFps }.maxByOrNull { it.lower }
            ?: lens.fpsRanges.filter { it.upper <= targetFps }.maxByOrNull { it.upper * 1000 + it.lower }
            ?: Range(30, 30)
        if (fps.upper < targetFps) onError("${targetFps}fps not offered by this lens, using ${fps.upper}")

        runCatching {
            manager.openCamera(lens.id, executor, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (current != generation) return camera.close()
                    device = camera
                    createSession(camera, current, still, withRaw)
                }

                override fun onDisconnected(camera: CameraDevice) = camera.close()

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (current != generation) return
                    val size = still?.let { "${it.width}x${it.height}" } ?: "video"
                    recover("Kamera ${lens.id} error $error ($size${if (withRaw) " + RAW" else ""})")
                }
            })
        }.onFailure { onError("Cannot open camera ${lens.id}: ${it.message}") }
    }

    /** Reopens with a lighter configuration; once out of options, the next shutter press tries again. */
    private fun recover(problem: String) {
        closeNow()
        if (safety == SAFEST_LEVEL) {
            dead = true
            return onError(problem)
        }
        safety++
        onError("$problem. Membuka ulang, mode aman $safety")
        val current = generation
        // The camera service needs a moment to restart a crashed HAL.
        handler.postDelayed({ if (current == generation) reopen() }, 1_000)
    }

    private fun createSession(camera: CameraDevice, current: Int, stillSize: Size?, withRaw: Boolean) {
        jpegReader?.close()
        rawReader?.close()
        jpegReader = stillSize?.let { reader(it, ImageFormat.JPEG) { image -> onJpeg(image) } }
        rawReader = lens?.rawSize?.takeIf { withRaw }?.let {
            reader(it, ImageFormat.RAW_SENSOR) { image -> onRaw(image) }
        }
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (current != generation) return
                session = s
                startPreview()
            }

            override fun onConfigureFailed(s: CameraCaptureSession) {
                if (current != generation) return
                if (withRaw) createSession(camera, current, stillSize, withRaw = false)
                else recover("Kamera menolak konfigurasi ${stillSize?.width}x${stillSize?.height}")
            }
        }
        // Inside runCatching: the preview surface can be abandoned while the camera is still opening.
        runCatching {
            val outputs = listOfNotNull(preview, jpegReader?.surface, rawReader?.surface).map(::OutputConfiguration)
            camera.createCaptureSession(
                SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor, callback),
            )
        }.onFailure { onError("Session failed: ${it.message}") }
    }

    private fun reader(size: Size, format: Int, onImage: (Image) -> Unit) =
        ImageReader.newInstance(size.width, size.height, format, 2).apply {
            setOnImageAvailableListener({ it.acquireNextImage()?.let(onImage) }, handler)
        }

    fun update(params: CaptureParams): Boolean = handler.post {
        val refocus = params.focusPoint != null && params.focusPoint != this.params.focusPoint
        this.params = params
        startPreview()
        if (refocus && params.manual.focusDiopters == null) trigger(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
    }

    private fun previewBuilder(): CaptureRequest.Builder? {
        val camera = device ?: return null
        val template = if (video) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
        return camera.createCaptureRequest(template).apply {
            addTarget(preview ?: return null)
            apply(this, still = false)
        }
    }

    private fun startPreview() {
        runCatching {
            val request = previewBuilder()?.build() ?: return
            session?.setRepeatingRequest(request, previewCallback, handler)
        }.onFailure { onError("Preview request failed: ${it.message}") }
    }

    private fun trigger(key: CaptureRequest.Key<Int>, value: Int) {
        runCatching {
            val request = previewBuilder()?.apply { set(key, value) }?.build() ?: return
            session?.capture(request, previewCallback, handler)
        }.onFailure { onError("Trigger failed: ${it.message}") }
    }

    private val previewCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            if (params.manual.shutterNs == null && params.manual.iso == null) {
                result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { lastExposure = it }
                result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { lastIso = it }
            }
            if (params.manual.kelvin == null) {
                result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.let { lastTransform = it }
            }
            onTiming(
                result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 16_000_000L,
                result.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW) ?: 0L,
            )
            if (params.detectFaces) onSubject(largestFace(result))
            val waiting = onPrecaptureDone ?: return
            val metering = result.get(CaptureResult.CONTROL_AE_STATE) == CameraMetadata.CONTROL_AE_STATE_PRECAPTURE
            sawPrecapture = sawPrecapture || metering
            // Some HALs never report PRECAPTURE, so give up waiting after a bounded number of frames.
            if ((sawPrecapture && !metering) || ++precaptureFrames > 40) {
                onPrecaptureDone = null
                waiting()
            }
        }
    }

    private fun largestFace(result: TotalCaptureResult): Subject? {
        val lens = lens ?: return null
        val face = result.get(CaptureResult.STATISTICS_FACES)?.maxByOrNull { it.bounds.width() }?.bounds ?: return null
        val crop = cropRegion(lens)
        val sx = (face.exactCenterX() - crop.left) / crop.width()
        val sy = (face.exactCenterY() - crop.top) / crop.height()
        // The inverse of the tap mapping in [metering]; the sensor's x axis runs down the upright frame.
        return Subject(
            x = 1 - sy,
            y = if (lens.sensorOrientation == 270) 1 - sx else sx,
            width = face.height().toFloat() / crop.height(),
            height = face.width().toFloat() / crop.width(),
        )
    }

    private fun apply(builder: CaptureRequest.Builder, still: Boolean) {
        val lens = lens ?: return
        val manual = params.manual
        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        if (params.hdr && lens.hdr) {
            builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_USE_SCENE_MODE)
            builder.set(CaptureRequest.CONTROL_SCENE_MODE, CameraMetadata.CONTROL_SCENE_MODE_HDR)
        }

        val antibanding = params.antibanding.ordinal
        val supported = lens.characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES)
        if (supported?.contains(antibanding) == true) {
            builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, antibanding)
        }
        if (video && params.stabilize) {
            builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON)
        }
        process(builder, lens, still)
        if (lens.hasFlash && params.flash == FlashMode.TORCH) {
            builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_TORCH)
        }

        val faces = lens.characteristics.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)
        if (params.detectFaces && faces?.contains(CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE) == true) {
            builder.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE)
        }

        val manualExposure = lens.manualSensor && (manual.shutterNs != null || manual.iso != null)
        if (manualExposure) {
            var exposure = manual.shutterNs ?: lastExposure
            var iso = manual.iso ?: lastIso
            lens.exposureRange?.let { exposure = it.clamp(exposure) }
            // Multi-second frames would freeze the viewfinder, so preview trades shutter time for gain.
            if (!still && exposure > MAX_PREVIEW_EXPOSURE) {
                iso = (iso * exposure / MAX_PREVIEW_EXPOSURE).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                exposure = MAX_PREVIEW_EXPOSURE
            }
            lens.isoRange?.let { iso = it.clamp(iso) }
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposure)
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            builder.set(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(exposure, 1_000_000_000L / fps.upper))
            if (still && params.flash == FlashMode.ON) {
                builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_SINGLE)
            }
        } else {
            builder.set(CaptureRequest.CONTROL_AE_LOCK, params.exposureLocked)
            if (video && lens.hasFlash && params.flash == FlashMode.ON) {
                builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_TORCH)
            }
            val aeMode = when {
                video || !lens.hasFlash -> CameraMetadata.CONTROL_AE_MODE_ON
                params.flash == FlashMode.ON -> CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                params.flash == FlashMode.AUTO -> CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH
                else -> CameraMetadata.CONTROL_AE_MODE_ON
            }
            builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode)
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps)
            if (lens.evStep > 0f) {
                builder.set(
                    CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                    lens.evRange.clamp((manual.ev / lens.evStep).roundToInt()),
                )
            }
        }

        val region = params.focusPoint?.let { metering(lens, it) }
        if (manual.focusDiopters != null && lens.minFocusDistance > 0f) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, manual.focusDiopters.coerceIn(0f, lens.minFocusDistance))
        } else if (lens.minFocusDistance > 0f) {
            val afMode = when {
                region != null -> CameraMetadata.CONTROL_AF_MODE_AUTO
                video -> CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else -> CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            }
            builder.set(CaptureRequest.CONTROL_AF_MODE, afMode)
        }
        if (region != null) {
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
        }

        val transform = lastTransform
        if (manual.kelvin != null && lens.manualWhiteBalance && transform != null) {
            val (r, g, b) = kelvinToGains(manual.kelvin)
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            builder.set(CaptureRequest.COLOR_CORRECTION_GAINS, RggbChannelVector(r, g, g, b))
            builder.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, transform)
        }

        builder.set(CaptureRequest.SCALER_CROP_REGION, cropRegion(lens))
        if (Build.VERSION.SDK_INT >= 30 && params.zoom < 1f && lens.minZoom < 1f) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, params.zoom.coerceAtLeast(lens.minZoom))
        }
    }

    /** Heavy noise reduction smears texture into the "AI" look, so NATURAL asks for as little as the HAL offers. */
    private fun process(builder: CaptureRequest.Builder, lens: Lens, still: Boolean) {
        fun prefer(key: CaptureRequest.Key<Int>, offered: CameraCharacteristics.Key<IntArray>, vararg modes: Int) {
            val available = lens.characteristics.get(offered) ?: return
            modes.firstOrNull { it in available }?.let { builder.set(key, it) }
        }
        val fast = CameraMetadata.NOISE_REDUCTION_MODE_FAST
        val best = CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY
        val noise = when {
            still && params.processing == Processing.NATURAL ->
                intArrayOf(CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL, fast)
            still && params.processing == Processing.CLEAN -> intArrayOf(best, fast)
            else -> intArrayOf(fast)
        }
        prefer(CaptureRequest.NOISE_REDUCTION_MODE, CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES, *noise)
        // EDGE, SHADING, HOT_PIXEL, aberration and distortion modes share the values FAST = 1, HIGH_QUALITY = 2.
        val edge = if (still && params.processing == Processing.SHARP) best else fast
        prefer(CaptureRequest.EDGE_MODE, CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, edge)
        val optics = if (still) best else fast
        prefer(
            CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
            CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES, optics,
        )
        prefer(CaptureRequest.SHADING_MODE, CameraCharacteristics.SHADING_AVAILABLE_MODES, optics)
        prefer(CaptureRequest.HOT_PIXEL_MODE, CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES, optics)
        if (Build.VERSION.SDK_INT >= 28) {
            prefer(CaptureRequest.DISTORTION_CORRECTION_MODE, CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES, optics)
        }
    }

    private fun cropRegion(lens: Lens): Rect {
        val zoom = params.zoom.coerceIn(1f, maxOf(1f, lens.maxZoom))
        val w = (lens.activeArray.width() / zoom).toInt()
        val h = (lens.activeArray.height() / zoom).toInt()
        val left = (lens.activeArray.width() - w) / 2
        val top = (lens.activeArray.height() - h) / 2
        return Rect(left, top, left + w, top + h)
    }

    /** Maps a tap on the upright portrait viewfinder into sensor coordinates. */
    private fun metering(lens: Lens, point: Pair<Float, Float>): MeteringRectangle {
        val (x, y) = point
        val (sx, sy) = when (lens.sensorOrientation) {
            270 -> (1 - y) to (1 - x)
            else -> y to (1 - x)
        }
        val crop = cropRegion(lens)
        val size = crop.width() / 10
        val left = (crop.left + sx * crop.width() - size / 2).toInt().coerceIn(crop.left, crop.right - size)
        val top = (crop.top + sy * crop.height() - size / 2).toInt().coerceIn(crop.top, crop.bottom - size)
        return MeteringRectangle(left, top, size, size, MeteringRectangle.METERING_WEIGHT_MAX - 1)
    }

    fun capture(format: OutputFormat, jpegOrientation: Int, done: (StillCapture?) -> Unit) = handler.post {
        val lens = lens
        if (dead) reopen()
        if (lens == null || session == null || pending != null) return@post done(null)
        val wantsRaw = format != OutputFormat.JPG && rawReader != null
        val wantsJpeg = format != OutputFormat.RAW || !wantsRaw
        pending = Pending(wantsJpeg, wantsRaw, done)
        val auto = params.manual.shutterNs == null && params.manual.iso == null
        if (auto && lens.hasFlash && (params.flash == FlashMode.ON || params.flash == FlashMode.AUTO)) {
            sawPrecapture = false
            precaptureFrames = 0
            onPrecaptureDone = { shoot(jpegOrientation) }
            trigger(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START)
        } else {
            shoot(jpegOrientation)
        }
    }

    private fun shoot(jpegOrientation: Int) {
        val request = pending ?: return
        runCatching {
            val builder = device!!.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            if (request.wantsJpeg) builder.addTarget(jpegReader!!.surface)
            if (request.wantsRaw) builder.addTarget(rawReader!!.surface)
            apply(builder, still = true)
            builder.set(CaptureRequest.JPEG_QUALITY, params.jpegQuality.toByte())
            builder.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)
            session!!.capture(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                    request.result = result
                    deliver()
                }

                override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, failure: CaptureFailure) =
                    abort()

                override fun onCaptureBufferLost(s: CameraCaptureSession, r: CaptureRequest, target: Surface, frame: Long) =
                    abort()
            }, handler)
        }.onFailure {
            onError("Capture failed: ${it.message}")
            abort()
        }
    }

    private fun onJpeg(image: Image) {
        image.use {
            val buffer = it.planes[0].buffer
            pending?.jpeg = ByteArray(buffer.remaining()).also(buffer::get)
        }
        deliver()
    }

    private fun onRaw(image: Image) {
        val request = pending ?: return image.close()
        request.raw = image
        deliver()
    }

    private fun deliver() {
        val request = pending ?: return
        val result = request.result ?: return
        if (request.wantsJpeg && request.jpeg == null) return
        if (request.wantsRaw && request.raw == null) return
        pending = null
        request.done(StillCapture(request.jpeg, request.raw, result))
    }

    private fun abort() {
        val request = pending ?: return
        pending = null
        onPrecaptureDone = null
        request.raw?.close()
        request.done(null)
    }

    fun close() = handler.post { closeNow() }

    private fun closeNow() {
        dead = false
        generation++
        abort()
        runCatching { device?.close() }
        jpegReader?.close()
        rawReader?.close()
        device = null
        session = null
        jpegReader = null
        rawReader = null
    }

    fun release() {
        close()
        thread.quitSafely()
    }

    private companion object {
        const val MAX_PREVIEW_EXPOSURE = 100_000_000L
    }
}
