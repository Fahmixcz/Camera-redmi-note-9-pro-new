package com.fhhmicam.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.fhhmicam.app.CameraViewModel
import com.fhhmicam.app.R
import com.fhhmicam.app.UiState
import com.fhhmicam.app.camera.Aspect
import com.fhhmicam.app.camera.CaptureMode
import com.fhhmicam.app.camera.ColorProfile
import com.fhhmicam.app.camera.FlashMode
import com.fhhmicam.app.camera.GridMode
import kotlin.math.roundToInt

/** Everything in the control panel; any of them can be pinned to the row above the viewfinder. */
enum class Tool(val label: String, val expands: Boolean = false) {
    FLASH("Flash"),
    LIVE("Live"),
    TIMER("Timer", expands = true),
    EXPOSURE("Eksposur", expands = true),
    STYLES("Gaya", expands = true),
    ASPECT("Rasio", expands = true),
    HDR("HDR"),
    FULL_RES("64MP"),
    GRID("Garis bantu"),
    PEAKING("Puncak fokus"),
    ZEBRA("Zebra"),
    FALSE_COLOR("False color"),
    TILT_SHIFT("Tilt-shift"),
    FRAME("Bingkai film"),
    STABILIZE("Stabilisasi"),
    THEME("Tema"),
    SETTINGS("Setelan"),
}

private const val MAX_PINNED = 4

fun Tool.availableIn(mode: CaptureMode) = when (this) {
    Tool.LIVE, Tool.HDR -> mode == CaptureMode.PHOTO
    Tool.FULL_RES -> mode == CaptureMode.PHOTO || mode == CaptureMode.PRO
    Tool.TIMER -> !mode.video
    Tool.ASPECT -> !mode.video && mode != CaptureMode.SQUARE
    Tool.STABILIZE -> mode.video || mode == CaptureMode.PHOTO
    else -> true
}

private fun Tool.value(s: UiState): String = when (this) {
    Tool.TIMER -> if (s.timerSeconds == 0) "Off" else "${s.timerSeconds}s"
    Tool.EXPOSURE -> "%+.1f".format(s.manual.ev)
    Tool.STYLES -> s.prefs.profile.label.take(3)
    Tool.ASPECT -> s.prefs.aspect.label
    Tool.HDR -> "HDR"
    Tool.FULL_RES -> "64"
    Tool.GRID -> s.prefs.grid.label
    Tool.ZEBRA -> s.prefs.zebra.label
    Tool.THEME -> if (s.prefs.ios) "Glass" else "Pro"
    Tool.PEAKING -> "PF"
    Tool.FALSE_COLOR -> "FC"
    Tool.TILT_SHIFT -> "TS"
    Tool.FRAME -> "2.39"
    Tool.STABILIZE -> "EIS"
    Tool.FLASH, Tool.LIVE, Tool.SETTINGS -> ""
}

private fun Tool.isOn(s: UiState): Boolean = when (this) {
    Tool.FLASH -> s.flash != FlashMode.OFF
    Tool.LIVE -> s.prefs.live
    Tool.TIMER -> s.timerSeconds > 0
    Tool.EXPOSURE -> s.manual.ev != 0f
    Tool.STYLES -> s.prefs.profile != ColorProfile.NATURAL
    Tool.HDR -> s.hdr
    Tool.FULL_RES -> s.fullRes
    Tool.GRID -> s.prefs.grid != GridMode.OFF
    Tool.PEAKING -> s.prefs.peaking
    Tool.ZEBRA -> s.prefs.zebra != Zebra.OFF
    Tool.FALSE_COLOR -> s.prefs.falseColor
    Tool.TILT_SHIFT -> s.prefs.tiltShift
    Tool.FRAME -> s.prefs.cinemaFrame
    Tool.STABILIZE -> s.prefs.stabilize
    Tool.ASPECT, Tool.THEME, Tool.SETTINGS -> false
}

private fun Tool.apply(s: UiState, viewModel: CameraViewModel, onSettings: () -> Unit) {
    val prefs = s.prefs
    val set = viewModel::setPrefs
    when (this) {
        Tool.FLASH -> viewModel.cycleFlash()
        Tool.LIVE -> set(prefs.copy(live = !prefs.live))
        Tool.HDR -> viewModel.toggleHdr()
        Tool.FULL_RES -> viewModel.toggleFullRes()
        Tool.GRID -> set(prefs.copy(grid = GridMode.entries.next(prefs.grid)))
        Tool.PEAKING -> set(prefs.copy(peaking = !prefs.peaking))
        Tool.ZEBRA -> set(prefs.copy(zebra = Zebra.entries.next(prefs.zebra)))
        Tool.FALSE_COLOR -> set(prefs.copy(falseColor = !prefs.falseColor))
        Tool.TILT_SHIFT -> set(prefs.copy(tiltShift = !prefs.tiltShift))
        Tool.FRAME -> set(prefs.copy(cinemaFrame = !prefs.cinemaFrame))
        Tool.STABILIZE -> set(prefs.copy(stabilize = !prefs.stabilize))
        Tool.THEME -> set(prefs.copy(ios = !prefs.ios))
        Tool.SETTINGS -> onSettings()
        Tool.TIMER, Tool.EXPOSURE, Tool.STYLES, Tool.ASPECT -> Unit
    }
}

/** A round control as in the iOS camera; [description] names it where there is no caption. */
@Composable
fun ToolButton(
    tool: Tool, state: UiState, viewModel: CameraViewModel, size: Int, onSettings: () -> Unit, onExpand: () -> Unit,
) {
    val on = tool.isOn(state)
    val color = if (on) LocalStyle.current.accent else Palette.Text
    val description = when (tool) {
        Tool.FLASH -> "Flash ${state.flash.label}"
        Tool.LIVE -> "Live Photo"
        else -> tool.label
    }
    val click = { if (tool.expands) onExpand() else tool.apply(state, viewModel, onSettings) }
    when (tool) {
        Tool.LIVE -> LiveButton(on, size, click)
        Tool.FLASH, Tool.SETTINGS -> IconChip(
            when {
                tool == Tool.SETTINGS -> R.drawable.ic_settings
                on -> R.drawable.ic_flash
                else -> R.drawable.ic_flash_off
            },
            description, on, click, size = size.dp,
        )
        else -> Box(
            Modifier.size(size.dp).glass(CircleShape).clickable(onClick = click)
                .semantics { contentDescription = description },
            contentAlignment = Alignment.Center,
        ) { Label(tool.value(state), color, size = 11) }
    }
}

/** The panel behind the six-dot button. "Edit" turns every tap into pin or unpin for the top row. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ControlPanel(
    state: UiState,
    viewModel: CameraViewModel,
    expanded: Tool?,
    onExpand: (Tool?) -> Unit,
    onSettings: () -> Unit,
    onClose: () -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    val prefs = state.prefs
    fun pin(tool: Tool) {
        val pinned = if (tool in prefs.tools) prefs.tools - tool else prefs.tools + tool
        if (pinned.size <= MAX_PINNED) viewModel.setPrefs(prefs.copy(tools = pinned))
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).glass(RoundedCornerShape(28.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Chip(if (editing) "Beres" else "Edit", editing) {
                editing = !editing
                onExpand(null)
            }
            Box(
                Modifier.clip(CircleShape).clickable(onClick = onClose).semantics { contentDescription = "Kontrol" },
            ) { SixDots(LocalStyle.current.accent) }
        }
        when (expanded.takeUnless { editing }) {
            Tool.TIMER -> Options {
                listOf(0, 3, 5, 10).forEach {
                    Chip(if (it == 0) "Off" else "${it}s", it == state.timerSeconds) { viewModel.setTimer(it) }
                }
            }
            Tool.ASPECT -> Options {
                Aspect.entries.forEach { Chip(it.label, it == prefs.aspect) { viewModel.setPrefs(prefs.copy(aspect = it)) } }
            }
            Tool.EXPOSURE -> {
                val stops = (-9..9).map { it / 3f }
                Dial("EV", stops.map { "%+.1f".format(it) }, ((state.manual.ev * 3).roundToInt() + 9).coerceIn(0, 18)) {
                    viewModel.setEv(stops[it])
                }
            }
            Tool.STYLES -> FilterStrip(state, viewModel)
            else -> Unit
        }
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            maxItemsInEachRow = 4,
        ) {
            Tool.entries.filter { it.availableIn(state.mode) }.forEach { tool ->
                Column(Modifier.width(80.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box {
                        ToolButton(tool, state, viewModel, 52, onSettings) {
                            onExpand(tool.takeUnless { it == expanded })
                        }
                        // Covers the button while editing so a tap pins instead of toggling.
                        if (editing) {
                            val pinned = tool in prefs.tools
                            Box(
                                Modifier.matchParentSize().clip(CircleShape)
                                    .border(2.dp, if (pinned) LocalStyle.current.accent else Palette.Dim, CircleShape)
                                    .clickable { pin(tool) },
                            )
                        }
                    }
                    val color = if (editing && tool in prefs.tools) LocalStyle.current.accent else Palette.Text
                    Label(tool.label, color, Modifier.clickable(enabled = editing) { pin(tool) }, size = 10)
                }
            }
        }
    }
}

@Composable
private fun Options(chips: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) { chips() }
}

@Composable
private fun FilterStrip(state: UiState, viewModel: CameraViewModel) {
    val thumbnails by viewModel.renderer.thumbnails.collectAsState()
    DisposableEffect(Unit) {
        viewModel.wantThumbnails(true)
        onDispose { viewModel.wantThumbnails(false) }
    }
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ColorProfile.entries.forEach { profile ->
            val active = profile == state.prefs.profile
            Column(
                Modifier.clickable { viewModel.setPrefs(state.prefs.copy(profile = profile)) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val shape = RoundedCornerShape(10.dp)
                val accent = if (active) LocalStyle.current.accent else Palette.Border
                Box(Modifier.size(56.dp).clip(shape).background(Palette.Surface).border(1.5.dp, accent, shape)) {
                    thumbnails.getOrNull(profile.ordinal)?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
                }
                Label(profile.label, if (active) LocalStyle.current.accent else Palette.Text, size = 11)
            }
        }
    }
}
