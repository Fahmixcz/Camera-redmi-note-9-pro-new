package com.fhhmicam.app.ui

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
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
import com.fhhmicam.app.camera.Aspect
import com.fhhmicam.app.camera.CaptureMode
import com.fhhmicam.app.camera.ColorProfile
import com.fhhmicam.app.camera.FlashMode
import com.fhhmicam.app.camera.GridMode
import com.fhhmicam.app.camera.LensKind
import com.fhhmicam.app.camera.VideoSpec
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

private val MODE_WIDTH = 104.dp
private val ZOOM_SLOT = 38.dp

private enum class Sheet { NONE, CONTROLS, MORE }

@Composable
fun CameraHud(state: UiState, viewModel: CameraViewModel, onSettings: () -> Unit, onLive: (Uri) -> Unit) {
    var sheet by rememberSaveable { mutableStateOf(Sheet.NONE) }
    fun toggle(target: Sheet) {
        sheet = if (sheet == target) Sheet.NONE else target
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Lifts the lens buttons fully inside the 4:3 frame on screens where the bottom deck starts below it.
        val lensGap = (maxHeight - 140.dp - (52.dp + maxWidth * 4f / 3f)).coerceAtLeast(0.dp)
        Column {
            TopBar(state, viewModel, sheet == Sheet.CONTROLS, { toggle(Sheet.CONTROLS) }, onSettings)
            AnimatedVisibility(
                sheet == Sheet.CONTROLS,
                enter = expandVertically(spring(0.78f, 420f)) + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) { ControlSheet(state, viewModel, onSettings) }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (sheet == Sheet.MORE) {
                MoreGrid(state) {
                    sheet = Sheet.NONE
                    if (it == null) viewModel.toggleFullRes() else viewModel.setMode(it)
                }
            } else {
                ModeControls(state, viewModel)
                LensSwitcher(state, viewModel, Modifier.padding(bottom = lensGap))
            }
            Column(
                Modifier.fillMaxWidth().background(Palette.Black.copy(alpha = 0.55f)).padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ModeBar(state.mode, viewModel::setMode, viewModel::stepMode) { toggle(Sheet.MORE) }
                Deck(state, viewModel, onLive)
            }
        }
    }
}

@Composable
private fun TopBar(
    state: UiState,
    viewModel: CameraViewModel,
    open: Boolean,
    onChevron: () -> Unit,
    onSettings: () -> Unit,
) {
    val prefs = state.prefs
    Box(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 8.dp)) {
        Row(
            Modifier.align(Alignment.CenterStart),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconChip(
                if (state.flash == FlashMode.OFF) R.drawable.ic_flash_off else R.drawable.ic_flash,
                "Flash ${state.flash.label}", state.flash != FlashMode.OFF, viewModel::cycleFlash, size = 36.dp,
            )
            if (state.flash == FlashMode.AUTO || state.flash == FlashMode.TORCH) {
                Label(state.flash.label, LocalStyle.current.accent, size = 11)
            }
            if (state.mode == CaptureMode.PHOTO) {
                Chip("HDR", state.hdr, viewModel::toggleHdr)
                LiveButton(prefs.live) { viewModel.setPrefs(prefs.copy(live = !prefs.live)) }
            }
            if (state.manual.ev != 0f) Chip("%+.1f".format(state.manual.ev), true) { viewModel.setEv(0f) }
        }
        Box(
            Modifier.align(Alignment.Center).size(28.dp).glass(CircleShape).clickable(onClick = onChevron)
                .semantics { contentDescription = "Kontrol" },
            contentAlignment = Alignment.Center,
        ) {
            val color = if (open) LocalStyle.current.accent else Palette.Text
            Canvas(Modifier.size(12.dp, 6.dp)) {
                val tip = if (open) size.height else 0f
                val ends = size.height - tip
                val width = 1.5.dp.toPx()
                drawLine(color, center.copy(x = 0f, y = ends), center.copy(y = tip), width)
                drawLine(color, center.copy(y = tip), center.copy(x = size.width, y = ends), width)
            }
        }
        Row(
            Modifier.align(Alignment.CenterEnd),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.mode == CaptureMode.VIDEO || state.mode == CaptureMode.CINEMA) {
                Chip(prefs.videoSpec.label, false) {
                    viewModel.setPrefs(prefs.copy(videoSpec = VideoSpec.entries.next(prefs.videoSpec)))
                }
            } else if (!state.mode.video && state.mode.frames == 1) {
                Chip(prefs.format.label, prefs.format.ordinal > 0, viewModel::cycleFormat)
            }
            Chip(if (prefs.ios) "Glass" else "Pro", false) { viewModel.setPrefs(prefs.copy(ios = !prefs.ios)) }
            IconChip(R.drawable.ic_settings, "Setelan", false, onSettings, size = 36.dp)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ControlSheet(state: UiState, viewModel: CameraViewModel, onSettings: () -> Unit) {
    val prefs = state.prefs
    val set = viewModel::setPrefs
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).glass(RoundedCornerShape(24.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!state.mode.video && state.mode != CaptureMode.SQUARE) {
            Setting("Rasio") { Aspect.entries.forEach { Chip(it.label, it == prefs.aspect) { set(prefs.copy(aspect = it)) } } }
        }
        if (!state.mode.video) {
            Setting("Timer") {
                listOf(0, 3, 5, 10).forEach {
                    Chip(if (it == 0) "Off" else "${it}s", it == state.timerSeconds) { viewModel.setTimer(it) }
                }
            }
        }
        FilterStrip(state, viewModel)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("Garis bantu ${prefs.grid.label}", prefs.grid != GridMode.OFF) {
                set(prefs.copy(grid = GridMode.entries.next(prefs.grid)))
            }
            Chip("Puncak fokus", prefs.peaking) { set(prefs.copy(peaking = !prefs.peaking)) }
            Chip("Zebra ${prefs.zebra.label}", prefs.zebra != Zebra.OFF) {
                set(prefs.copy(zebra = Zebra.entries.next(prefs.zebra)))
            }
            Chip("False color", prefs.falseColor) { set(prefs.copy(falseColor = !prefs.falseColor)) }
            Chip("Tilt-shift", prefs.tiltShift) { set(prefs.copy(tiltShift = !prefs.tiltShift)) }
            Chip("Bingkai film", prefs.cinemaFrame) { set(prefs.copy(cinemaFrame = !prefs.cinemaFrame)) }
            if (state.mode.video) {
                Chip("Stabilisasi", prefs.stabilize) { set(prefs.copy(stabilize = !prefs.stabilize)) }
            }
            Chip("Setelan", false, onSettings)
        }
        val stops = (-9..9).map { it / 3f }
        Dial("EV", stops.map { "%+.1f".format(it) }, ((state.manual.ev * 3).roundToInt() + 9).coerceIn(0, 18)) {
            viewModel.setEv(stops[it])
        }
    }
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

@Composable
private fun Setting(name: String, options: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Label(name, Palette.Faded, Modifier.width(52.dp), size = 12)
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) { options() }
    }
}

/** Modes outside the bar; null stands for the 64MP toggle. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MoreGrid(state: UiState, onPick: (CaptureMode?) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).glass(RoundedCornerShape(24.dp)).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        maxItemsInEachRow = 3,
    ) {
        (CaptureMode.entries.filterNot { it.primary } + null).forEach { mode ->
            val active = if (mode == null) state.fullRes else mode == state.mode
            Box(
                Modifier.size(104.dp, 56.dp).clip(RoundedCornerShape(14.dp))
                    .background(Palette.Black.copy(alpha = 0.35f))
                    .clickable { onPick(mode) },
                contentAlignment = Alignment.Center,
            ) { Label(mode?.label ?: "64MP", if (active) LocalStyle.current.accent else Palette.Text, size = 11) }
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
private fun LiveButton(on: Boolean, onClick: () -> Unit) {
    val color = if (on) LocalStyle.current.accent else Palette.Text
    Box(
        Modifier.size(36.dp).glass(CircleShape).clickable(onClick = onClick)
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
                    Modifier.width(MODE_WIDTH).height(40.dp).clickable { if (it == null) onMore() else onMode(it) },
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
private fun Deck(state: UiState, viewModel: CameraViewModel, onLive: (Uri) -> Unit) {
    Box(Modifier.fillMaxWidth().height(80.dp).padding(horizontal = 32.dp)) {
        Box(Modifier.align(Alignment.CenterStart)) { GalleryThumbnail(state.lastMedia, onLive) }
        Box(Modifier.align(Alignment.Center)) { Shutter(state) { viewModel.shutter() } }
        Box(Modifier.align(Alignment.CenterEnd)) {
            if (state.recording) {
                Box(
                    Modifier.size(48.dp).border(2.dp, Palette.Text, CircleShape).padding(5.dp).clip(CircleShape)
                        .background(Palette.Text).clickable(onClick = viewModel::snapshot)
                        .semantics { contentDescription = "Foto saat merekam" },
                )
            } else {
                IconChip(R.drawable.ic_flip, "Flip", state.lensKind == LensKind.FRONT, {
                    viewModel.selectLens(if (state.lensKind == LensKind.FRONT) LensKind.MAIN else LensKind.FRONT)
                }, size = 48.dp)
            }
        }
    }
}

@Composable
private fun Shutter(state: UiState, onClick: () -> Unit) {
    val size by animateDpAsState(if (state.recording) 30.dp else 60.dp, spring(0.78f, 420f), label = "shutter size")
    val corner by animateDpAsState(if (state.recording) 6.dp else 30.dp, spring(0.78f, 420f), label = "shutter corner")
    val color = when {
        state.mode.video -> Palette.Red
        LocalStyle.current === ProStyle -> Palette.Amber
        else -> Palette.Text
    }
    val accent = LocalStyle.current.accent
    Box(
        Modifier.size(72.dp).clip(CircleShape).border(3.dp, Palette.Text, CircleShape).clickable(onClick = onClick)
            .semantics { contentDescription = "Rana" },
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
