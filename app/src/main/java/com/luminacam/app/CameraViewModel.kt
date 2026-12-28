package com.luminacam.app

import android.app.Application
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
) {
    val lens get() = lenses.firstOrNull { it.kind == lensKind }
    val recording get() = recordingSeconds != null
    val viewfinderAspect get() = if (mode == CaptureMode.VIDEO) Aspect.R16_9 else aspect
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
        if (s.lenses.none { it.kind == lens }) {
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
    fun setEv(ev: Float) = adjust { it.copy(manual = it.manual.copy(ev = ev)) }
    fun focusAt(x: Float, y: Float) = adjust { it.copy(focusPoint = x to y, manual = it.manual.copy(focusDiopters = null)) }
    fun toggleZebra() = adjust { it.copy(zebra = !it.zebra) }
    fun cycleGrid() = adjust { it.copy(grid = GridMode.entries[(it.grid.ordinal + 1) % GridMode.entries.size]) }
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
        if (s.mode == CaptureMode.VIDEO) {
            val wanted = Size(s.videoSpec.width, s.videoSpec.height)
            val size = wanted.takeIf { it in lens.previewSizes } ?: previewSize(lens, 16f / 9f)
            return SessionConfig(lens.id, size, null, s.videoSpec.fps)
        }
        val ratio = if (s.aspect == Aspect.R16_9) 16f / 9f else 4f / 3f
        val still = lens.fullResSize.takeIf { s.fullRes } ?: lens.binnedSize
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
            s.mode == CaptureMode.VIDEO -> startRecording()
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
        controller.capture(s.format, rotation) { capture ->
            viewModelScope.launch {
                val saved = capture?.let {
                    withContext(Dispatchers.IO) { runCatching { save(s, lens, it, rotation) } }
                }
                saved?.exceptionOrNull()?.let { report("Save failed: ${it.message}") }
                if (saved == null) report("Capture failed")
                state.update { it.copy(busy = false, lastMedia = saved?.getOrNull() ?: it.lastMedia) }
            }
        }
    }

    private fun save(s: UiState, lens: Lens, capture: StillCapture, rotation: Int): Uri? {
        val name = captureName()
        var latest: Uri? = null
        capture.raw.use { raw ->
            if (raw != null) latest = saver.saveDng(name, lens.characteristics, capture.result, raw, rotation)
        }
        capture.jpeg?.let { original ->
            val processed = process(original, s)
            latest = saver.saveJpeg(name, processed ?: original)
            if (processed != null) saver.copyExif(original, latest!!)
        }
        if (s.format != OutputFormat.JPG && capture.raw == null) report("RAW stream unavailable, saved JPG only")
        return latest
    }

    /** Returns the cropped and graded JPEG, or null when the HAL's original should be kept as is. */
    private fun process(jpeg: ByteArray, s: UiState): ByteArray? {
        val graded = s.profile != ColorProfile.NATURAL
        if (!graded && s.aspect == Aspect.R4_3) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        // Three 32-bit copies of a 64 MP frame do not fit in the app heap.
        if (bounds.outWidth.toLong() * bounds.outHeight > 40_000_000) {
            report("64MP saved without crop or colour profile")
            return null
        }
        var bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        val ratio = if (bitmap.width >= bitmap.height) 1 / s.aspect.portrait else s.aspect.portrait
        val width = minOf(bitmap.width, (bitmap.height * ratio).roundToInt())
        val height = minOf(bitmap.height, (bitmap.width / ratio).roundToInt())
        bitmap = Bitmap.createBitmap(bitmap, (bitmap.width - width) / 2, (bitmap.height - height) / 2, width, height)
        if (graded) bitmap = renderer.gradeStill(bitmap) ?: bitmap.also { report("Colour profile could not be applied") }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 98, it) }.toByteArray()
    }

    private fun startRecording() {
        val s = state.value
        val lens = s.lens ?: return
        val size = session?.preview ?: return
        val hint = (90 + (if (lens.isFront) -1 else 1) * orientation.rotation + 360) % 360
        val withAudio =
            context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val engine = VideoRecorderEngine(context)
        runCatching {
            engine.start(size.width, size.height, s.videoSpec.fps, s.bitrateMbps * 1_000_000, hint, withAudio)
        }.onSuccess { input ->
            recorder = engine
            renderer.startEncoding(input, size.width, size.height, unmirror = lens.isFront)
            if (size.height != s.videoSpec.height) report("Recording at ${size.width}x${size.height}")
            if (!withAudio) report("Microphone denied, recording without audio")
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
