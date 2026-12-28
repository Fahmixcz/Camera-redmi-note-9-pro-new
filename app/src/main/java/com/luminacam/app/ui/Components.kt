package com.luminacam.app.ui

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Size
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

object Palette {
    val Black = Color(0xFF000000)
    val Surface = Color(0xFF121212)
    val Border = Color(0xFF262626)
    val Text = Color(0xFFF5F5F4)
    val Dim = Color(0xFFA3A3A3)
    val Amber = Color(0xFFD97706)
    val Yellow = Color(0xFFFFD60A)
    val Red = Color(0xFFFF3B30)
}

/** Tabular figures keep live readouts from jittering. */
fun telemetry(color: Color = Palette.Text, size: Int = 13) =
    TextStyle(color = color, fontSize = size.sp, fontFamily = FontFamily.Monospace, fontFeatureSettings = "tnum")

@Composable
fun Label(text: String, color: Color = Palette.Text, modifier: Modifier = Modifier, bold: Boolean = false, size: Int = 13) {
    BasicText(text, modifier, telemetry(color, size).copy(fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal))
}

@Composable
fun Chip(text: String, active: Boolean, accent: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = 40.dp)
            .widthIn(min = 44.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Palette.Surface)
            .border(1.dp, if (active) accent else Palette.Border, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Label(text, if (active) accent else Palette.Text) }
}

/** A mechanical ruler over discrete stops; one haptic tick per stop. */
@Composable
fun Dial(name: String, labels: List<String>, index: Int, accent: Color, onIndex: (Int) -> Unit) {
    val haptics = LocalHapticFeedback.current
    val current by rememberUpdatedState(index)
    val change by rememberUpdatedState(onIndex)
    fun select(target: Int) {
        val next = target.coerceIn(0, labels.lastIndex)
        if (next == current) return
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        change(next)
    }
    Column(
        Modifier.fillMaxWidth().semantics {
            contentDescription = "$name ${labels[index]}"
            progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..labels.lastIndex.toFloat())
            setProgress {
                select(it.roundToInt())
                true
            }
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Label("$name ${labels[index]}", accent)
        Canvas(
            Modifier.fillMaxWidth().height(34.dp).pointerInput(labels.size) {
                var travel = 0f
                detectHorizontalDragGestures(onDragStart = { travel = 0f }) { _, delta ->
                    travel -= delta
                    val steps = (travel / 14.dp.toPx()).toInt()
                    if (steps != 0) {
                        travel -= steps * 14.dp.toPx()
                        select(current + steps)
                    }
                }
            },
        ) {
            val step = 14.dp.toPx()
            labels.indices.forEach {
                val x = size.width / 2 + (it - index) * step
                if (x in 0f..size.width) {
                    val length = size.height * if (it % 5 == 0) 0.7f else 0.4f
                    drawLine(Palette.Dim, Offset(x, size.height - length), Offset(x, size.height), 1.dp.toPx())
                }
            }
            drawLine(accent, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), 2.dp.toPx())
        }
    }
}

@Composable
fun GalleryThumbnail(media: Uri?) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, media) {
        value = withContext(Dispatchers.IO) {
            media?.let { runCatching { context.contentResolver.loadThumbnail(it, Size(192, 192), null) }.getOrNull() }
        }
    }
    var failed by remember(media) { mutableStateOf(false) }
    Box(
        Modifier
            .size(52.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Palette.Surface)
            .border(1.dp, Palette.Border, RoundedCornerShape(8.dp))
            .clickable(enabled = media != null) {
                val view = Intent(Intent.ACTION_VIEW, media).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                failed = runCatching { context.startActivity(view) }.isFailure
            }
            .semantics { contentDescription = "Open last capture" },
        contentAlignment = Alignment.Center,
    ) {
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.size(52.dp), contentScale = ContentScale.Crop) }
        if (failed) Label("No app", Palette.Red, size = 10)
    }
}

@Composable
fun ChipRow(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) { content() }
}
