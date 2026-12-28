package com.luminacam.app.ui

import android.content.Context
import android.opengl.GLSurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.luminacam.app.CameraViewModel
import com.luminacam.app.UiState
import com.luminacam.app.camera.GridMode

/** The viewfinder sits outside both HUDs so switching theme never rebuilds the GL surface or session. */
@Composable
fun CameraScreen(viewModel: CameraViewModel, createView: (Context) -> GLSurfaceView) {
    val state by viewModel.state.collectAsState()
    val ios by viewModel.iosTheme.collectAsState(initial = false)
    val accent = if (ios) Palette.Yellow else Palette.Amber

    Box(Modifier.fillMaxSize().background(Palette.Black).safeDrawingPadding()) {
        Box(Modifier.padding(top = 56.dp).fillMaxWidth().aspectRatio(state.viewfinderAspect.portrait).clipToBounds()) {
            AndroidView(createView, Modifier.fillMaxSize())
            Grid(state.grid)
            LevelIndicator(viewModel.tilt, accent)
            FocusReticle(state.focusPoint, accent, state.manual.ev, viewModel::focusAt, viewModel::setEv.takeIf { ios })
            HistogramView(viewModel.renderer.histogram, Modifier.align(Alignment.TopEnd).padding(8.dp))
            Status(state, Modifier.align(Alignment.TopCenter).padding(top = 8.dp))
        }
        if (ios) IosCameraHud(state, viewModel) else ElegantProHud(state, viewModel)
    }
}

@Composable
private fun Status(state: UiState, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        state.recordingSeconds?.let { Label("REC %02d:%02d".format(it / 60, it % 60), Palette.Red, bold = true) }
        if (state.countdown > 0) Label("${state.countdown}", size = 56)
        if (state.busy) Label("Saving")
        state.message?.let { Label(it, modifier = Modifier.background(Palette.Black.copy(alpha = 0.7f)).padding(6.dp)) }
    }
}

@Composable
private fun Grid(mode: GridMode) {
    Canvas(Modifier.fillMaxSize()) {
        val color = Palette.Text.copy(alpha = 0.35f)
        fun vertical(f: Float) = drawLine(color, Offset(size.width * f, 0f), Offset(size.width * f, size.height), 1.dp.toPx())
        fun horizontal(f: Float) = drawLine(color, Offset(0f, size.height * f), Offset(size.width, size.height * f), 1.dp.toPx())
        val fractions = when (mode) {
            GridMode.THIRDS -> listOf(1f / 3f, 2f / 3f)
            GridMode.GOLDEN -> listOf(0.382f, 0.618f)
            GridMode.CROSS -> listOf(0.5f)
            GridMode.OFF -> emptyList()
        }
        fractions.forEach {
            vertical(it)
            horizontal(it)
        }
    }
}
