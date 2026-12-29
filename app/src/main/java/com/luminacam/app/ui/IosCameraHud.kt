package com.luminacam.app.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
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
import com.luminacam.app.UiState
import com.luminacam.app.camera.Aspect
import com.luminacam.app.camera.CaptureMode
import com.luminacam.app.camera.ColorProfile
import com.luminacam.app.camera.LensKind

@Composable
fun IosCameraHud(state: UiState, viewModel: CameraViewModel) {
    var drawer by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().background(Palette.Black.copy(alpha = 0.45f))) {
            Row(
                Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Chip("Flash ${state.flash.name}", state.flash.ordinal > 0, Palette.Yellow, viewModel::cycleFlash)
                Chip(if (drawer) "▼" else "▲", drawer, Palette.Yellow) { drawer = !drawer }
                Chip("Pro | iOS", false, Palette.Yellow, viewModel::toggleTheme)
                Chip(state.format.label, state.format.ordinal > 0, Palette.Yellow, viewModel::cycleFormat)
                Chip("HDR", state.hdr, Palette.Yellow, viewModel::toggleHdr)
            }
            if (drawer) Drawer(state, viewModel)
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Palette.Black.copy(alpha = 0.45f))
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ModeControls(state, viewModel, Palette.Yellow)
            LensCapsule(state, viewModel)
            ModeCarousel(state.mode, viewModel::setMode)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GalleryThumbnail(state.lastMedia)
                Shutter(state, viewModel::shutter)
                Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                    Chip("Flip", state.lensKind == LensKind.FRONT, Palette.Yellow) {
                        viewModel.selectLens(if (state.lensKind == LensKind.FRONT) LensKind.MAIN else LensKind.FRONT)
                    }
                }
            }
        }
    }
}

@Composable
private fun Drawer(state: UiState, viewModel: CameraViewModel) {
    Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChipRow { Aspect.entries.forEach { Chip(it.label, it == state.aspect, Palette.Yellow) { viewModel.setAspect(it) } } }
        ChipRow {
            listOf(0, 3, 10).forEach {
                Chip(if (it == 0) "Timer Off" else "${it}s", it == state.timerSeconds, Palette.Yellow) { viewModel.setTimer(it) }
            }
        }
        ChipRow {
            Chip("Grid ${state.grid.label}", state.grid.ordinal > 0, Palette.Yellow, viewModel::cycleGrid)
            Chip("Zebra", state.zebra, Palette.Yellow, viewModel::toggleZebra)
            Chip("64MP", state.fullRes, Palette.Yellow, viewModel::toggleFullRes)
        }
        val stops = (-9..9).map { it / 3f }
        Dial("EV", stops.map { "%+.1f".format(it) }, ((state.manual.ev * 3).toInt() + 9).coerceIn(0, 18), Palette.Yellow) {
            viewModel.setEv(stops[it])
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ColorProfile.entries.forEach { Chip(it.label, it == state.profile, Palette.Yellow) { viewModel.setProfile(it) } }
        }
    }
}

@Composable
private fun LensCapsule(state: UiState, viewModel: CameraViewModel) {
    Row(Modifier.clip(CircleShape).background(Palette.Surface.copy(alpha = 0.85f)).padding(4.dp)) {
        val options = listOf(
            LensKind.ULTRAWIDE to 1f, LensKind.MAIN to 1f, LensKind.MAIN to 2f, LensKind.MACRO to 1f,
        ).filter { (kind, _) -> state.lenses.any { it.kind == kind } }
        options.forEach { (kind, zoom) ->
            val active = state.lensKind == kind && state.zoom == zoom
            Box(
                Modifier.size(56.dp, 40.dp).clip(CircleShape).clickable { viewModel.selectLens(kind, zoom) },
                contentAlignment = Alignment.Center,
            ) { Label(if (zoom == 2f) "2x" else kind.label, if (active) Palette.Yellow else Palette.Text, bold = active) }
        }
    }
}

@Composable
private fun ModeCarousel(mode: CaptureMode, onMode: (CaptureMode) -> Unit) {
    val current by rememberUpdatedState(mode)
    Row(
        Modifier.fillMaxWidth().pointerInput(Unit) {
            var travel = 0f
            detectHorizontalDragGestures(
                onDragStart = { travel = 0f },
                onDragEnd = {
                    val step = if (travel < -40.dp.toPx()) 1 else if (travel > 40.dp.toPx()) -1 else 0
                    val next = (current.ordinal + step).coerceIn(0, CaptureMode.entries.lastIndex)
                    if (step != 0) onMode(CaptureMode.entries[next])
                },
            ) { _, delta -> travel += delta }
        },
        horizontalArrangement = Arrangement.Center,
    ) {
        CaptureMode.entries.forEach {
            Label(
                it.name,
                if (it == mode) Palette.Yellow else Palette.Text,
                Modifier.clickable { onMode(it) }.padding(horizontal = 14.dp, vertical = 10.dp),
                bold = it == mode,
            )
        }
    }
}

@Composable
private fun Shutter(state: UiState, onClick: () -> Unit) {
    val size by animateDpAsState(if (state.recording) 30.dp else 62.dp, label = "shutter size")
    val corner by animateDpAsState(if (state.recording) 6.dp else 31.dp, label = "shutter corner")
    Box(
        Modifier.size(76.dp).clip(CircleShape).border(3.dp, Palette.Text, CircleShape).clickable(onClick = onClick)
            .semantics { contentDescription = "Shutter" },
        contentAlignment = Alignment.Center,
    ) {
        val color = if (state.mode == CaptureMode.VIDEO) Palette.Red else Palette.Text
        Box(Modifier.size(size).background(color, RoundedCornerShape(corner)))
    }
}
