package com.fhhmicam.app

import com.fhhmicam.app.camera.alignment
import com.fhhmicam.app.camera.PortraitLight
import android.app.Application
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.SurfaceTexture
import android.hardware.SensorManager
import android.hardware.camera2.CameraManager
import android.media.MediaActionSound
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.fhhmicam.app.camera.Aspect
import com.fhhmicam.app.camera.Camera2Controller
import com.fhhmicam.app.camera.CameraLensManager
import com.fhhmicam.app.camera.CaptureMode
import com.fhhmicam.app.camera.CaptureParams
import com.fhhmicam.app.camera.ColorProfile
import com.fhhmicam.app.camera.DngSaver
import com.fhhmicam.app.camera.DocumentFilter
import com.fhhmicam.app.camera.FlashMode
import com.fhhmicam.app.camera.Lens
import com.fhhmicam.app.camera.LensKind
import com.fhhmicam.app.camera.Look
import com.fhhmicam.app.camera.LIVE_HALF_US
import com.fhhmicam.app.camera.DeviceAudioService
import com.fhhmicam.app.camera.LivePhotoEngine
import com.fhhmicam.app.camera.ManualControls
import com.fhhmicam.app.camera.OutputFormat
import com.fhhmicam.app.camera.StillCapture
import com.fhhmicam.app.camera.VideoRecorderEngine
import com.fhhmicam.app.camera.VideoSpec
import com.fhhmicam.app.camera.captureName
import com.fhhmicam.app.camera.findDocument
import com.fhhmicam.app.camera.motionPhoto
import com.fhhmicam.app.camera.pixels
import com.fhhmicam.app.gl.CameraGLRenderer
import com.fhhmicam.app.gl.Effect
import com.fhhmicam.app.sensors.OrientationMonitor
import com.fhhmicam.app.sensors.Stabilizer
import com.fhhmicam.app.ui.Prefs
import com.fhhmicam.app.ui.SettingsStore
import com.fhhmicam.app.ui.next
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class UiState(
    val prefs: Prefs = Prefs(),
    val lenses: List<Lens> = emptyList(),
    val lensKind: LensKind = LensKind.MAIN,
    val mode: CaptureMode = CaptureMode.PHOTO,
    val zoom: Float = 1f,
    val manual: ManualControls = ManualControls(),
    val flash: FlashMode = FlashMode.OFF,
    val hdr: Boolean = false,
    val timerSeconds: Int = 0,
    val fullRes: Boolean = false,
    val focusPoint: Pair<Float, Float>? = null,
    val exposureLocked: Boolean = false,
    val countdown: Int = 0,
    val busy: Boolean = false,
    val progress: Float? = null,
    val recordingSeconds: Int? = null,
    val lastMedia: Uri? = null,
    val message: String? = null,
    val shots: Int = 0,
    val readoutMs: Int? = null,
    val paused: Boolean = false,
    /** Whether Android has granted the capture of the phone's own sound; it has to be asked again every start. */
    val deviceAudio: Boolean = false,
) {
    val lens get() = lenses.firstOrNull { it.kind == lensKind }
    val recording get() = recordingSeconds != null
    val viewfinderAspect
        get() = when {
            mode.video -> Aspect.R16_9
            mode == CaptureMode.SQUARE -> Aspect.R1_1
            else -> prefs.aspect
        }
    val activeVideoSpec
        get() = when (mode) {
            CaptureMode.SLOMO -> VideoSpec.FHD60
            CaptureMode.TIMELAPSE -> VideoSpec.FHD60
            else -> prefs.videoSpec
        }
    val effect: Effect?
        get() {
            val (x, y) = focusPoint ?: (0.5f to 0.45f)
            val bokeh = mode == CaptureMode.PORTRAIT || mode == CaptureMode.CINEMA
            if (!bokeh && !prefs.tiltShift) return null
            // Wider apertures spread the blur samples further apart.
            val blur = if (bokeh) 6f / sqrt(prefs.aperture) else 2.5f
            val light = if (mode == CaptureMode.PORTRAIT) prefs.portraitLight else PortraitLight.NATURAL
            return Effect(!bokeh, x, y, blur, smooth = mode == CaptureMode.PORTRAIT && prefs.beauty, light)
        }
    val look
        get() = if (mode == CaptureMode.TREND) prefs.trend else Look.NONE

    /** The gyro stabiliser covers the back camera; the front one keeps the driver's video EIS. */
    val softStabilized
        get() = prefs.stabilize && lens?.isFront == false && (mode.video || mode == CaptureMode.PHOTO && (prefs.live || recording))

    val manualFocusActive get() = manual.focusDiopters != null && (mode == CaptureMode.PRO || mode == CaptureMode.MACRO)

    val params: CaptureParams
        get() {
            val effective = when (mode) {
                CaptureMode.PRO -> manual
                CaptureMode.MACRO -> ManualControls(focusDiopters = manual.focusDiopters, ev = manual.ev)
                else -> ManualControls(ev = manual.ev)
            }
            return CaptureParams(
                effective, flash, hdr && mode == CaptureMode.PHOTO, zoom, focusPoint, exposureLocked,
                prefs.antibanding, prefs.jpegQuality, prefs.stabilize && !softStabilized,
                detectFaces = mode == CaptureMode.PORTRAIT || mode == CaptureMode.CINEMA,
            )
        }
}

private const val PLAYBACK_FPS = 30
private const val BOOTH_SHOTS = 4

private data class LiveConfig(val preview: Size, val lensId: String, val unmirror: Boolean, val sound: Boolean)

private data class SessionConfig(val lensId: String, val preview: Size, val still: Size?, val raw: Boolean, val fps: Int)

class CameraViewModel(application: Application) : AndroidViewModel(application) {
    private val context: Context get() = getApplication()

    val state = MutableStateFlow(UiState())
    private val settings = SettingsStore(application)

    val renderer = CameraGLRenderer()
    private val orientation = OrientationMonitor(application.getSystemService(SensorManager::class.java))
    private val stabilizer = Stabilizer(application.getSystemService(SensorManager::class.java))
    val tilt = orientation.tilt.asStateFlow()
    private val manager = application.getSystemService(CameraManager::class.java)
    private val controller = Camera2Controller(manager, ::report, { renderer.face = it }) { exposure, readout ->
        stabilizer.timing(exposure, readout)
        val millis = (readout / 1_000_000).toInt().takeIf { it > 0 }
        if (millis != state.value.readoutMs) state.update { it.copy(readoutMs = millis) }
    }
    private val saver = DngSaver(application)
    private val sound = MediaActionSound()

    /** Album or settings is in front, so the volume keys must not take pictures. */
    var covered = false

    private var surface: Surface? = null
    private var session: SessionConfig? = null
    private var recorder: VideoRecorderEngine? = null
    private var live: LivePhotoEngine? = null
    private var liveConfig: LiveConfig? = null
    private var recordingClock: Job? = null
    private var countdown: Job? = null
    private var messageTimeout: Job? = null

    init {
        renderer.onSurfaceReady = { texture: SurfaceTexture ->
            viewModelScope.launch {
                surface?.release()
                surface = Surface(texture)
                session = null
                // A new GL surface has forgotten the encoder, so the Live engine has to be attached again.
                stopLive()
                sync()
            }
        }
        viewModelScope.launch {
            DeviceAudioService.projection.collect { granted -> state.update { it.copy(deviceAudio = granted != null) } }
        }
        viewModelScope.launch {
            val stored = settings.load()
            state.update { it.copy(prefs = stored) }
            launch { state.map { it.prefs }.distinctUntilChanged().drop(1).collect(settings::save) }
            val (lenses, latest) = withContext(Dispatchers.IO) { CameraLensManager(manager).probe() to latestMedia() }
            state.update { it.copy(lenses = lenses, lastMedia = latest) }
            if (lenses.isEmpty()) report("Kamera tidak ditemukan")
            sync()
        }
    }

    fun resume() = orientation.start()

    fun pause() {
        orientation.stop()
        stabilizer.stop()
        countdown?.cancel()
        state.update { it.copy(countdown = 0) }
        stopRecording()
        stopLive()
        controller.close()
        session = null
        surface?.release()
        surface = null
    }

    override fun onCleared() {
        DeviceAudioService.stop(context)
        controller.release()
        stabilizer.release()
        sound.release()
    }

    /** Settings are frozen while a frame is in flight or the encoder is running. */
    private fun change(transform: (UiState) -> UiState) {
        val current = state.value
        if (current.busy || current.recording || current.countdown > 0) return
        state.value = transform(current)
        sync()
    }

    /** Controls that stay live during recording because they never rebuild the session. */
    private fun adjust(transform: (UiState) -> UiState) {
        state.update(transform)
        sync()
    }

    fun setMode(mode: CaptureMode) = change { s ->
        val lens = when {
            mode == CaptureMode.MACRO -> LensKind.MACRO
            s.mode == CaptureMode.MACRO -> LensKind.MAIN
            else -> s.lensKind
        }
        if (mode == CaptureMode.SLOMO && s.lens?.fpsRanges?.none { it.upper >= 60 } != false) {
            report("Lensa ini tidak punya aliran 60fps")
            s
        } else if (s.lenses.none { it.kind == lens }) {
            report("Lensa ${lens.label} tidak dibuka oleh firmware")
            s
        } else {
            s.copy(mode = mode, lensKind = lens, zoom = 1f, focusPoint = null, exposureLocked = false, manual = s.manual.copy(focusDiopters = null))
        }
    }

    fun selectLens(kind: LensKind, zoom: Float = 1f) {
        if (kind == LensKind.MACRO) return setMode(CaptureMode.MACRO)
        change {
            it.copy(
                lensKind = kind, zoom = zoom, focusPoint = null, exposureLocked = false, fullRes = false,
                mode = if (it.mode == CaptureMode.MACRO) CaptureMode.PHOTO else it.mode,
                manual = it.manual.copy(focusDiopters = null),
            )
        }
    }

    fun focusAt(x: Float, y: Float) = adjust {
        it.copy(focusPoint = x to y, exposureLocked = false, manual = it.manual.copy(focusDiopters = null))
    }

    /** Metering needs a moment to settle on the new point before the exposure is frozen there. */
    fun lockFocus(x: Float, y: Float) {
        focusAt(x, y)
        viewModelScope.launch {
            delay(800)
            if (state.value.focusPoint == x to y) adjust { it.copy(exposureLocked = true) }
        }
    }

    fun setManual(manual: ManualControls) = adjust { it.copy(manual = manual) }
    fun pinch(factor: Float) = adjust {
        it.copy(zoom = (it.zoom * factor).coerceIn(it.lens?.minZoom ?: 1f, minOf(8f, it.lens?.maxZoom ?: 1f).coerceAtLeast(1f)))
    }

    fun stepMode(step: Int) {
        val mode = state.value.mode
        val bar = CaptureMode.entries.filter { it.primary || it == mode }
        bar.getOrNull(bar.indexOf(mode) + step)?.let(::setMode)
    }

    fun setEv(ev: Float) = adjust { it.copy(manual = it.manual.copy(ev = ev)) }

    fun cycleFlash() = adjust { it.copy(flash = FlashMode.entries.next(it.flash)) }

    fun toggleHdr() {
        if (state.value.lens?.hdr != true) return report("Lensa ini tidak menyediakan HDR")
        adjust { it.copy(hdr = !it.hdr) }
    }

    fun cycleFormat() {
        val s = state.value
        if (s.lens?.raw != true) return report("Lensa ini tidak menyediakan RAW")
        setPrefs(s.prefs.copy(format = OutputFormat.entries.next(s.prefs.format)))
    }

    fun setTimer(seconds: Int) = change { it.copy(timerSeconds = seconds) }

    fun toggleFullRes() {
        if (state.value.lens?.fullResSize == null) return report("Firmware ini tidak membuka 64MP untuk aplikasi lain")
        change { it.copy(fullRes = !it.fullRes) }
    }

    fun setPrefs(prefs: Prefs) {
        val old = state.value.prefs
        val rebuilds = prefs.aspect != old.aspect || prefs.videoSpec != old.videoSpec
        if (rebuilds) change { it.copy(prefs = prefs) } else adjust { it.copy(prefs = prefs) }
    }

    fun wantThumbnails(wanted: Boolean) {
        renderer.wantThumbnails = wanted
        renderer.requestRender()
    }

    /** Grabs the graded preview frame, so it has video resolution and never interrupts the recording. */
    fun snapshot() {
        click()
        state.update { it.copy(shots = it.shots + 1) }
        renderer.snapshot { bitmap ->
            viewModelScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { saver.saveJpeg(captureName(), encode(bitmap, state.value.prefs.jpegQuality)) }
                }
                result.exceptionOrNull()?.let { report("Gagal menyimpan: ${it.message}") }
                state.update { it.copy(lastMedia = result.getOrNull() ?: it.lastMedia) }
            }
        }
    }

    private fun click() {
        if (state.value.prefs.shutterSound) sound.play(MediaActionSound.SHUTTER_CLICK)
    }

    private fun sessionConfig(s: UiState): SessionConfig? {
        val lens = s.lens ?: return null
        if (s.mode.video) {
            val spec = s.activeVideoSpec
            val wanted = Size(spec.width, spec.height)
            val size = wanted.takeIf { it in lens.previewSizes } ?: previewSize(lens, 16f / 9f)
            return SessionConfig(lens.id, size, null, false, if (s.mode == CaptureMode.TIMELAPSE) 30 else spec.fps)
        }
        val ratio = if (s.viewfinderAspect == Aspect.R16_9) 16f / 9f else 4f / 3f
        val still = lens.fullResSize.takeIf { s.fullRes && (s.mode == CaptureMode.PHOTO || s.mode == CaptureMode.PRO) } ?: lens.binnedSize
        return SessionConfig(lens.id, previewSize(lens, ratio), still, s.prefs.format != OutputFormat.JPG, 30)
    }

    private fun previewSize(lens: Lens, ratio: Float): Size =
        lens.previewSizes.filter { it.width <= 1920 && abs(it.width.toFloat() / it.height - ratio) < 0.02f }
            .maxByOrNull { it.pixels } ?: lens.previewSizes.filter { it.width <= 1920 }.maxBy { it.pixels }

    private fun sync() {
        val s = state.value
        renderer.profile = s.prefs.profile
        renderer.look = s.look
        renderer.zebra = s.prefs.zebra.threshold
        renderer.falseColor = s.prefs.falseColor
        renderer.metering = s.prefs.histogram || s.mode == CaptureMode.PRO
        renderer.effect = s.effect
        if (!s.params.detectFaces) renderer.face = null
        renderer.scanning = s.mode == CaptureMode.DOCUMENT
        if (!renderer.scanning) renderer.document.value = null
        renderer.peaking = s.prefs.peaking || s.manualFocusActive || s.mode == CaptureMode.MACRO
        val lens = s.lens
        renderer.stabilizer = if (s.softStabilized && lens != null) {
            stabilizer.apply { start(lens.characteristics, s.zoom, s.prefs.stabilizerLevel, s.prefs.rollingShutter) }
        } else {
            stabilizer.stop()
            null
        }
        renderer.requestRender()
        val surface = surface ?: return
        val config = sessionConfig(s) ?: return
        if (config == session) {
            controller.update(s.params)
        } else {
            session = config
            renderer.setBufferSize(config.preview)
            controller.open(s.lens!!, surface, config.still, config.raw, config.fps, s.params)
        }
        syncLive(s, config.preview)
    }

    private fun syncLive(s: UiState, preview: Size) {
        // A QuickTake holds the only encoder surface.
        if (recorder != null) return
        val lens = s.lens ?: return
        val sound = s.prefs.micAudio && microphoneGranted()
        val wanted = LiveConfig(preview, lens.id, lens.isFront && !s.prefs.mirrorFront, sound)
            .takeIf { s.prefs.live && s.mode == CaptureMode.PHOTO }
        if (wanted == liveConfig) return
        stopLive()
        // Remembered even if the encoder fails, so every later sync does not retry it.
        liveConfig = wanted
        if (wanted == null) return
        // A full preview-size encode is wasted on a 3 s clip and heats the phone.
        val scale = minOf(1f, 1440f / maxOf(preview.width, preview.height))
        val width = (preview.width * scale).toInt() and 15.inv()
        val height = (preview.height * scale).toInt() and 15.inv()
        runCatching { LivePhotoEngine(width, height, sound) }
            .onSuccess {
                live = it
                renderer.startEncoding(it.surface, width, height, wanted.unmirror, 0, 0)
            }
            .onFailure { report("Live Photo tidak tersedia: ${it.message}") }
    }

    private fun stopLive() {
        liveConfig = null
        val engine = live ?: return
        live = null
        renderer.stopEncoding()
        engine.release()
    }

    private fun microphoneGranted() =
        context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Waits for the second half of the clip, then turns the saved JPEG into a motion photo. */
    private fun attachClip(engine: LivePhotoEngine, photo: Uri, shutterUs: Long, hint: Int) {
        viewModelScope.launch {
            // Stabilised frames reach the encoder late by the time they were held back.
            val heldMs = (renderer.stabilizer?.delayNs ?: 0) / 1_000_000
            delay(((shutterUs + LIVE_HALF_US - System.nanoTime() / 1000) / 1000 + 700 + heldMs).coerceAtLeast(0))
            withContext(Dispatchers.IO) {
                val clip = File.createTempFile("live", ".mp4", context.cacheDir)
                runCatching {
                    val stillUs = engine.clip(shutterUs, hint, clip)
                    saver.rewrite(photo, motionPhoto(saver.read(photo), clip.readBytes(), stillUs))
                }.also { clip.delete() }
            }.onFailure {
                Log.w("FhhmiCam", "Live clip", it)
                report("Klip Live gagal: ${it.message}")
            }
        }
    }

    private fun videoHint(lens: Lens) = (90 + (if (lens.isFront) -1 else 1) * orientation.rotation + 360) % 360

    fun selectWide() {
        val lenses = state.value.lenses
        val main = lenses.firstOrNull { it.kind == LensKind.MAIN } ?: return
        when {
            lenses.any { it.kind == LensKind.ULTRAWIDE } -> selectLens(LensKind.ULTRAWIDE)
            main.minZoom < 1f -> selectLens(LensKind.MAIN, main.minZoom)
            else -> report("HP ini tidak membuka lensa ultrawide untuk aplikasi lain")
        }
    }

    fun shutter(burst: Boolean = false, minTimer: Int = 0) {
        val s = state.value
        when {
            s.recording -> stopRecording()
            s.busy -> Unit
            s.countdown > 0 -> {
                countdown?.cancel()
                state.update { it.copy(countdown = 0) }
            }
            s.mode.video -> startRecording()
            else -> countdown = viewModelScope.launch {
                for (second in maxOf(s.timerSeconds, minTimer) downTo 1) {
                    state.update { it.copy(countdown = second) }
                    delay(1000)
                }
                state.update { it.copy(countdown = 0) }
                val now = state.value
                if (now.mode == CaptureMode.TREND && now.prefs.trend == Look.BOOTH) photoBooth()
                else takePhoto(if (burst) CaptureMode.BURST else now.mode)
            }
        }
    }

    /** Holding the shutter in FOTO records until it is let go, as on the iPhone. */
    fun quickTake(): Boolean {
        val s = state.value
        if (s.mode != CaptureMode.PHOTO || s.busy || s.recording || s.countdown > 0) return false
        stopLive()
        startRecording()
        sync()
        return recorder != null
    }

    fun endQuickTake() {
        stopRecording()
        sync()
    }

    fun togglePause() {
        val engine = recorder ?: return
        val paused = !state.value.paused
        engine.setPaused(paused)
        renderer.paused = paused
        state.update { it.copy(paused = paused) }
    }

    private fun takePhoto(kind: CaptureMode) {
        val s = state.value
        val lens = s.lens ?: return
        val rotation = stillRotation(lens)
        state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val stacking = kind == CaptureMode.NIGHT || kind == CaptureMode.TRAILS
            var stack: Bitmap? = null
            var first: ByteArray? = null
            val frames = if (kind == CaptureMode.NIGHT) s.prefs.nightTime.frames else kind.frames
            for (frame in 1..frames) {
                if (frames > 1) {
                    report("${kind.label} $frame/$frames" + if (stacking) ", tahan perangkat" else "")
                    state.update { it.copy(progress = frame.toFloat() / frames) }
                }
                if (frame == 1 || !stacking) click()
                state.update { it.copy(shots = it.shots + 1) }
                val clip = live?.takeIf { kind == CaptureMode.PHOTO && s.prefs.format != OutputFormat.RAW }
                val shutterUs = System.nanoTime() / 1000
                val hint = videoHint(lens)
                val capture = capture(if (frames > 1) OutputFormat.JPG else s.prefs.format, rotation)
                if (capture == null) {
                    report("Pengambilan gagal")
                    break
                }
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        if (stacking) {
                            val jpeg = capture.jpeg!!
                            if (first == null) first = jpeg
                            stack = blend(stack, jpeg, frame, kind)
                            null
                        } else {
                            save(s, lens, capture, rotation, frames > 1, clip != null)
                        }
                    }
                }
                result.exceptionOrNull()?.let { report("Gagal menyimpan: ${it.message}") }
                result.getOrNull()?.let { uri ->
                    state.update { it.copy(lastMedia = uri) }
                    if (clip != null) attachClip(clip, uri, shutterUs, hint)
                }
                if (result.isFailure) break
            }
            stack?.let { bitmap ->
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val jpeg = first!!
                        saveJpeg(captureName(), encode(finish(bitmap, s, exifRotation(jpeg)), s.prefs.jpegQuality), jpeg)
                    }
                }
                result.exceptionOrNull()?.let { report("Gagal menyimpan: ${it.message}") }
                state.update { it.copy(lastMedia = result.getOrNull() ?: it.lastMedia) }
            }
            state.update { it.copy(busy = false, progress = null) }
        }
    }

    /** Four frames, three seconds apart, printed as one vertical strip. */
    private fun photoBooth() {
        val s = state.value
        val lens = s.lens ?: return
        val rotation = stillRotation(lens)
        state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val frames = mutableListOf<Bitmap>()
            var exif: ByteArray? = null
            for (shot in 1..BOOTH_SHOTS) {
                for (second in (if (shot == 1) 0 else 3) downTo 1) {
                    state.update { it.copy(countdown = second) }
                    delay(1000)
                }
                state.update { it.copy(countdown = 0, shots = it.shots + 1) }
                click()
                val jpeg = capture(OutputFormat.JPG, rotation)?.jpeg ?: break
                exif = jpeg
                frames += withContext(Dispatchers.IO) {
                    val small = BitmapFactory.Options().apply { inSampleSize = 4 }
                    finish(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, small), s, exifRotation(jpeg), stamped = false)
                }
            }
            if (frames.size == BOOTH_SHOTS) {
                val result = withContext(Dispatchers.IO) {
                    runCatching { saveJpeg(captureName(), encode(strip(frames), s.prefs.jpegQuality), exif!!) }
                }
                result.exceptionOrNull()?.let { report("Gagal menyimpan: ${it.message}") }
                state.update { it.copy(lastMedia = result.getOrNull() ?: it.lastMedia) }
            } else {
                report("Photobooth batal, pengambilan gagal")
            }
            state.update { it.copy(busy = false) }
        }
    }

    private fun strip(frames: List<Bitmap>): Bitmap {
        val width = frames.first().width
        val border = width / 20
        val height = frames.sumOf { it.height + border } + border * 4
        val output = Bitmap.createBitmap(width + border * 2, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawColor(Color.WHITE)
        var top = border
        frames.forEach {
            canvas.drawBitmap(it, border.toFloat(), top.toFloat(), null)
            top += it.height + border
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.DKGRAY
            textSize = border * 1.2f
            textAlign = Paint.Align.CENTER
        }
        val date = SimpleDateFormat("dd.MM.yyyy", Locale.US).format(Date())
        canvas.drawText("fhhmi cam  ·  $date", output.width / 2f, top + border * 2f, paint)
        return output
    }

    private fun stillRotation(lens: Lens) =
        (lens.sensorOrientation + (if (lens.isFront) -1 else 1) * orientation.rotation + 360) % 360

    private suspend fun capture(format: OutputFormat, rotation: Int): StillCapture? =
        suspendCoroutine { continuation -> controller.capture(format, rotation) { continuation.resume(it) } }

    /** NIGHT keeps a running mean to average out noise; TRAILS keeps the brightest value of every pixel. */
    private fun blend(stack: Bitmap?, jpeg: ByteArray, frame: Int, mode: CaptureMode): Bitmap {
        val options = BitmapFactory.Options().apply { inMutable = true }
        val next = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        if (stack == null) return next
        val paint = Paint().apply {
            if (mode == CaptureMode.TRAILS) xfermode = PorterDuffXfermode(PorterDuff.Mode.LIGHTEN)
            else alpha = 255 / frame
        }
        var dx = 0f
        var dy = 0f
        if (mode == CaptureMode.NIGHT) {
            // Handheld frames drift; lining them up keeps the average from turning soft.
            val width = 192
            val height = width * stack.height / stack.width
            val shift = alignment(luma(stack, width, height), luma(next, width, height), width, height, 8)
            dx = shift.first * stack.width / width.toFloat()
            dy = shift.second * stack.height / height.toFloat()
        }
        Canvas(stack).drawBitmap(next, dx, dy, paint)
        next.recycle()
        return stack
    }

    private fun luma(bitmap: Bitmap, width: Int, height: Int): IntArray {
        val small = Bitmap.createScaledBitmap(bitmap, width, height, true)
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        if (small !== bitmap) small.recycle()
        return IntArray(pixels.size) { Color.red(pixels[it]) * 54 + Color.green(pixels[it]) * 183 + Color.blue(pixels[it]) * 19 shr 8 }
    }

    private fun save(s: UiState, lens: Lens, capture: StillCapture, rotation: Int, series: Boolean, motion: Boolean): Uri? {
        val name = captureName()
        var latest: Uri? = null
        capture.raw.use { raw ->
            if (raw != null) latest = saver.saveDng(name, lens.characteristics, capture.result, raw, rotation)
        }
        capture.jpeg?.let {
            val edited = process(it, s)
            latest = saveJpeg(if (motion) "${name}MP" else name, edited ?: it, it)
        }
        if (!series && s.prefs.format != OutputFormat.JPG && capture.raw == null) {
            report("RAW tidak tersedia, hanya JPG")
        }
        return latest
    }

    private fun saveJpeg(name: String, bytes: ByteArray, original: ByteArray): Uri {
        val uri = saver.saveJpeg(name, bytes)
        if (bytes !== original) saver.copyExif(original, uri)
        return uri
    }

    /** Returns the edited JPEG, or null when the HAL's original should be kept as is. */
    private fun process(jpeg: ByteArray, s: UiState): ByteArray? {
        val prefs = s.prefs
        val plain = prefs.profile == ColorProfile.NATURAL && s.viewfinderAspect == Aspect.R4_3 &&
            !s.mirrored && watermark(prefs).isEmpty() && s.effect == null && s.mode != CaptureMode.DOCUMENT
        if (plain && s.look == Look.NONE) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        // Three 32-bit copies of a 64 MP frame do not fit in the app heap.
        if (bounds.outWidth.toLong() * bounds.outHeight > 40_000_000) {
            if (!plain) report("64MP disimpan apa adanya, tanpa efek atau potong")
            return null
        }
        val source = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        return encode(finish(source, s, exifRotation(jpeg)), prefs.jpegQuality)
    }

    /** Degrees still needed to stand the pixels upright; some HALs rotate the pixels and report 0. */
    private fun exifRotation(jpeg: ByteArray) = ExifInterface(ByteArrayInputStream(jpeg)).rotationDegrees

    private fun finish(source: Bitmap, s: UiState, rotation: Int, stamped: Boolean = true): Bitmap {
        val portrait = s.viewfinderAspect.portrait
        val ratio = if (source.width >= source.height) 1 / portrait else portrait
        val width = minOf(source.width, (source.height * ratio).roundToInt())
        val height = minOf(source.height, (source.width / ratio).roundToInt())
        val upright = Matrix().apply {
            postRotate(rotation.toFloat())
            if (s.mirrored) postScale(-1f, 1f)
        }
        var picture = Bitmap.createBitmap(
            source, (source.width - width) / 2, (source.height - height) / 2, width, height, upright, true,
        )
        if (s.mode == CaptureMode.DOCUMENT) picture = scanDocument(picture, s.prefs.documentFilter)
        if (s.prefs.profile != ColorProfile.NATURAL || s.effect != null || s.look != Look.NONE) {
            picture = renderer.gradeStill(picture, s.look) ?: picture.also { report("Efek tidak bisa diterapkan") }
        }
        if (!stamped) return picture
        if (s.look.dated) picture = dateStamp(picture)
        return stamp(picture, watermark(s.prefs))
    }

    private fun scanDocument(photo: Bitmap, filter: DocumentFilter): Bitmap {
        val small = Bitmap.createScaledBitmap(photo, 240, 240 * photo.height / photo.width, true)
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        val luma = IntArray(pixels.size) {
            val c = pixels[it]
            Color.red(c) * 54 + Color.green(c) * 183 + Color.blue(c) * 19 shr 8
        }
        val found = findDocument(luma, small.width, small.height)
        if (found == null) report("Tepi dokumen tidak ditemukan, disimpan utuh")
        val scale = photo.width.toFloat() / small.width
        val c = found?.let { FloatArray(8) { i -> it[i] * scale } }
        val w = c?.let { maxOf(hypot(it[2] - it[0], it[3] - it[1]), hypot(it[4] - it[6], it[5] - it[7])).toInt() }
            ?: photo.width
        val h = c?.let { maxOf(hypot(it[6] - it[0], it[7] - it[1]), hypot(it[4] - it[2], it[5] - it[3])).toInt() }
            ?: photo.height
        val output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val flatten = Matrix()
        if (c != null) flatten.setPolyToPoly(c, 0, floatArrayOf(0f, 0f, w.toFloat(), 0f, w.toFloat(), h.toFloat(), 0f, h.toFloat()), 0, 4)
        val colors = ColorMatrix()
        if (filter != DocumentFilter.ORIGINAL) {
            val contrast = if (filter == DocumentFilter.MONO) 1.8f else 1.25f
            if (filter == DocumentFilter.MONO) colors.setSaturation(0f)
            val lift = 128 * (1 - contrast) + 12
            colors.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, lift,
                        0f, contrast, 0f, 0f, lift,
                        0f, 0f, contrast, 0f, lift,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                ),
            )
        }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(colors) }
        Canvas(output).drawBitmap(photo, flatten, paint)
        return output
    }

    private fun watermark(prefs: Prefs): String = listOfNotNull(
        "fhhmi cam".takeIf { prefs.watermarkDevice },
        prefs.watermarkText.trim().ifEmpty { null },
        SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US).format(Date()).takeIf { prefs.watermarkTime },
    ).joinToString("  ·  ")

    private fun stamp(source: Bitmap, text: String): Bitmap {
        if (text.isEmpty()) return source
        val output = if (source.isMutable) source else source.copy(Bitmap.Config.ARGB_8888, true)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = minOf(output.width, output.height) * 0.032f
            setShadowLayer(textSize * 0.15f, 0f, 0f, Color.BLACK)
        }
        Canvas(output).drawText(text, paint.textSize, output.height - paint.textSize, paint)
        return output
    }

    /** The orange corner date of 2000s compact cameras. */
    private fun dateStamp(source: Bitmap): Bitmap {
        val output = if (source.isMutable) source else source.copy(Bitmap.Config.ARGB_8888, true)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 140, 30)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = minOf(output.width, output.height) * 0.04f
            textAlign = Paint.Align.RIGHT
            setShadowLayer(textSize * 0.2f, 0f, 0f, Color.rgb(160, 40, 0))
        }
        val date = SimpleDateFormat("''yy MM dd", Locale.US).format(Date())
        Canvas(output).drawText(date, output.width - paint.textSize, output.height - paint.textSize * 2.4f, paint)
        return output
    }

    private val UiState.mirrored get() = prefs.mirrorFront && lens?.isFront == true

    private fun encode(bitmap: Bitmap, quality: Int): ByteArray =
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

    private fun startRecording() {
        val s = state.value
        val lens = s.lens ?: return
        val size = session?.preview ?: return
        val hint = videoHint(lens)
        val silent = s.mode == CaptureMode.SLOMO || s.mode == CaptureMode.TIMELAPSE
        val audible = !silent && microphoneGranted()
        val playback = DeviceAudioService.projection.value.takeIf { audible }
        val engine = VideoRecorderEngine(context)
        val fps = if (silent) PLAYBACK_FPS else s.prefs.videoSpec.fps
        runCatching {
            engine.start(
                size.width, size.height, fps, s.prefs.bitrateMbps * 1_000_000, hint, s.prefs.hevc,
                withMic = audible && s.prefs.micAudio, playback = playback,
            )
        }.onSuccess { input ->
            recorder = engine
            renderer.startEncoding(
                input, size.width, size.height, unmirror = lens.isFront && !s.prefs.mirrorFront,
                intervalNs = if (s.mode == CaptureMode.TIMELAPSE) s.prefs.lapseMillis * 1_000_000L else 0,
                stepNs = if (silent) 1_000_000_000L / PLAYBACK_FPS else 0,
            )
            if (size.height != s.activeVideoSpec.height) report("Merekam ${size.width}x${size.height}")
            val wanted = s.prefs.micAudio || s.deviceAudio
            if (!silent && wanted && !audible) report("Mikrofon ditolak, merekam tanpa suara")
            state.update { it.copy(recordingSeconds = 0) }
            recordingClock = viewModelScope.launch {
                while (true) {
                    delay(1000)
                    if (state.value.paused) continue
                    state.update { it.copy(recordingSeconds = it.recordingSeconds?.plus(1)) }
                    val limit = s.prefs.videoLimitSeconds
                    if (s.mode == CaptureMode.VIDEO && limit > 0 && (state.value.recordingSeconds ?: 0) >= limit) stopRecording()
                }
            }
        }.onFailure { report("Gagal merekam: ${it.message}") }
    }

    private fun stopRecording() {
        val engine = recorder ?: return
        recorder = null
        recordingClock?.cancel()
        // The sound ends here, while the frames still held for stabilisation are being encoded.
        engine.setPaused(true)
        renderer.stopEncoding()
        val uri = engine.stop()
        if (uri == null) report("Rekaman tidak menghasilkan gambar")
        state.update { it.copy(recordingSeconds = null, paused = false, lastMedia = uri ?: it.lastMedia) }
    }

    fun refreshLatest() {
        viewModelScope.launch {
            val latest = withContext(Dispatchers.IO) { latestMedia() }
            state.update { it.copy(lastMedia = latest) }
        }
    }

    private fun latestMedia(): Uri? {
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        return context.contentResolver.query(
            collection,
            arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
            arrayOf("DCIM/FhhmiCam/"),
            "${MediaStore.MediaColumns.DATE_ADDED} DESC",
        )?.use {
            if (!it.moveToFirst()) return@use null
            val base = if (it.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO) {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
            ContentUris.withAppendedId(base, it.getLong(0))
        }
    }

    private fun report(message: String) {
        viewModelScope.launch {
            state.update { it.copy(message = message) }
            messageTimeout?.cancel()
            messageTimeout = viewModelScope.launch {
                delay(8_000)
                state.update { it.copy(message = null) }
            }
        }
    }
}
