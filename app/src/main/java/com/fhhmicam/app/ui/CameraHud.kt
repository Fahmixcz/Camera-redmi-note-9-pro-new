package com.fhhmicam.app.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.semantics.onClick
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.fhhmicam.app.CameraViewModel
import com.fhhmicam.app.R
import com.fhhmicam.app.UiState
import com.fhhmicam.app.camera.CaptureMode
import com.fhhmicam.app.camera.FlashMode
import com.fhhmicam.app.camera.LensKind
import com.fhhmicam.app.camera.VideoSpec
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

private val MODE_WIDTH = 80.dp
private val ZOOM_SLOT = 38.dp

private enum class Sheet { NONE, CONTROLS, MORE }

@Composable
fun CameraHud(state: UiState, viewModel: CameraViewModel, onSettings: () -> Unit, onAlbum: () -> Unit) {
    var sheet by rememberSaveable { mutableStateOf(Sheet.NONE) }
    var expanded by rememberSaveable { mutableStateOf<Tool?>(null) }
    val settings = {
        sheet = Sheet.NONE
        onSettings()
    }
    fun open(tool: Tool?) {
        expanded = tool
        sheet = Sheet.CONTROLS
    }
    fun toggle(target: Sheet) {
        sheet = if (sheet == target) Sheet.NONE else target
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Lifts the lens buttons fully inside the 4:3 frame on screens where the bottom deck starts below it.
        val lensGap = (maxHeight - 140.dp - (52.dp + maxWidth * 4f / 3f)).coerceAtLeast(0.dp)
        TopBar(state, viewModel, settings, ::open)
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (sheet == Sheet.MORE) {
                MoreGrid(state) {
                    sheet = Sheet.NONE
                    viewModel.setMode(it)
                }
            } else if (sheet == Sheet.CONTROLS) {
                ControlPanel(state, viewModel, expanded, { expanded = it }, settings) { sheet = Sheet.NONE }
            } else {
                ModeControls(state, viewModel)
                Box(Modifier.fillMaxWidth().padding(bottom = lensGap)) {
                    LensSwitcher(state, viewModel, Modifier.align(Alignment.Center))
                    Box(
                        Modifier.align(Alignment.CenterEnd).padding(end = 12.dp).size(40.dp).glass(CircleShape)
                            .clickable { open(null) }.semantics { contentDescription = "Kontrol" },
                        contentAlignment = Alignment.Center,
                    ) { SixDots(Palette.Text) }
                }
            }
            Column(
                Modifier.fillMaxWidth().background(Palette.Black.copy(alpha = 0.55f)).padding(bottom = 12.dp)
                    // As on iOS: swipe up from the mode names for the controls, down to put them away.
                    .pointerInput(Unit) {
                        var travel = 0f
                        detectVerticalDragGestures(
                            onDragStart = { travel = 0f },
                            onDragEnd = {
                                if (travel < -32.dp.toPx()) open(null)
                                else if (travel > 32.dp.toPx()) sheet = Sheet.NONE
                            },
                        ) { _, delta -> travel += delta }
                    },
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Deck(state, viewModel)
                // The iPhone clears this row while recording; the space stays so the shutter does not move.
                if (state.recording) Spacer(Modifier.height(48.dp)) else Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GalleryThumbnail(state.lastMedia, onAlbum)
                    Box(Modifier.weight(1f).glass(CircleShape).padding(4.dp)) {
                        ModeBar(state.mode, viewModel::setMode, viewModel::stepMode) { toggle(Sheet.MORE) }
                    }
                    IconChip(R.drawable.ic_flip, "Flip", state.lensKind == LensKind.FRONT, {
                        viewModel.selectLens(if (state.lensKind == LensKind.FRONT) LensKind.MAIN else LensKind.FRONT)
                    }, size = 48.dp)
                }
            }
        }
    }
}

@Composable
private fun TopBar(state: UiState, viewModel: CameraViewModel, onSettings: () -> Unit, onExpand: (Tool?) -> Unit) {
    val prefs = state.prefs
    Box(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 8.dp)) {
        Row(
            Modifier.align(Alignment.CenterStart),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tool.entries.filter { it in prefs.tools && it.availableIn(state.mode) }.forEach {
                ToolButton(it, state, viewModel, 36, onSettings) { onExpand(it) }
            }
            if (state.flash == FlashMode.AUTO || state.flash == FlashMode.TORCH) {
                Label(state.flash.label, LocalStyle.current.accent, size = 11)
            }
            if (state.manual.ev != 0f) Chip("%+.1f".format(state.manual.ev), true) { viewModel.setEv(0f) }
        }
        Box(Modifier.align(Alignment.CenterEnd)) {
            if (state.mode == CaptureMode.VIDEO || state.mode == CaptureMode.CINEMA) {
                Chip(prefs.videoSpec.label, false) {
                    viewModel.setPrefs(prefs.copy(videoSpec = VideoSpec.entries.next(prefs.videoSpec)))
                }
            } else if (!state.mode.video && state.mode.frames == 1) {
                Chip(prefs.format.label, prefs.format.ordinal > 0, viewModel::cycleFormat)
            }
        }
    }
}

@Composable
fun SixDots(color: Color) {
    Canvas(Modifier.padding(10.dp).size(20.dp)) {
        repeat(6) {
            drawCircle(color, 2.dp.toPx(), Offset(size.width * (it % 3 * 0.4f + 0.1f), size.height * (it / 3 * 0.4f + 0.3f)))
        }
    }
}

/** Modes outside the bar. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MoreGrid(state: UiState, onPick: (CaptureMode) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).glass(RoundedCornerShape(24.dp)).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        maxItemsInEachRow = 3,
    ) {
        CaptureMode.entries.filterNot { it.primary }.forEach { mode ->
            val active = mode == state.mode
            Box(
                Modifier.size(104.dp, 56.dp).clip(RoundedCornerShape(14.dp))
                    .background(Palette.Black.copy(alpha = 0.35f))
                    .clickable { onPick(mode) },
                contentAlignment = Alignment.Center,
            ) { Label(mode.label, if (active) LocalStyle.current.accent else Palette.Text, size = 11) }
        }
    }
}

@Composable
private fun LensSwitcher(state: UiState, viewModel: CameraViewModel, modifier: Modifier) {
    if (state.lensKind == LensKind.FRONT || state.lensKind == LensKind.MACRO) return
    val main = state.lenses.firstOrNull { it.kind == LensKind.MAIN } ?: return
    val haptics = LocalHapticFeedback.current
    val wide = main.minZoom < 1f || state.lenses.any { it.kind == LensKind.ULTRAWIDE }
    val steps = listOf(1f, 2f, 3f, 6f).filter { it <= main.maxZoom.coerceAtLeast(1f) }
    val onWide = state.lensKind == LensKind.ULTRAWIDE || state.zoom < 1f
    val selected = if (onWide) 0 else steps.indexOfLast { state.zoom >= it - 0.001f } + 1
    val offset by animateDpAsState(ZOOM_SLOT * selected, spring(0.72f, 420f), label = "zoom slide")
    fun pick(action: () -> Unit) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        action()
    }
    Box(
        modifier.glass(CircleShape).padding(3.dp).pointerInput(Unit) {
            detectHorizontalDragGestures { _, delta -> viewModel.pinch(exp(delta / 160.dp.toPx())) }
        },
    ) {
        Box(Modifier.offset(x = offset).size(ZOOM_SLOT).clip(CircleShape).background(Palette.Black.copy(alpha = 0.65f)))
        Row {
            (listOf(null) + steps).forEachIndexed { index, step ->
                val active = index == selected
                val preset = step?.roundToInt()?.toString() ?: ".5"
                val label = when {
                    active && step != null && abs(state.zoom - step) > 0.05f -> "%.1f×".format(state.zoom)
                    active -> "$preset×"
                    else -> preset
                }
                val color = when {
                    active -> LocalStyle.current.accent
                    step == null && !wide -> Palette.Dim
                    else -> Palette.Text
                }
                Box(
                    Modifier.size(ZOOM_SLOT).clip(CircleShape).clickable {
                        pick { if (step == null) viewModel.selectWide() else viewModel.selectLens(LensKind.MAIN, step) }
                    },
                    contentAlignment = Alignment.Center,
                ) { Label(label, color, bold = active, size = 11) }
            }
        }
    }
}

@Composable
fun LiveButton(on: Boolean, diameter: Int, onClick: () -> Unit) {
    val color = if (on) LocalStyle.current.accent else Palette.Text
    Box(
        Modifier.size(diameter.dp).glass(CircleShape).clickable(onClick = onClick)
            .semantics { contentDescription = "Live Photo" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(20.dp)) {
            val line = 1.3.dp.toPx()
            drawCircle(color, size.minDimension * 0.12f)
            drawCircle(color, size.minDimension * 0.28f, style = Stroke(line))
            drawCircle(
                color, size.minDimension * 0.46f,
                style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(line, line * 1.6f))),
            )
            if (!on) drawLine(color, Offset.Zero, Offset(size.width, size.height), line)
        }
    }
}

@Composable
private fun ModeBar(mode: CaptureMode, onMode: (CaptureMode) -> Unit, onStep: (Int) -> Unit, onMore: () -> Unit) {
    val modes: List<CaptureMode?> = CaptureMode.entries.filter { it.primary || it == mode } + null
    val index = modes.indexOf(mode)
    val list = rememberLazyListState(index)
    val step by rememberUpdatedState(onStep)
    LaunchedEffect(mode) { list.animateScrollToItem(index) }
    BoxWithConstraints(
        Modifier.fillMaxWidth().pointerInput(Unit) {
            var travel = 0f
            detectHorizontalDragGestures(
                onDragStart = { travel = 0f },
                onDragEnd = { if (abs(travel) > 32.dp.toPx()) step(if (travel < 0) 1 else -1) },
            ) { _, delta -> travel += delta }
        },
    ) {
        // Side padding of half the remaining width parks the selected mode in the middle.
        LazyRow(state = list, userScrollEnabled = false, contentPadding = PaddingValues(horizontal = (maxWidth - MODE_WIDTH) / 2)) {
            items(modes) {
                Box(
                    Modifier.width(MODE_WIDTH).height(40.dp).clip(CircleShape)
                        .background(if (it == mode) Palette.Text.copy(alpha = 0.16f) else Color.Transparent)
                        .clickable { if (it == null) onMore() else onMode(it) },
                    contentAlignment = Alignment.Center,
                ) {
                    val selected = it == mode
                    Label(
                        it?.label ?: "LAINNYA", if (selected) LocalStyle.current.accent else Palette.Text,
                        bold = selected, size = 12,
                    )
                }
            }
        }
    }
}

@Composable
private fun Deck(state: UiState, viewModel: CameraViewModel) {
    Box(Modifier.fillMaxWidth().height(80.dp).padding(horizontal = 32.dp)) {
        if (state.recording && (state.mode == CaptureMode.VIDEO || state.mode == CaptureMode.CINEMA)) {
            Box(Modifier.align(Alignment.CenterStart)) {
                Chip(if (state.paused) "Lanjut" else "Jeda", state.paused, viewModel::togglePause)
            }
        }
        Box(Modifier.align(Alignment.Center)) {
            Shutter(state, { viewModel.shutter() }, viewModel::quickTake, viewModel::endQuickTake)
        }
        if (state.recording) {
            Box(
                Modifier.align(Alignment.CenterEnd).size(48.dp).border(2.dp, Palette.Text, CircleShape).padding(5.dp)
                    .clip(CircleShape).background(Palette.Text).clickable(onClick = viewModel::snapshot)
                    .semantics { contentDescription = "Foto saat merekam" },
            )
        }
    }
}

@Composable
private fun Shutter(state: UiState, onClick: () -> Unit, onHold: () -> Boolean, onRelease: () -> Unit) {
    val click by rememberUpdatedState(onClick)
    val hold by rememberUpdatedState(onHold)
    val release by rememberUpdatedState(onRelease)
    val size by animateDpAsState(if (state.recording) 30.dp else 60.dp, spring(0.78f, 420f), label = "shutter size")
    val corner by animateDpAsState(if (state.recording) 6.dp else 30.dp, spring(0.78f, 420f), label = "shutter corner")
    val color = when {
        state.mode.video -> Palette.Red
        LocalStyle.current === ProStyle -> Palette.Amber
        else -> Palette.Text
    }
    val accent = LocalStyle.current.accent
    Box(
        Modifier.size(72.dp).clip(CircleShape).border(3.dp, Palette.Text.copy(alpha = 0.85f), CircleShape)
            .pointerInput(Unit) {
                var held = false
                detectTapGestures(
                    onTap = { click() },
                    onLongPress = { held = hold() },
                    onPress = {
                        tryAwaitRelease()
                        if (held) release()
                        held = false
                    },
                )
            }
            .semantics {
                contentDescription = "Rana"
                onClick {
                    click()
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(size).background(if (state.busy) color.copy(alpha = 0.4f) else color, RoundedCornerShape(corner)))
        state.progress?.let {
            Canvas(Modifier.fillMaxSize().padding(2.dp)) {
                drawArc(accent, -90f, 360f * it, useCenter = false, style = Stroke(4.dp.toPx()))
            }
        }
    }
}
