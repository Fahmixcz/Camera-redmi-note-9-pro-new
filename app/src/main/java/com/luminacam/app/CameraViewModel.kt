package com.luminacam.app

import android.app.Application
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.SurfaceTexture
import android.hardware.SensorManager
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.luminacam.app.camera.Aspect
import com.luminacam.app.camera.Camera2Controller
import com.luminacam.app.camera.CameraLensManager
import com.luminacam.app.camera.CaptureMode
import com.luminacam.app.camera.CaptureParams
import com.luminacam.app.camera.ColorProfile
import com.luminacam.app.camera.DngSaver
import com.luminacam.app.camera.FlashMode
import com.luminacam.app.camera.GridMode
import com.luminacam.app.camera.Lens
import com.luminacam.app.camera.LensKind
import com.luminacam.app.camera.ManualControls
import com.luminacam.app.camera.OutputFormat
import com.luminacam.app.camera.StillCapture
import com.luminacam.app.camera.VideoRecorderEngine
import com.luminacam.app.camera.VideoSpec
import com.luminacam.app.camera.captureName
import com.luminacam.app.camera.pixels
import com.luminacam.app.gl.CameraGLRenderer
import com.luminacam.app.sensors.OrientationMonitor
import com.luminacam.app.ui.ThemePreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.math.abs
import kotlin.math.roundToInt

data class UiState(
    val lenses: List<Lens> = emptyList(),
    val lensKind: LensKind = LensKind.MAIN,
    val mode: CaptureMode = CaptureMode.PHOTO,
    val zoom: Float = 1f,
    val manual: ManualControls = ManualControls(),
    val format: OutputFormat = OutputFormat.JPG,
    val flash: FlashMode = FlashMode.OFF,
    val hdr: Boolean = false,
    val aspect: Aspect = Aspect.R4_3,
    val timerSeconds: Int = 0,
    val grid: GridMode = GridMode.OFF,
    val zebra: Boolean = false,
    val profile: ColorProfile = ColorProfile.NATURAL,
    val videoSpec: VideoSpec = VideoSpec.UHD30,
    val bitrateMbps: Int = 60,
    val fullRes: Boolean = false,
    val focusPoint: Pair<Float, Float>? = null,
    val countdown: Int = 0,
    val busy: Boolean = false,
    val recordingSeconds: Int? = null,
    val lastMedia: Uri? = null,
    val message: String? = null,
    val shots: Int = 0,
) {
    val lens get() = lenses.firstOrNull { it.kind == lensKind }
    val recording get() = recordingSeconds != null
    val viewfinderAspect
        get() = when {
            mode.video -> Aspect.R16_9
            mode == CaptureMode.SQUARE -> Aspect.R1_1
            else -> aspect
        }
    val activeVideoSpec
        get() = when (mode) {
            CaptureMode.SLOMO -> VideoSpec.FHD60
            CaptureMode.TIMELAPSE -> VideoSpec.FHD60
            else -> videoSpec
        }
    val manualFocusActive get() = manual.focusDiopters != null && (mode == CaptureMode.PRO || mode == CaptureMode.MACRO)

    val params: CaptureParams
        get() {
            val effective = when (mode) {
                CaptureMode.PRO -> manual
                CaptureMode.MACRO -> ManualControls(focusDiopters = manual.focusDiopters, ev = manual.ev)
                else -> ManualControls(ev = manual.ev)
            }
            return CaptureParams(effective, flash, hdr && mode == CaptureMode.PHOTO, zoom, focusPoint)
        }
}

private const val PLAYBACK_FPS = 30
private const val TIMELAPSE_INTERVAL_NS = 500_000_000L

private data class SessionConfig(val lensId: String, val preview: Size, val still: Size?, val fps: Int)

class CameraViewModel(application: Application) : AndroidViewModel(application) {
    private val context: Context get() = getApplication()

    val state = MutableStateFlow(UiState())
    private val themePreferences = ThemePreferences(application)
    val iosTheme = themePreferences.ios

    val renderer = CameraGLRenderer()
    private val orientation = OrientationMonitor(application.getSystemService(SensorManager::class.java))
    val tilt = orientation.tilt.asStateFlow()
    private val manager = application.getSystemService(CameraManager::class.java)
    private val controller = Camera2Controller(manager, ::report)
    private val saver = DngSaver(application)

    private var surface: Surface? = null
    private var session: SessionConfig? = null
    private var recorder: VideoRecorderEngine? = null
    private var recordingClock: Job? = null
    private var countdown: Job? = null
    private var messageTimeout: Job? = null

    init {
        renderer.onSurfaceReady = { texture: SurfaceTexture ->
            viewModelScope.launch {
                surface?.release()
                surface = Surface(texture)
                session = null
                sync()
            }
        }
        viewModelScope.launch {
            val (lenses, latest) = withContext(Dispatchers.IO) { CameraLensManager(manager).probe() to latestMedia() }
            state.update { it.copy(lenses = lenses, lastMedia = latest) }
            if (lenses.isEmpty()) report("No usable camera found")
            sync()
        }
    }

    fun resume() = orientation.start()

    fun pause() {
        orientation.stop()
        countdown?.cancel()
        state.update { it.copy(countdown = 0) }
        stopRecording()
        controller.close()
        session = null
        surface?.release()
        surface = null
    }

    override fun onCleared() = controller.release().let { }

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
            report("This lens has no 60fps stream for slow motion")
            s
        } else if (s.lenses.none { it.kind == lens }) {
            report("${lens.label} lens is not exposed by this firmware")
            s
        } else {
            s.copy(mode = mode, lensKind = lens, zoom = 1f, focusPoint = null, manual = s.manual.copy(focusDiopters = null))
        }
    }

    fun selectLens(kind: LensKind, zoom: Float = 1f) {
        if (kind == LensKind.MACRO) return setMode(CaptureMode.MACRO)
        change {
            it.copy(
                lensKind = kind, zoom = zoom, focusPoint = null, fullRes = false,
                mode = if (it.mode == CaptureMode.MACRO) CaptureMode.PHOTO else it.mode,
                manual = it.manual.copy(focusDiopters = null),
            )
        }
    }

    fun setManual(manual: ManualControls) = adjust { it.copy(manual = manual) }
    fun pinch(factor: Float) = adjust {
        it.copy(zoom = (it.zoom * factor).coerceIn(1f, minOf(8f, it.lens?.maxZoom ?: 1f).coerceAtLeast(1f)))
    }

    fun stepMode(step: Int) {
        val next = state.value.mode.ordinal + step
        CaptureMode.entries.getOrNull(next)?.let(::setMode)
    }

    fun setEv(ev: Float) = adjust { it.copy(manual = it.manual.copy(ev = ev)) }
    fun focusAt(x: Float, y: Float) = adjust { it.copy(focusPoint = x to y, manual = it.manual.copy(focusDiopters = null)) }
    fun toggleZebra() = adjust { it.copy(zebra = !it.zebra) }
    fun setGrid(grid: GridMode) = adjust { it.copy(grid = grid) }
    fun setProfile(profile: ColorProfile) = adjust { it.copy(profile = profile) }
    fun cycleFlash() = adjust { it.copy(flash = FlashMode.entries[(it.flash.ordinal + 1) % FlashMode.entries.size]) }
    fun toggleHdr() {
        if (state.value.lens?.hdr != true) return report("HDR scene mode is not offered by this lens")
        adjust { it.copy(hdr = !it.hdr) }
    }

    fun cycleFormat() {
        if (state.value.lens?.raw != true) return report("RAW is not offered by this lens")
        change { it.copy(format = OutputFormat.entries[(it.format.ordinal + 1) % OutputFormat.entries.size]) }
    }

    fun setAspect(aspect: Aspect) = change { it.copy(aspect = aspect) }
    fun setTimer(seconds: Int) = change { it.copy(timerSeconds = seconds) }
    fun setVideoSpec(spec: VideoSpec) = change { it.copy(videoSpec = spec) }
    fun setBitrate(mbps: Int) = change { it.copy(bitrateMbps = mbps) }

    fun toggleFullRes() {
        if (state.value.lens?.fullResSize == null) return report("64MP is not exposed to third-party apps on this firmware")
        change { it.copy(fullRes = !it.fullRes) }
    }

    fun toggleTheme() {
        viewModelScope.launch { themePreferences.toggle() }
    }

    private fun sessionConfig(s: UiState): SessionConfig? {
        val lens = s.lens ?: return null
        if (s.mode.video) {
            val spec = s.activeVideoSpec
            val wanted = Size(spec.width, spec.height)
            val size = wanted.takeIf { it in lens.previewSizes } ?: previewSize(lens, 16f / 9f)
            return SessionConfig(lens.id, size, null, if (s.mode == CaptureMode.TIMELAPSE) 30 else spec.fps)
        }
        val ratio = if (s.viewfinderAspect == Aspect.R16_9) 16f / 9f else 4f / 3f
        val still = lens.fullResSize.takeIf { s.fullRes && (s.mode == CaptureMode.PHOTO || s.mode == CaptureMode.PRO) } ?: lens.binnedSize
        return SessionConfig(lens.id, previewSize(lens, ratio), still, 30)
    }

    private fun previewSize(lens: Lens, ratio: Float): Size =
        lens.previewSizes.filter { it.width <= 1920 && abs(it.width.toFloat() / it.height - ratio) < 0.02f }
            .maxByOrNull { it.pixels } ?: lens.previewSizes.filter { it.width <= 1920 }.maxBy { it.pixels }

    private fun sync() {
        val s = state.value
        renderer.profile = s.profile
        renderer.zebra = s.zebra
        renderer.peaking = s.manualFocusActive || s.mode == CaptureMode.MACRO
        renderer.requestRender()
        val surface = surface ?: return
        val config = sessionConfig(s) ?: return
        if (config == session) {
            controller.update(s.params)
        } else {
            session = config
            renderer.setBufferSize(config.preview)
            controller.open(s.lens!!, surface, config.still, config.fps, s.params)
        }
    }

    fun shutter() {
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
                for (second in s.timerSeconds downTo 1) {
                    state.update { it.copy(countdown = second) }
                    delay(1000)
                }
                state.update { it.copy(countdown = 0) }
                takePhoto()
            }
        }
    }

    private fun takePhoto() {
        val s = state.value
        val lens = s.lens ?: return
        val sign = if (lens.isFront) -1 else 1
        val rotation = (lens.sensorOrientation + sign * orientation.rotation + 360) % 360
        state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val stacking = s.mode == CaptureMode.NIGHT || s.mode == CaptureMode.TRAILS
            var stack: Bitmap? = null
            var first: ByteArray? = null
            for (frame in 1..s.mode.frames) {
                if (s.mode.frames > 1) report("${s.mode.label} $frame/${s.mode.frames}" + if (stacking) ", hold still" else "")
                state.update { it.copy(shots = it.shots + 1) }
                val capture = capture(if (s.mode.frames > 1) OutputFormat.JPG else s.format, rotation)
                if (capture == null) {
                    report("Capture failed")
                    break
                }
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        if (stacking) {
                            val jpeg = capture.jpeg!!
                            if (first == null) first = jpeg
                            stack = blend(stack, jpeg, frame, s.mode)
                            null
                        } else {
                            save(s, lens, capture, rotation)
                        }
                    }
                }
                result.exceptionOrNull()?.let { report("Save failed: ${it.message}") }
                result.getOrNull()?.let { uri -> state.update { it.copy(lastMedia = uri) } }
                if (result.isFailure) break
            }
            stack?.let { bitmap ->
                val result = withContext(Dispatchers.IO) {
                    runCatching { saveJpeg(captureName(), encode(finish(bitmap, s)), first!!) }
                }
                result.exceptionOrNull()?.let { report("Save failed: ${it.message}") }
                state.update { it.copy(lastMedia = result.getOrNull() ?: it.lastMedia) }
            }
            state.update { it.copy(busy = false) }
        }
    }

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
        Canvas(stack).drawBitmap(next, 0f, 0f, paint)
        next.recycle()
        return stack
    }

    private fun save(s: UiState, lens: Lens, capture: StillCapture, rotation: Int): Uri? {
        val name = captureName()
        var latest: Uri? = null
        capture.raw.use { raw ->
            if (raw != null) latest = saver.saveDng(name, lens.characteristics, capture.result, raw, rotation)
        }
        capture.jpeg?.let { latest = saveJpeg(name, process(it, s) ?: it, it) }
        if (s.mode.frames == 1 && s.format != OutputFormat.JPG && capture.raw == null) {
            report("RAW stream unavailable, saved JPG only")
        }
        return latest
    }

    private fun saveJpeg(name: String, bytes: ByteArray, original: ByteArray): Uri {
        val uri = saver.saveJpeg(name, bytes)
        if (bytes !== original) saver.copyExif(original, uri)
        return uri
    }

    /** Returns the cropped and graded JPEG, or null when the HAL's original should be kept as is. */
    private fun process(jpeg: ByteArray, s: UiState): ByteArray? {
        if (s.profile == ColorProfile.NATURAL && s.viewfinderAspect == Aspect.R4_3) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        // Three 32-bit copies of a 64 MP frame do not fit in the app heap.
        if (bounds.outWidth.toLong() * bounds.outHeight > 40_000_000) {
            report("64MP saved without crop or colour profile")
            return null
        }
        return encode(finish(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size), s))
    }

    private fun finish(source: Bitmap, s: UiState): Bitmap {
        val portrait = s.viewfinderAspect.portrait
        val ratio = if (source.width >= source.height) 1 / portrait else portrait
        val width = minOf(source.width, (source.height * ratio).roundToInt())
        val height = minOf(source.height, (source.width / ratio).roundToInt())
        val cropped = Bitmap.createBitmap(source, (source.width - width) / 2, (source.height - height) / 2, width, height)
        if (s.profile == ColorProfile.NATURAL) return cropped
        return renderer.gradeStill(cropped) ?: cropped.also { report("Colour profile could not be applied") }
    }

    private fun encode(bitmap: Bitmap): ByteArray =
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 98, it) }.toByteArray()

    private fun startRecording() {
        val s = state.value
        val lens = s.lens ?: return
        val size = session?.preview ?: return
        val hint = (90 + (if (lens.isFront) -1 else 1) * orientation.rotation + 360) % 360
        val silent = s.mode == CaptureMode.SLOMO || s.mode == CaptureMode.TIMELAPSE
        val withAudio = !silent &&
            context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val engine = VideoRecorderEngine(context)
        val fps = if (silent) PLAYBACK_FPS else s.videoSpec.fps
        runCatching {
            engine.start(size.width, size.height, fps, s.bitrateMbps * 1_000_000, hint, withAudio)
        }.onSuccess { input ->
            recorder = engine
            renderer.startEncoding(
                input, size.width, size.height, unmirror = lens.isFront,
                intervalNs = if (s.mode == CaptureMode.TIMELAPSE) TIMELAPSE_INTERVAL_NS else 0,
                stepNs = if (silent) 1_000_000_000L / PLAYBACK_FPS else 0,
            )
            if (size.height != s.activeVideoSpec.height) report("Recording at ${size.width}x${size.height}")
            if (!silent && !withAudio) report("Microphone denied, recording without audio")
            state.update { it.copy(recordingSeconds = 0) }
            recordingClock = viewModelScope.launch {
                while (true) {
                    delay(1000)
                    state.update { it.copy(recordingSeconds = it.recordingSeconds?.plus(1)) }
                }
            }
        }.onFailure { report("Recording failed: ${it.message}") }
    }

    private fun stopRecording() {
        val engine = recorder ?: return
        recorder = null
        recordingClock?.cancel()
        renderer.stopEncoding()
        val uri = engine.stop()
        if (uri == null) report("Recording produced no frames")
        state.update { it.copy(recordingSeconds = null, lastMedia = uri ?: it.lastMedia) }
    }

    private fun latestMedia(): Uri? {
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        return context.contentResolver.query(
            collection,
            arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
            arrayOf("DCIM/LuminaCam/"),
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
                delay(3000)
                state.update { it.copy(message = null) }
            }
        }
    }
}
