package com.luminacam.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.luminacam.app.CameraViewModel
import com.luminacam.app.UiState
import com.luminacam.app.camera.CaptureMode
import com.luminacam.app.camera.ColorProfile
import com.luminacam.app.camera.LensKind

@Composable
fun ElegantProHud(state: UiState, viewModel: CameraViewModel) {
    val accent = Palette.Amber
    Box(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Chip("Pro | iOS", false, accent, viewModel::toggleTheme)
            Chip("Flash ${state.flash.name}", state.flash.ordinal > 0, accent, viewModel::cycleFlash)
            Chip(state.format.label, state.format.ordinal > 0, accent, viewModel::cycleFormat)
            Chip("HDR", state.hdr, accent, viewModel::toggleHdr)
            Chip("64MP", state.fullRes, accent, viewModel::toggleFullRes)
            Chip("Grid ${state.grid.label}", state.grid.ordinal > 0, accent, viewModel::cycleGrid)
            Chip("Zebra", state.zebra, accent, viewModel::toggleZebra)
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Palette.Black.copy(alpha = 0.85f))
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ColorProfile.entries.forEach { Chip(it.label, it == state.profile, accent) { viewModel.setProfile(it) } }
            }
            ModeControls(state, viewModel, accent)
            ChipRow {
                state.lenses.forEach {
                    Chip(it.kind.label, it.kind == state.lensKind && state.zoom == 1f, accent) { viewModel.selectLens(it.kind) }
                }
                Chip("2x", state.zoom == 2f, accent) { viewModel.selectLens(LensKind.MAIN, 2f) }
            }
            ChipRow {
                CaptureMode.entries.forEach { Chip(it.name, it == state.mode, accent) { viewModel.setMode(it) } }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GalleryThumbnail(state.lastMedia)
                Box(
                    Modifier.size(72.dp).clip(CircleShape).border(2.dp, Palette.Text, CircleShape)
                        .clickable(onClick = viewModel::shutter)
                        .semantics { contentDescription = "Shutter" },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(if (state.recording) 28.dp else 58.dp).background(
                            if (state.mode == CaptureMode.VIDEO) Palette.Red else Palette.Amber,
                            if (state.recording) RoundedCornerShape(6.dp) else CircleShape,
                        ),
                    )
                }
                Box(Modifier.size(52.dp))
            }
        }
    }
}
