package com.luminacam.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.luminacam.app.CameraViewModel
import com.luminacam.app.UiState
import com.luminacam.app.camera.CaptureMode
import com.luminacam.app.camera.VideoSpec
import com.luminacam.app.camera.shutterLabel
import kotlin.math.abs
import kotlin.math.roundToInt

private val SHUTTERS: List<Long> = listOf(
    8000, 6400, 5000, 4000, 3200, 2500, 2000, 1600, 1250, 1000, 800, 640, 500, 400, 320, 250, 200, 160, 125, 100,
    80, 60, 50, 40, 30, 25, 20, 15, 13, 10, 8, 6, 5, 4, 3,
).map { 1_000_000_000L / it } + listOf(0.5, 0.6, 0.8, 1.0, 2.0, 4.0, 8.0, 15.0, 30.0, 32.0).map { (it * 1e9).toLong() }

private val ISOS = listOf(
    100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400,
)

private enum class Param(val label: String) { SHUTTER("SS"), ISO("ISO"), FOCUS("MF"), WB("WB"), EV("EV") }

/** Shooting controls for PRO, MACRO and VIDEO, shared by both themes. */
@Composable
fun ModeControls(state: UiState, viewModel: CameraViewModel) {
    if (state.mode !in listOf(CaptureMode.VIDEO, CaptureMode.PRO, CaptureMode.MACRO)) return
    Column(
        Modifier.background(Palette.Black.copy(alpha = 0.55f)).padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (state.mode) {
            CaptureMode.VIDEO -> {
                ChipRow {
                    VideoSpec.entries.forEach {
                        Chip(it.label, it == state.videoSpec) { viewModel.setVideoSpec(it) }
                    }
                }
                ChipRow {
                    listOf(30, 60, 100).forEach {
                        Chip("$it Mbps", it == state.bitrateMbps) { viewModel.setBitrate(it) }
                    }
                }
            }
            CaptureMode.PRO -> ParamDials(state, viewModel, Param.entries)
            CaptureMode.MACRO -> ParamDials(state, viewModel, listOf(Param.FOCUS, Param.EV))
            else -> Unit
        }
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
    ChipRow { params.forEach { Chip(it.label, it == param) { selected = it } } }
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
