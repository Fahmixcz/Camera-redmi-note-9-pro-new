package com.fhhmicam.app.camera

import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.util.Range
import android.util.Size

enum class CaptureMode(val label: String, val video: Boolean = false, val frames: Int = 1) {
    PRO("PRO"),
    DOCUMENT("DOKUMEN"),
    VIDEO("VIDEO", video = true),
    CINEMA("SINEMATIK", video = true),
    PHOTO("FOTO"),
    PORTRAIT("POTRET"),
    NIGHT("MALAM HARI", frames = 6),
    TREND("TREN"),
    SLOMO("GERAK LAMBAT", video = true),
    TIMELAPSE("SELANG WAKTU", video = true),
    SQUARE("PERSEGI"),
    BURST("RUNTUN", frames = 10),
    TRAILS("JEJAK CAHAYA", frames = 12),
    MACRO("MAKRO");

    val primary get() = this <= TREND
}

enum class OutputFormat(val label: String) { JPG("JPG"), RAW("RAW"), RAW_JPG("RAW+J") }

enum class FlashMode(val label: String) { OFF("Off"), AUTO("Auto"), ON("On"), TORCH("Senter") }

/** Ordinals match CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_*. */
enum class Antibanding(val label: String) { OFF("Mati"), HZ50("50 Hz"), HZ60("60 Hz"), AUTO("Otomatis") }

enum class VideoSpec(val label: String, val width: Int, val height: Int, val fps: Int) {
    UHD30("4K·30", 3840, 2160, 30),
    UHD24("4K·24", 3840, 2160, 24),
    FHD60("1080p·60", 1920, 1080, 60),
    FHD30("1080p·30", 1920, 1080, 30),
    HD30("720p·30", 1280, 720, 30),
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
    RICH("Kontras"),
    VIVID("Vibrant"),
    WARM("Hangat"),
    COOL("Dingin"),
}

/** Tone and optics applied on top of the colour profile; entries from [DIGICAM] on are offered in TREN mode. */
enum class Look(
    val label: String,
    val warmth: Float = 0f,
    val saturation: Float = 1f,
    val contrast: Float = 0f,
    val lift: Float = 0f,
    val grain: Float = 0f,
    val vignette: Float = 0f,
    val shoulder: Float = 0f,
    val dated: Boolean = false,
    val clarity: Float = 0f,
) {
    NONE("Asli"),
    LENS("Lensa jernih", 0.008f, 1.04f, 0.12f, 0f, 0.007f, 0.1f, 0.6f, clarity = 0.3f),
    DIGICAM("Digicam 2000", -0.02f, 1.15f, 0.3f, 0f, 0.035f, 0.1f, 0f, dated = true, clarity = 0.35f),
    FILM("Film 400", 0.04f, 0.92f, 0.15f, 0.045f, 0.07f, 0.2f, 0.8f),
    DISPOSABLE("Sekali Pakai", 0.06f, 1.05f, 0.25f, 0.03f, 0.09f, 0.42f, 0.4f, dated = true),
    GOLDEN("Golden Hour", 0.09f, 1.12f, 0.15f, 0.01f, 0.015f, 0.15f, 0.6f),
    BLUE("Blue Hour", -0.07f, 0.95f, 0.25f, 0.015f, 0.03f, 0.22f, 0.6f),
    NOIR("Noir 35mm", 0f, 0f, 0.35f, 0.02f, 0.07f, 0.3f, 0.5f),
    BOOTH("Photobooth 4x", 0f, 0f, 0.2f, 0.04f, 0.05f, 0.15f, 0.6f);

    companion object {
        val trends get() = entries.filter { it >= DIGICAM }
    }
}

/** How much the camera's own image processor may smooth and sharpen. */
enum class Processing(val label: String) { NATURAL("Natural"), CLEAN("Bersih"), SHARP("Tajam") }

/** Ordinals are read by the compose shader. */
enum class PortraitLight(val label: String) {
    NATURAL("Alami"),
    STUDIO("Studio"),
    CONTOUR("Kontur"),
    STAGE("Panggung"),
    STAGE_MONO("Panggung Mono"),
    HIGH_KEY("High-Key Mono"),
}

enum class NightTime(val label: String, val frames: Int) { AUTO("Auto", 6), LONG("Lama", 12), MAX("Maks", 20) }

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
    /** Below 1 when the main camera switches to its ultrawide sensor through the zoom ratio. */
    val minZoom: Float,
) {
    val isFront get() = kind == LensKind.FRONT

    /** Native full-resolution JPEG, only when the vendor HAL advertises it to third-party apps. */
    val fullResSize: Size? = jpegSizes.maxByOrNull { it.pixels }?.takeIf { it.pixels >= 48_000_000 }

    val binnedSize: Size = stillSize(jpegSizes, 0) { it.pixels }

    val evMin get() = evRange.lower * evStep
    val evMax get() = evRange.upper * evStep
}

val Size.pixels get() = width.toLong() * height

/** Levels of caution for a HAL that crashes: the largest size under 17MP, then 9MP, then 3.2MP. */
const val SAFEST_LEVEL = 2

fun <T> stillSize(sizes: List<T>, level: Int, pixels: (T) -> Long): T {
    val cap = longArrayOf(17_000_000, 9_000_000, 3_200_000)[level]
    return sizes.filter { pixels(it) <= cap }.maxByOrNull(pixels) ?: sizes.minBy(pixels)
}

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
    val exposureLocked: Boolean = false,
    val antibanding: Antibanding = Antibanding.AUTO,
    val jpegQuality: Int = 98,
    val stabilize: Boolean = false,
    val detectFaces: Boolean = false,
    val processing: Processing = Processing.NATURAL,
)

/** A face in upright viewfinder coordinates, 0..1 from the top left. */
data class Subject(val x: Float, val y: Float, val width: Float, val height: Float)

enum class DocumentFilter(val label: String) { ORIGINAL("Asli"), MONO("H&P"), ENHANCED("Ditingkatkan") }
