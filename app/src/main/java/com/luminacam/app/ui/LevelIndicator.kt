package com.luminacam.app.ui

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
        rotate(-angle) {
            drawLine(
                if (level) accent else Palette.Text.copy(alpha = 0.6f),
                Offset(center.x - 56.dp.toPx(), center.y),
                Offset(center.x + 56.dp.toPx(), center.y),
                if (level) 2.dp.toPx() else 1.dp.toPx(),
            )
        }
    }
}
