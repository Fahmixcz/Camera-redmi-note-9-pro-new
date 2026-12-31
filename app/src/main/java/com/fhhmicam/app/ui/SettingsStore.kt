package com.fhhmicam.app.ui

import com.fhhmicam.app.camera.PortraitLight
import com.fhhmicam.app.camera.NightTime
import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.fhhmicam.app.camera.Antibanding
import com.fhhmicam.app.camera.Aspect
import com.fhhmicam.app.camera.ColorProfile
import com.fhhmicam.app.camera.DocumentFilter
import com.fhhmicam.app.camera.GridMode
import com.fhhmicam.app.camera.Look
import com.fhhmicam.app.camera.Processing
import com.fhhmicam.app.camera.OutputFormat
import com.fhhmicam.app.camera.VideoSpec
import com.fhhmicam.app.sensors.StabilizerLevel
import kotlinx.coroutines.flow.first

private val Context.dataStore by preferencesDataStore("settings")

enum class VolumeKey(val label: String) {
    SHUTTER("Rana"),
    COUNTDOWN("Rana hitung mundur"),
    ZOOM("Zoom"),
    VOLUME("Volume"),
}

enum class Accent(val label: String, val argb: Long) {
    YELLOW("Kuning", 0xFFFFD60A),
    PEACH("Persik", 0xFFFFB38A),
    LAVENDER("Lavender", 0xFFC9B8FF),
    CYAN("Sian", 0xFF64D2FF),
    MINT("Mint", 0xFF66E3B5),
}

enum class GlassDensity(val label: String, val tint: Float) { CRYSTAL("Crystal", 0.45f), LIQUID("Liquid", 0.62f), FROST("Frost", 0.8f) }

enum class Zebra(val label: String, val threshold: Float) { OFF("Off", 0f), IRE70("70%", 0.70f), IRE95("95%", 0.95f) }

enum class Appearance(val label: String) { AUTO("Ikuti HP"), DARK("Gelap"), LIGHT("Terang") }

data class Prefs(
    val ios: Boolean = true,
    val accent: Accent = Accent.YELLOW,
    val glass: GlassDensity = GlassDensity.LIQUID,
    val falseColor: Boolean = false,
    val grid: GridMode = GridMode.OFF,
    val level: Boolean = true,
    val histogram: Boolean = false,
    val zebra: Zebra = Zebra.OFF,
    val peaking: Boolean = false,
    val cinemaFrame: Boolean = false,
    val aspect: Aspect = Aspect.R4_3,
    val profile: ColorProfile = ColorProfile.NATURAL,
    val format: OutputFormat = OutputFormat.JPG,
    val jpegQuality: Int = 98,
    val mirrorFront: Boolean = false,
    val videoSpec: VideoSpec = VideoSpec.FHD30,
    val bitrateMbps: Int = 30,
    val hevc: Boolean = false,
    val stabilize: Boolean = true,
    val stabilizerLevel: StabilizerLevel = StabilizerLevel.NORMAL,
    val rollingShutter: Boolean = true,
    val lensLook: Boolean = true,
    val processing: Processing = Processing.NATURAL,
    val trend: Look = Look.DIGICAM,
    val keepScreenOn: Boolean = true,
    val maxBrightness: Boolean = false,
    val appearance: Appearance = Appearance.AUTO,
    val favorites: Set<String> = emptySet(),
    val portraitLight: PortraitLight = PortraitLight.NATURAL,
    val nightTime: NightTime = NightTime.AUTO,
    val videoLimitSeconds: Int = 0,
    val live: Boolean = true,
    val tools: Set<Tool> = setOf(Tool.FLASH, Tool.LIVE),
    val lapseMillis: Int = 500,
    val antibanding: Antibanding = Antibanding.AUTO,
    val volumeKey: VolumeKey = VolumeKey.SHUTTER,
    val tapToCapture: Boolean = false,
    val shutterSound: Boolean = true,
    val watermarkTime: Boolean = false,
    val watermarkDevice: Boolean = false,
    val watermarkText: String = "",
    val aperture: Float = 7.1f,
    val beauty: Boolean = false,
    val tiltShift: Boolean = false,
    val documentFilter: DocumentFilter = DocumentFilter.ENHANCED,
)

private val IOS = booleanPreferencesKey("ios_theme")
private val ACCENT = stringPreferencesKey("accent")
private val DENSITY = stringPreferencesKey("glass_density")
private val FALSE_COLOR = booleanPreferencesKey("false_color")
private val GRID = stringPreferencesKey("grid")
private val LEVEL = booleanPreferencesKey("level")
private val HISTOGRAM = booleanPreferencesKey("histogram")
private val ZEBRA = stringPreferencesKey("zebra")
private val PEAKING = booleanPreferencesKey("peaking")
private val CINEMA = booleanPreferencesKey("cinema_frame")
private val ASPECT = stringPreferencesKey("aspect")
private val PROFILE = stringPreferencesKey("profile")
private val FORMAT = stringPreferencesKey("format")
private val QUALITY = intPreferencesKey("jpeg_quality")
private val MIRROR = booleanPreferencesKey("mirror_front")
private val VIDEO_SPEC = stringPreferencesKey("video_spec")
private val BITRATE = intPreferencesKey("bitrate")
private val HEVC = booleanPreferencesKey("hevc")
private val STABILIZE = booleanPreferencesKey("gyro_stabilize")
private val STAB_LEVEL = stringPreferencesKey("stabilizer_level")
private val ROLLING = booleanPreferencesKey("rolling_shutter")
private val LENS_LOOK = booleanPreferencesKey("lens_look")
private val PROCESSING = stringPreferencesKey("processing")
private val TREND = stringPreferencesKey("trend")
private val SCREEN_ON = booleanPreferencesKey("keep_screen_on")
private val BRIGHT = booleanPreferencesKey("max_brightness")
private val APPEARANCE = stringPreferencesKey("appearance")
private val FAVORITES = stringSetPreferencesKey("favorites")
private val LIGHT = stringPreferencesKey("portrait_light")
private val NIGHT_TIME = stringPreferencesKey("night_time")
private val LIVE = booleanPreferencesKey("live_photo")
private val TOOLS = stringSetPreferencesKey("pinned_tools")
private val VIDEO_LIMIT = intPreferencesKey("video_limit")
private val LAPSE = intPreferencesKey("lapse_millis")
private val ANTIBANDING = stringPreferencesKey("antibanding")
private val VOLUME_KEY = stringPreferencesKey("volume_key")
private val TAP_CAPTURE = booleanPreferencesKey("tap_capture")
private val SOUND = booleanPreferencesKey("shutter_sound")
private val MARK_TIME = booleanPreferencesKey("watermark_time")
private val MARK_DEVICE = booleanPreferencesKey("watermark_device")
private val MARK_TEXT = stringPreferencesKey("watermark_text")
private val APERTURE = floatPreferencesKey("aperture")
private val BEAUTY = booleanPreferencesKey("beauty")
private val TILT_SHIFT = booleanPreferencesKey("tilt_shift")
private val DOCUMENT_FILTER = stringPreferencesKey("document_filter")

private inline fun <reified T : Enum<T>> Preferences.enum(key: Preferences.Key<String>, fallback: T): T =
    enumValues<T>().firstOrNull { it.name == this[key] } ?: fallback

class SettingsStore(private val context: Context) {

    suspend fun load(): Prefs {
        val p = context.dataStore.data.first()
        val d = Prefs()
        return Prefs(
            ios = p[IOS] ?: d.ios,
            accent = p.enum(ACCENT, d.accent),
            glass = p.enum(DENSITY, d.glass),
            falseColor = p[FALSE_COLOR] ?: d.falseColor,
            grid = p.enum(GRID, d.grid),
            level = p[LEVEL] ?: d.level,
            histogram = p[HISTOGRAM] ?: d.histogram,
            zebra = p.enum(ZEBRA, d.zebra),
            peaking = p[PEAKING] ?: d.peaking,
            cinemaFrame = p[CINEMA] ?: d.cinemaFrame,
            aspect = p.enum(ASPECT, d.aspect),
            profile = p.enum(PROFILE, d.profile),
            format = p.enum(FORMAT, d.format),
            jpegQuality = p[QUALITY] ?: d.jpegQuality,
            mirrorFront = p[MIRROR] ?: d.mirrorFront,
            videoSpec = p.enum(VIDEO_SPEC, d.videoSpec),
            bitrateMbps = p[BITRATE] ?: d.bitrateMbps,
            hevc = p[HEVC] ?: d.hevc,
            stabilize = p[STABILIZE] ?: d.stabilize,
            stabilizerLevel = p.enum(STAB_LEVEL, d.stabilizerLevel),
            rollingShutter = p[ROLLING] ?: d.rollingShutter,
            lensLook = p[LENS_LOOK] ?: d.lensLook,
            processing = p.enum(PROCESSING, d.processing),
            trend = p.enum(TREND, d.trend),
            keepScreenOn = p[SCREEN_ON] ?: d.keepScreenOn,
            maxBrightness = p[BRIGHT] ?: d.maxBrightness,
            appearance = p.enum(APPEARANCE, d.appearance),
            favorites = p[FAVORITES] ?: d.favorites,
            portraitLight = p.enum(LIGHT, d.portraitLight),
            nightTime = p.enum(NIGHT_TIME, d.nightTime),
            videoLimitSeconds = p[VIDEO_LIMIT] ?: d.videoLimitSeconds,
            live = p[LIVE] ?: d.live,
            tools = p[TOOLS]?.let { names -> Tool.entries.filter { it.name in names }.toSet() } ?: d.tools,
            lapseMillis = p[LAPSE] ?: d.lapseMillis,
            antibanding = p.enum(ANTIBANDING, d.antibanding),
            volumeKey = p.enum(VOLUME_KEY, d.volumeKey),
            tapToCapture = p[TAP_CAPTURE] ?: d.tapToCapture,
            shutterSound = p[SOUND] ?: d.shutterSound,
            watermarkTime = p[MARK_TIME] ?: d.watermarkTime,
            watermarkDevice = p[MARK_DEVICE] ?: d.watermarkDevice,
            watermarkText = p[MARK_TEXT] ?: d.watermarkText,
            aperture = p[APERTURE] ?: d.aperture,
            beauty = p[BEAUTY] ?: d.beauty,
            tiltShift = p[TILT_SHIFT] ?: d.tiltShift,
            documentFilter = p.enum(DOCUMENT_FILTER, d.documentFilter),
        )
    }

    suspend fun save(prefs: Prefs) {
        context.dataStore.edit {
            it[IOS] = prefs.ios
            it[ACCENT] = prefs.accent.name
            it[DENSITY] = prefs.glass.name
            it[FALSE_COLOR] = prefs.falseColor
            it[GRID] = prefs.grid.name
            it[LEVEL] = prefs.level
            it[HISTOGRAM] = prefs.histogram
            it[ZEBRA] = prefs.zebra.name
            it[PEAKING] = prefs.peaking
            it[CINEMA] = prefs.cinemaFrame
            it[ASPECT] = prefs.aspect.name
            it[PROFILE] = prefs.profile.name
            it[FORMAT] = prefs.format.name
            it[QUALITY] = prefs.jpegQuality
            it[MIRROR] = prefs.mirrorFront
            it[VIDEO_SPEC] = prefs.videoSpec.name
            it[BITRATE] = prefs.bitrateMbps
            it[HEVC] = prefs.hevc
            it[STABILIZE] = prefs.stabilize
            it[STAB_LEVEL] = prefs.stabilizerLevel.name
            it[ROLLING] = prefs.rollingShutter
            it[LENS_LOOK] = prefs.lensLook
            it[PROCESSING] = prefs.processing.name
            it[TREND] = prefs.trend.name
            it[SCREEN_ON] = prefs.keepScreenOn
            it[BRIGHT] = prefs.maxBrightness
            it[APPEARANCE] = prefs.appearance.name
            it[FAVORITES] = prefs.favorites
            it[LIGHT] = prefs.portraitLight.name
            it[NIGHT_TIME] = prefs.nightTime.name
            it[VIDEO_LIMIT] = prefs.videoLimitSeconds
            it[LIVE] = prefs.live
            it[TOOLS] = prefs.tools.map(Tool::name).toSet()
            it[LAPSE] = prefs.lapseMillis
            it[ANTIBANDING] = prefs.antibanding.name
            it[VOLUME_KEY] = prefs.volumeKey.name
            it[TAP_CAPTURE] = prefs.tapToCapture
            it[SOUND] = prefs.shutterSound
            it[MARK_TIME] = prefs.watermarkTime
            it[MARK_DEVICE] = prefs.watermarkDevice
            it[MARK_TEXT] = prefs.watermarkText
            it[APERTURE] = prefs.aperture
            it[BEAUTY] = prefs.beauty
            it[TILT_SHIFT] = prefs.tiltShift
            it[DOCUMENT_FILTER] = prefs.documentFilter.name
        }
    }
}
