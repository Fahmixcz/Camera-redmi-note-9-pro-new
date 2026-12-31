package com.fhhmicam.app.ui

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

object Palette {
    val Black = Color(0xFF000000)
    val Surface = Color(0xFF121212)
    val Border = Color(0xFF262626)
    val Text = Color(0xFFF5F5F4)
    val Dim = Color(0xFFA3A3A3)
    val Faded = Color(0xCCF5F5F4)
    val Amber = Color(0xFFD97706)
    val Yellow = Color(0xFFFFD60A)
    val Red = Color(0xFFFF3B30)
    val Glass = Color(0xFF1C1C1E)
}

/** [tint] is the glass opacity; null draws flat panels. */
class Style(val accent: Color, val font: FontFamily, val shape: Shape, val tint: Float?)

val ProStyle = Style(Palette.Amber, FontFamily.Monospace, RoundedCornerShape(6.dp), tint = null)
val IosStyle = Style(Palette.Yellow, FontFamily.Default, CircleShape, tint = 0.62f)

val LocalStyle = staticCompositionLocalOf { IosStyle }

/** Colours that follow light and dark mode. The viewfinder stays dark in both, as on the iPhone. */
class Tone(val background: Color, val glass: Color, val text: Color)

val DarkTone = Tone(Palette.Black, Palette.Glass, Palette.Text)
val LightTone = Tone(Color(0xFFF2F2F7), Color.White, Color(0xFF111111))

val LocalTone = staticCompositionLocalOf { DarkTone }

@Composable
fun Label(text: String, color: Color = LocalTone.current.text, modifier: Modifier = Modifier, bold: Boolean = false, size: Int = 13) {
    // Tabular figures keep live readouts from jittering.
    val style = TextStyle(
        color = color,
        fontSize = size.sp,
        fontFamily = LocalStyle.current.font,
        fontFeatureSettings = "tnum",
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
    )
    BasicText(text, modifier, style)
}

fun <T> List<T>.next(current: T) = this[(indexOf(current) + 1) % size]

/** Frosted surface with a top-lit rim in the glass theme, a flat bordered panel in the pro theme. */
@Composable
fun Modifier.glass(shape: Shape): Modifier {
    val style = LocalStyle.current
    val tone = LocalTone.current
    if (style.tint == null) {
        return clip(shape).background(tone.glass.copy(alpha = 0.88f)).border(0.75.dp, Palette.Border, shape)
    }
    // Light catches the upper left edge and leaves again at the lower right, as on a curved pane.
    val rim = Brush.linearGradient(
        0f to Color.White.copy(alpha = 0.55f), 0.45f to Color.White.copy(alpha = 0.07f), 1f to Color.White.copy(alpha = 0.32f),
    )
    val sheen = Brush.verticalGradient(0f to Color.White.copy(alpha = 0.13f), 0.5f to Color.Transparent)
    // No backdrop blur behind the GL surface, so the tint is denser than true glass to stay legible.
    return clip(shape).background(tone.glass.copy(alpha = style.tint)).background(sheen).border(0.8.dp, rim, shape)
}

/** Glass controls give a little under the finger and spring back. */
@Composable
fun Modifier.pressable(onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, spring(0.5f, 600f), label = "press")
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }.clickable(source, indication = null, onClick = onClick)
}

@Composable
fun Chip(text: String, active: Boolean, onClick: () -> Unit) {
    val style = LocalStyle.current
    val haptics = LocalHapticFeedback.current
    Box(
        Modifier
            .heightIn(min = 34.dp)
            .widthIn(min = 40.dp)
            .pressable {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .glass(style.shape)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Label(text, if (active) style.accent else LocalTone.current.text, size = 12) }
}

@Composable
fun IconChip(icon: Int, description: String, active: Boolean, onClick: () -> Unit, size: Dp = 40.dp) {
    Box(
        Modifier.size(size).pressable(onClick).glass(CircleShape)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painterResource(icon), null, Modifier.size(size / 2),
            colorFilter = ColorFilter.tint(if (active) LocalStyle.current.accent else Palette.Text),
        )
    }
}

/** A mechanical ruler over discrete stops; one haptic tick per stop. */
@Composable
fun Dial(name: String, labels: List<String>, index: Int, onIndex: (Int) -> Unit) {
    val accent = LocalStyle.current.accent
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
            Modifier.fillMaxWidth().height(40.dp).clipToBounds().pointerInput(labels.size) {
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
            // Stops ride an arc wider than the screen, like a lens barrel seen head on.
            val radius = size.width * 0.9f
            labels.indices.forEach {
                val angle = (it - index) * 14.dp.toPx() / radius
                if (abs(angle) > 0.62f) return@forEach
                val x = size.width / 2 + radius * sin(angle)
                val y = 2.dp.toPx() + radius * (1 - cos(angle)) * 0.25f
                val length = if (it % 5 == 0) 18.dp.toPx() else 10.dp.toPx()
                val fade = 1f - abs(angle) / 0.7f
                drawLine(Palette.Text.copy(alpha = fade), Offset(x, y), Offset(x, y + length), 1.dp.toPx())
            }
            drawLine(accent, Offset(size.width / 2, 0f), Offset(size.width / 2, 26.dp.toPx()), 2.dp.toPx())
        }
    }
}

@Composable
fun GalleryThumbnail(media: Uri?, onOpen: () -> Unit) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, media) {
        value = withContext(Dispatchers.IO) {
            media?.let { runCatching { context.contentResolver.loadThumbnail(it, Size(192, 192), null) }.getOrNull() }
        }
    }
    Box(
        Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Palette.Surface)
            .border(1.dp, Palette.Border, RoundedCornerShape(12.dp))
            .clickable(onClick = onOpen)
            .semantics { contentDescription = "Open last capture" },
        contentAlignment = Alignment.Center,
    ) {
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.size(48.dp), contentScale = ContentScale.Crop) }
    }
}

fun openExternally(context: Context, media: Uri): Boolean {
    val view = Intent(Intent.ACTION_VIEW, media).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return runCatching { context.startActivity(view) }.isSuccess
}

@Composable
fun ChipRow(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) { content() }
}
