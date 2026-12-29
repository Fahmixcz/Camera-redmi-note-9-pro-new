package com.luminacam.app.camera

import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.util.Range
import android.util.Size

enum class CaptureMode(val label: String, val video: Boolean = false, val frames: Int = 1) {
    TIMELAPSE("TIME-LAPSE", video = true),
    SLOMO("SLO-MO", video = true),
    VIDEO("VIDEO", video = true),
    PHOTO("PHOTO"),
    PRO("PRO"),
    NIGHT("NIGHT", frames = 6),
    SQUARE("SQUARE"),
    BURST("BURST", frames = 10),
    TRAILS("TRAILS", frames = 12),
    MACRO("MACRO"),
}

enum class OutputFormat(val label: String) { JPG("JPG"), RAW("RAW"), RAW_JPG("RAW+J") }

enum class FlashMode { OFF, AUTO, ON }

enum class VideoSpec(val label: String, val width: Int, val height: Int, val fps: Int) {
    UHD30("4K30", 3840, 2160, 30),
    FHD60("1080p60", 1920, 1080, 60),
}

/** [portrait] is width / height of the viewfinder; the still crop uses its inverse. */
enum class Aspect(val label: String, val portrait: Float) {
    R4_3("4:3", 3f / 4f),
    R16_9("16:9", 9f / 16f),
    R1_1("1:1", 1f),
}

enum class GridMode(val label: String) { OFF("Off"), THIRDS("3x3"), GOLDEN("Golden"), CROSS("Cross") }

enum class ColorProfile(val label: String) {
    NATURAL("Natural"),
    MONO("Mono HC"),
    CINE("Teal-Amber"),
    CHROME("Chrome"),
    LOG("Flat Log"),
}

enum class LensKind(val label: String) { ULTRAWIDE("0.6x"), MAIN("1x"), MACRO("Macro"), FRONT("Front") }

class Lens(
    val id: String,
    val kind: LensKind,
    val characteristics: CameraCharacteristics,
    val sensorOrientation: Int,
    val activeArray: Rect,
    val minFocusDistance: Float,
    val exposureRange: Range<Long>?,
    val isoRange: Range<Int>?,
    val manualSensor: Boolean,
    val manualWhiteBalance: Boolean,
    val raw: Boolean,
    val previewSizes: List<Size>,
    val jpegSizes: List<Size>,
    val rawSize: Size?,
    val hasFlash: Boolean,
    val hdr: Boolean,
    val evRange: Range<Int>,
    val evStep: Float,
    val fpsRanges: List<Range<Int>>,
    val maxZoom: Float,
) {
    val isFront get() = kind == LensKind.FRONT

    /** Native full-resolution JPEG, only when the vendor HAL advertises it to third-party apps. */
    val fullResSize: Size? = jpegSizes.maxByOrNull { it.pixels }?.takeIf { it.pixels >= 48_000_000 }

    val binnedSize: Size = jpegSizes.filter { it.pixels < 48_000_000 }.maxBy { it.pixels }

    val evMin get() = evRange.lower * evStep
    val evMax get() = evRange.upper * evStep
}

val Size.pixels get() = width.toLong() * height

/** null means automatic. */
data class ManualControls(
    val shutterNs: Long? = null,
    val iso: Int? = null,
    val focusDiopters: Float? = null,
    val kelvin: Int? = null,
    val ev: Float = 0f,
)

data class CaptureParams(
    val manual: ManualControls = ManualControls(),
    val flash: FlashMode = FlashMode.OFF,
    val hdr: Boolean = false,
    val zoom: Float = 1f,
    val focusPoint: Pair<Float, Float>? = null,
)
