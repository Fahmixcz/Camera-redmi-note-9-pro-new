package com.luminacam.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow

@Composable
fun HistogramView(histogram: StateFlow<FloatArray>, modifier: Modifier = Modifier) {
    val bins by histogram.collectAsState()
    Canvas(
        modifier
            .size(96.dp, 48.dp)
            .background(Palette.Black.copy(alpha = 0.45f))
            .border(1.dp, Palette.Border)
            .semantics { contentDescription = "Luma histogram" },
    ) {
        val width = size.width / bins.size
        bins.forEachIndexed { i, value ->
            val height = value * size.height
            drawRect(Palette.Text, Offset(i * width, size.height - height), Size(width, height))
        }
    }
}
