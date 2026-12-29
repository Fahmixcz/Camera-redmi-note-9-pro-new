package com.luminacam.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.luminacam.app.CameraViewModel
import com.luminacam.app.R
import com.luminacam.app.UiState
import com.luminacam.app.camera.Aspect
import com.luminacam.app.camera.CaptureMode
import com.luminacam.app.camera.ColorProfile
import com.luminacam.app.camera.FlashMode
import com.luminacam.app.camera.GridMode
import com.luminacam.app.camera.LensKind
import kotlin.math.abs
import kotlin.math.roundToInt

private val MODE_WIDTH = 80.dp

@Composable
fun CameraHud(state: UiState, viewModel: CameraViewModel) {
    var panel by rememberSaveable { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Lifts the lens buttons fully inside the 4:3 frame on screens where the bottom deck starts below it.
        val lensGap = (maxHeight - 132.dp - (52.dp + maxWidth * 4f / 3f)).coerceAtLeast(0.dp)
        Column {
            TopBar(state, viewModel, panel) { panel = !panel }
            AnimatedVisibility(panel, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                SettingsPanel(state, viewModel)
            }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ModeControls(state, viewModel)
            LensSwitcher(state, viewModel, Modifier.padding(bottom = lensGap))
            Column(
                Modifier.fillMaxWidth().background(Palette.Black.copy(alpha = 0.55f)).padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ModeCarousel(state.mode, viewModel::setMode, viewModel::stepMode)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 28.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GalleryThumbnail(state.lastMedia)
                    Shutter(state, viewModel::shutter)
                    IconChip(R.drawable.ic_flip, "Flip", state.lensKind == LensKind.FRONT, {
                        viewModel.selectLens(if (state.lensKind == LensKind.FRONT) LensKind.MAIN else LensKind.FRONT)
                    }, size = 52.dp)
                }
            }
        }
    }
}

@Composable
private fun TopBar(state: UiState, viewModel: CameraViewModel, panel: Boolean, onPanel: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconChip(
                if (state.flash == FlashMode.OFF) R.drawable.ic_flash_off else R.drawable.ic_flash,
                "Flash ${state.flash.name}", state.flash != FlashMode.OFF, viewModel::cycleFlash,
            )
            if (state.flash == FlashMode.AUTO) Label("Auto", LocalStyle.current.accent, size = 11)
        }
        IconChip(R.drawable.ic_more, "More", panel, onPanel)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!state.mode.video && state.mode.frames == 1) {
                Chip(state.format.label, state.format.ordinal > 0, viewModel::cycleFormat)
            }
            if (state.mode == CaptureMode.PHOTO) Chip("HDR", state.hdr, viewModel::toggleHdr)
            Chip("Pro | iOS", false, viewModel::toggleTheme)
        }
    }
}

@Composable
private fun SettingsPanel(state: UiState, viewModel: CameraViewModel) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp)
            .background(Palette.Black.copy(alpha = 0.88f), RoundedCornerShape(16.dp))
            .border(1.dp, Palette.Border, RoundedCornerShape(16.dp))
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!state.mode.video && state.mode != CaptureMode.SQUARE) {
            Setting("Ratio") { Aspect.entries.forEach { Chip(it.label, it == state.aspect) { viewModel.setAspect(it) } } }
        }
        if (!state.mode.video) {
            Setting("Timer") {
                listOf(0, 3, 10).forEach {
                    Chip(if (it == 0) "Off" else "${it}s", it == state.timerSeconds) { viewModel.setTimer(it) }
                }
            }
        }
        Setting("Grid") { GridMode.entries.forEach { Chip(it.label, it == state.grid) { viewModel.setGrid(it) } } }
        Setting("Filter") {
            ColorProfile.entries.forEach { Chip(it.label, it == state.profile) { viewModel.setProfile(it) } }
        }
        Setting("Assist") {
            Chip("Zebra", state.zebra, viewModel::toggleZebra)
            if (state.mode == CaptureMode.PHOTO || state.mode == CaptureMode.PRO) {
                Chip("64MP", state.fullRes, viewModel::toggleFullRes)
            }
        }
        val stops = (-9..9).map { it / 3f }
        Dial("EV", stops.map { "%+.1f".format(it) }, ((state.manual.ev * 3).roundToInt() + 9).coerceIn(0, 18)) {
            viewModel.setEv(stops[it])
        }
    }
}

@Composable
private fun Setting(name: String, options: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Label(name, Palette.Dim, Modifier.padding(start = 14.dp).width(58.dp), size = 12)
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) { options() }
    }
}

@Composable
private fun LensSwitcher(state: UiState, viewModel: CameraViewModel, modifier: Modifier) {
    val options = listOf(
        LensKind.ULTRAWIDE to 1f, LensKind.MAIN to 1f, LensKind.MAIN to 2f,
    ).filter { (kind, _) -> state.lenses.any { it.kind == kind } }
    if (state.lensKind == LensKind.FRONT || state.lensKind == LensKind.MACRO) return
    // The pill nearest below the pinch zoom shows the live factor.
    val selected = options.lastOrNull { (kind, zoom) -> kind == state.lensKind && state.zoom >= zoom }
    Row(
        modifier.clip(CircleShape).background(Palette.Black.copy(alpha = 0.45f)).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { option ->
            val (kind, zoom) = option
            val active = option == selected
            val label = when {
                active && abs(state.zoom - zoom) > 0.05f -> "%.1fx".format(state.zoom)
                zoom == 2f -> "2x"
                else -> kind.label
            }
            Box(
                Modifier.size(38.dp).clip(CircleShape)
                    .background(if (active) Palette.Black.copy(alpha = 0.7f) else Palette.Surface.copy(alpha = 0.4f))
                    .clickable { viewModel.selectLens(kind, zoom) },
                contentAlignment = Alignment.Center,
            ) { Label(label, if (active) LocalStyle.current.accent else Palette.Text, bold = active, size = 11) }
        }
    }
}

@Composable
private fun ModeCarousel(mode: CaptureMode, onMode: (CaptureMode) -> Unit, onStep: (Int) -> Unit) {
    val list = rememberLazyListState(mode.ordinal)
    val step by rememberUpdatedState(onStep)
    LaunchedEffect(mode) { list.animateScrollToItem(mode.ordinal) }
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
            items(CaptureMode.entries) {
                Box(
                    Modifier.width(MODE_WIDTH).height(40.dp).clickable { onMode(it) },
                    contentAlignment = Alignment.Center,
                ) {
                    val selected = it == mode
                    Label(it.label, if (selected) LocalStyle.current.accent else Palette.Text, bold = selected, size = 12)
                }
            }
        }
    }
}

@Composable
private fun Shutter(state: UiState, onClick: () -> Unit) {
    val size by animateDpAsState(if (state.recording) 30.dp else 60.dp, label = "shutter size")
    val corner by animateDpAsState(if (state.recording) 6.dp else 30.dp, label = "shutter corner")
    val color = when {
        state.mode.video -> Palette.Red
        LocalStyle.current === ProStyle -> Palette.Amber
        else -> Palette.Text
    }
    Box(
        Modifier.size(74.dp).clip(CircleShape).border(3.dp, Palette.Text, CircleShape).clickable(onClick = onClick)
            .semantics { contentDescription = "Shutter" },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(size).background(if (state.busy) color.copy(alpha = 0.4f) else color, RoundedCornerShape(corner)))
    }
}
