package com.fhhmicam.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/** Tap to focus. With [onEv] set, a sun slider beside the square adjusts exposure by dragging. */
@Composable
fun FocusReticle(
    point: Pair<Float, Float>?,
    color: Color,
    ev: Float,
    onFocus: (Float, Float) -> Unit,
    onLock: (Float, Float) -> Unit,
    onEv: ((Float) -> Unit)?,
    onPinch: (Float) -> Unit,
) {
    val pinch by rememberUpdatedState(onPinch)
    val focus by rememberUpdatedState(onFocus)
    val lock by rememberUpdatedState(onLock)
    val currentEv by rememberUpdatedState(ev)
    BoxWithConstraints(
        Modifier.fillMaxSize().pointerInput(Unit) {
            detectTapGestures(
                onLongPress = { lock(it.x / size.width, it.y / size.height) },
                onTap = { focus(it.x / size.width, it.y / size.height) },
            )
        }.pointerInput(Unit) {
            detectTransformGestures { _, _, zoom, _ -> if (zoom != 1f) pinch(zoom) }
        },
    ) {
        val (x, y) = point ?: return@BoxWithConstraints
        val left = maxWidth * x - 36.dp
        val top = maxHeight * y - 36.dp
        Canvas(Modifier.offset(left, top).size(72.dp)) {
            val width = 1.dp.toPx()
            val tick = 6.dp.toPx()
            drawRect(color, style = Stroke(width))
            drawLine(color, Offset(center.x, 0f), Offset(center.x, tick), width)
            drawLine(color, Offset(center.x, size.height), Offset(center.x, size.height - tick), width)
            drawLine(color, Offset(0f, center.y), Offset(tick, center.y), width)
            drawLine(color, Offset(size.width, center.y), Offset(size.width - tick, center.y), width)
        }
        if (onEv == null) return@BoxWithConstraints
        Canvas(
            Modifier.offset(left + 76.dp, top - 24.dp).size(32.dp, 120.dp).pointerInput(Unit) {
                var value = 0f
                detectVerticalDragGestures(onDragStart = { value = currentEv }) { _, delta ->
                    value = (value - delta / size.height * 6f).coerceIn(-3f, 3f)
                    onEv(value)
                }
            },
        ) {
            val cx = size.width / 2
            val cy = size.height * (0.5f - ev / 6f).coerceIn(0.08f, 0.92f)
            drawLine(color.copy(alpha = 0.5f), Offset(cx, 0f), Offset(cx, size.height), 1.dp.toPx())
            drawCircle(color, 5.dp.toPx(), Offset(cx, cy))
            repeat(8) {
                val angle = it * Math.PI / 4
                val direction = Offset(kotlin.math.cos(angle).toFloat(), kotlin.math.sin(angle).toFloat())
                val origin = Offset(cx, cy)
                drawLine(color, origin + direction * 7.dp.toPx(), origin + direction * 10.dp.toPx(), 1.5.dp.toPx())
            }
        }
    }
}
