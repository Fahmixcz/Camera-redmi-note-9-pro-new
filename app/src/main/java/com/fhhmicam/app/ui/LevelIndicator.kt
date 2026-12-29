package com.fhhmicam.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow

@Composable
fun LevelIndicator(tilt: StateFlow<Float?>, accent: Color) {
    val degrees by tilt.collectAsState()
    Canvas(Modifier.fillMaxSize()) {
        val angle = degrees ?: return@Canvas
        val level = angle == 0f
        val color = if (level) accent else Palette.Text.copy(alpha = 0.8f)
        val width = if (level) 2.dp.toPx() else 1.dp.toPx()
        fun line(from: Float, to: Float) =
            drawLine(color, Offset(center.x + from.dp.toPx(), center.y), Offset(center.x + to.dp.toPx(), center.y), width)
        line(-92f, -68f)
        line(68f, 92f)
        rotate(-angle) { line(-62f, 62f) }
    }
}
