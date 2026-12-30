package com.fhhmicam.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.fhhmicam.app.camera.DngSaver
import com.fhhmicam.app.camera.captureName
import com.fhhmicam.app.camera.motionVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

private enum class LiveEffect(val label: String) { LIVE("LIVE"), LOOP("LOOP"), BOUNCE("BOUNCE"), EXPOSURE("LONG EXPOSURE") }

private const val FRAME_MS = 50L
private const val FRAME_EDGE = 540

/** Plays the clip of a motion photo from decoded frames, so every effect shares one player. */
@Composable
fun LiveViewer(photo: Uri, onClose: () -> Unit) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val frames = remember(photo) { mutableStateListOf<Bitmap>() }
    var still by remember(photo) { mutableStateOf<Bitmap?>(null) }
    var exposure by remember(photo) { mutableStateOf<Bitmap?>(null) }
    var sound by remember(photo) { mutableStateOf<MediaPlayer?>(null) }
    var effect by remember { mutableStateOf(LiveEffect.LIVE) }
    var holding by remember { mutableStateOf(false) }
    var frame by remember { mutableIntStateOf(0) }
    var status by remember(photo) { mutableStateOf("Memuat klip") }

    LaunchedEffect(photo) {
        val clip = File(context.cacheDir, "viewer.mp4")
        val failure = withContext(Dispatchers.IO) {
            runCatching {
                still = context.contentResolver.loadThumbnail(photo, Size(1440, 1440), null)
                val video = motionVideo(DngSaver(context).read(photo)) ?: error("Klip belum tersimpan")
                clip.writeBytes(video)
                decode(clip) { frames.add(it) }
            }.exceptionOrNull()
        }
        status = failure?.message ?: ""
        if (failure == null) {
            sound = runCatching { MediaPlayer().apply { setDataSource(clip.path); prepare() } }.getOrNull()
        }
    }
    DisposableEffect(sound) { onDispose { sound?.release() } }

    val playing = effect == LiveEffect.LOOP || effect == LiveEffect.BOUNCE || (effect == LiveEffect.LIVE && holding)
    LaunchedEffect(effect, holding) {
        frame = 0
        if (!playing) return@LaunchedEffect
        var tick = 0
        while (true) {
            delay(FRAME_MS)
            val count = frames.size
            if (count < 2) continue
            tick++
            frame = when (effect) {
                LiveEffect.BOUNCE -> (tick % (2 * count - 2)).let { if (it < count) it else 2 * count - 2 - it }
                LiveEffect.LOOP -> tick % count
                else -> minOf(tick, count - 1)
            }
        }
    }
    LaunchedEffect(effect, status) {
        if (effect == LiveEffect.EXPOSURE && exposure == null && status.isEmpty()) {
            exposure = withContext(Dispatchers.Default) { average(frames.toList()) }
        }
    }

    val shown = when {
        effect == LiveEffect.EXPOSURE -> exposure ?: still
        playing -> frames.getOrNull(frame) ?: still
        else -> still
    }
    Column(
        Modifier.fillMaxSize().background(Palette.Black).clickable(onClick = {}).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Chip("Selesai", true, onClose)
            Chip("Galeri", false) { openExternally(context, photo) }
        }
        Box(
            Modifier.weight(1f).fillMaxWidth().pointerInput(photo) {
                detectTapGestures(onPress = {
                    holding = true
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (effect == LiveEffect.LIVE) sound?.start()
                    tryAwaitRelease()
                    holding = false
                    sound?.run {
                        if (isPlaying) pause()
                        seekTo(0)
                    }
                })
            },
            contentAlignment = Alignment.Center,
        ) {
            shown?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        }
        Label(status.ifEmpty { if (effect == LiveEffect.LIVE) "Tekan dan tahan untuk memutar" else " " }, Palette.Faded)
        if (effect == LiveEffect.EXPOSURE) {
            exposure?.let { result ->
                Chip("Simpan", true) {
                    scope.launch {
                        status = withContext(Dispatchers.IO) { save(context, result) }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LiveEffect.entries.forEach { Chip(it.label, it == effect) { effect = it } }
        }
    }
}

private fun decode(clip: File, add: (Bitmap) -> Unit) {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(clip.path)
        val millis = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
        for (time in 0 until millis step FRAME_MS) {
            retriever.getScaledFrameAtTime(time * 1000, MediaMetadataRetriever.OPTION_CLOSEST, FRAME_EDGE, FRAME_EDGE)
                ?.let(add)
        }
    } finally {
        retriever.release()
    }
}

/** Temporal mean of every frame: still things stay sharp, moving water and lights smear. */
private fun average(frames: List<Bitmap>): Bitmap? {
    val first = frames.firstOrNull() ?: return null
    val pixels = IntArray(first.width * first.height)
    val sums = Array(3) { IntArray(pixels.size) }
    frames.forEach { bitmap ->
        bitmap.getPixels(pixels, 0, first.width, 0, 0, first.width, first.height)
        for (i in pixels.indices) {
            sums[0][i] += pixels[i] shr 16 and 0xFF
            sums[1][i] += pixels[i] shr 8 and 0xFF
            sums[2][i] += pixels[i] and 0xFF
        }
    }
    val count = frames.size
    for (i in pixels.indices) {
        pixels[i] = (0xFF shl 24) or (sums[0][i] / count shl 16) or (sums[1][i] / count shl 8) or (sums[2][i] / count)
    }
    return Bitmap.createBitmap(pixels, first.width, first.height, Bitmap.Config.ARGB_8888)
}

private fun save(context: Context, bitmap: Bitmap): String = runCatching {
    val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
    DngSaver(context).saveJpeg(captureName(), jpeg)
    "Tersimpan"
}.getOrElse { "Gagal menyimpan: ${it.message}" }
