package com.fhhmicam.app.ui

import com.fhhmicam.app.camera.PortraitLight
import com.fhhmicam.app.camera.NightTime
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fhhmicam.app.CameraViewModel
import com.fhhmicam.app.UiState
import com.fhhmicam.app.camera.CaptureMode
import com.fhhmicam.app.camera.Look
import com.fhhmicam.app.camera.DocumentFilter
import com.fhhmicam.app.camera.shutterLabel
import kotlin.math.abs
import kotlin.math.roundToInt

private val SHUTTERS: List<Long> = listOf(
    8000, 6400, 5000, 4000, 3200, 2500, 2000, 1600, 1250, 1000, 800, 640, 500, 400, 320, 250, 200, 160, 125, 100,
    80, 60, 50, 40, 30, 25, 20, 15, 13, 10, 8, 6, 5, 4, 3,
).map { 1_000_000_000L / it } + listOf(0.5, 0.6, 0.8, 1.0, 2.0, 4.0, 8.0, 15.0, 30.0, 32.0).map { (it * 1e9).toLong() }

private val APERTURES = listOf(1f, 1.4f, 2f, 2.8f, 4f, 5.6f, 7.1f, 8f, 11f, 16f)

private val ISOS = listOf(
    100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400,
)

private enum class Param(val label: String) { SHUTTER("SS"), ISO("ISO"), FOCUS("MF"), WB("WB"), EV("EV") }

/** Shooting controls for PRO, MACRO and VIDEO, shared by both themes. */
@Composable
fun ModeControls(state: UiState, viewModel: CameraViewModel) {
    val controlled = listOf(
        CaptureMode.VIDEO, CaptureMode.TIMELAPSE, CaptureMode.PRO, CaptureMode.MACRO,
        CaptureMode.PORTRAIT, CaptureMode.CINEMA, CaptureMode.DOCUMENT, CaptureMode.TREND, CaptureMode.NIGHT,
    )
    if (state.mode !in controlled) return
    Column(
        Modifier.padding(horizontal = 8.dp).glass(RoundedCornerShape(20.dp)).padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (state.mode) {
            CaptureMode.VIDEO -> {
                ChipRow {
                    listOf(0, 15, 30, 60).forEach { seconds ->
                        Chip(if (seconds == 0) "Bebas" else "${seconds}s", state.prefs.videoLimitSeconds == seconds) {
                            viewModel.setPrefs(state.prefs.copy(videoLimitSeconds = seconds))
                        }
                    }
                }
                AudioChips(state, viewModel)
            }
            CaptureMode.TIMELAPSE -> ChipRow {
                listOf(500, 1000, 2000, 5000, 10_000, 30_000, 60_000).forEach { millis ->
                    Chip(if (millis < 1000) "0.5s" else "${millis / 1000}s", state.prefs.lapseMillis == millis) {
                        viewModel.setPrefs(state.prefs.copy(lapseMillis = millis))
                    }
                }
            }
            CaptureMode.PORTRAIT, CaptureMode.CINEMA -> {
                val index = APERTURES.indices.minBy { abs(APERTURES[it] - state.prefs.aperture) }
                Dial("Bukaan", APERTURES.map { "f/$it" }, index) {
                    viewModel.setPrefs(state.prefs.copy(aperture = APERTURES[it]))
                }
                if (state.mode == CaptureMode.CINEMA) AudioChips(state, viewModel)
                if (state.mode == CaptureMode.PORTRAIT) {
                    ChipRow {
                        PortraitLight.entries.forEach {
                            Chip(it.label, it == state.prefs.portraitLight) {
                                viewModel.setPrefs(state.prefs.copy(portraitLight = it))
                            }
                        }
                    }
                    ChipRow {
                        Chip("Percantik", state.prefs.beauty) {
                            viewModel.setPrefs(state.prefs.copy(beauty = !state.prefs.beauty))
                        }
                    }
                }
            }
            CaptureMode.TREND -> ChipRow {
                Look.trends.forEach {
                    Chip(it.label, it == state.prefs.trend) { viewModel.setPrefs(state.prefs.copy(trend = it)) }
                }
            }
            CaptureMode.NIGHT -> ChipRow {
                NightTime.entries.forEach {
                    Chip("${it.label} · ${it.frames} frame", it == state.prefs.nightTime) {
                        viewModel.setPrefs(state.prefs.copy(nightTime = it))
                    }
                }
            }
            CaptureMode.DOCUMENT -> ChipRow {
                DocumentFilter.entries.forEach {
                    Chip(it.label, it == state.prefs.documentFilter) {
                        viewModel.setPrefs(state.prefs.copy(documentFilter = it))
                    }
                }
            }
            CaptureMode.PRO -> ParamDials(state, viewModel, Param.entries)
            CaptureMode.MACRO -> ParamDials(state, viewModel, listOf(Param.FOCUS, Param.EV))
            else -> Unit
        }
    }
}

/** The sources are fixed when a recording starts, so the switches are hidden while one runs. */
@Composable
private fun AudioChips(state: UiState, viewModel: CameraViewModel) {
    if (state.recording) return
    val deviceAudio = rememberDeviceAudioSwitch()
    ChipRow {
        Chip("Mikrofon", state.prefs.micAudio) {
            viewModel.setPrefs(state.prefs.copy(micAudio = !state.prefs.micAudio))
        }
        Chip("Suara HP", state.deviceAudio) { deviceAudio(!state.deviceAudio) }
    }
}

@Composable
private fun ParamDials(state: UiState, viewModel: CameraViewModel, params: List<Param>) {
    val lens = state.lens ?: return
    var selected by rememberSaveable { mutableStateOf(Param.FOCUS) }
    val param = selected.takeIf { it in params } ?: params.first()
    val manual = state.manual

    when (param) {
        Param.SHUTTER, Param.ISO -> if (!lens.manualSensor) {
            Label("Manual exposure is not offered by this lens", Palette.Dim)
        } else if (param == Param.SHUTTER) {
            val stops = SHUTTERS.filter { lens.exposureRange?.contains(it) == true }
            AutoDial(param.label, stops, manual.shutterNs, ::shutterLabel) {
                viewModel.setManual(manual.copy(shutterNs = it))
            }
        } else {
            val stops = ISOS.filter { lens.isoRange?.contains(it) == true }
            AutoDial(param.label, stops, manual.iso, Int::toString) { viewModel.setManual(manual.copy(iso = it)) }
        }
        Param.FOCUS -> if (lens.minFocusDistance <= 0f) {
            Label("Fixed focus lens", Palette.Dim)
        } else {
            val stops = (0..(minOf(10f, lens.minFocusDistance) * 10).toInt()).map { it / 10f }
            val diopters = manual.focusDiopters
            ChipRow {
                Chip(if (diopters == null) "AF" else "MF", diopters != null) {
                    viewModel.setManual(manual.copy(focusDiopters = if (diopters == null) 0f else null))
                }
            }
            if (diopters != null) {
                Dial(param.label, stops.map { "%.1f D".format(it) }, (diopters * 10).roundToInt()) {
                    viewModel.setManual(manual.copy(focusDiopters = stops[it]))
                }
            }
        }
        Param.WB -> if (!lens.manualWhiteBalance) {
            Label("Manual white balance is not offered by this lens", Palette.Dim)
        } else {
            AutoDial(param.label, (2000..8000 step 100).toList(), manual.kelvin, { "${it}K" }) {
                viewModel.setManual(manual.copy(kelvin = it))
            }
        }
        Param.EV -> {
            val stops = (-9..9).map { it / 3f }.filter { it >= lens.evMin - 0.01f && it <= lens.evMax + 0.01f }
            if (manual.shutterNs != null || manual.iso != null) {
                Label("EV applies to auto exposure only", Palette.Dim)
            } else if (stops.isNotEmpty()) {
                val index = stops.indices.minBy { abs(stops[it] - manual.ev) }
                Dial(param.label, stops.map { "%+.1f".format(it) }, index) { viewModel.setEv(stops[it]) }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        params.forEach {
            val value = when (it) {
                Param.SHUTTER -> manual.shutterNs?.let(::shutterLabel)
                Param.ISO -> manual.iso?.toString()
                Param.FOCUS -> manual.focusDiopters?.let { d -> "%.1f".format(d) }
                Param.WB -> manual.kelvin?.let { k -> "${k}K" }
                Param.EV -> "%+.1f".format(manual.ev)
            } ?: "Auto"
            Column(
                Modifier.clickable { selected = it }.padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Label(it.label, Palette.Faded, size = 11)
                Label(value, if (it == param) LocalStyle.current.accent else Palette.Text)
            }
        }
    }
}

@Composable
private fun <T> AutoDial(
    name: String,
    stops: List<T>,
    value: T?,
    label: (T) -> String,
    onValue: (T?) -> Unit,
) {
    Dial(name, listOf("Auto") + stops.map(label), if (value == null) 0 else stops.indexOf(value) + 1) {
        onValue(if (it == 0) null else stops[it - 1])
    }
}
