package com.fhhmicam.app.ui

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.Size
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private class Shot(val uri: Uri, val name: String, val millis: Long, val video: Boolean, val bytes: Long) {
    val live get() = name.endsWith("MP.jpg")
}

private enum class Filter(val label: String) { ALL("Semua"), PHOTO("Foto"), VIDEO("Video"), LIVE("Live"), FAVORITE("Favorit") }

/** The app's own captures, laid out like the iPhone's Photos. [start] opens straight into one of them. */
@Composable
fun Gallery(
    start: Uri?,
    favorites: Set<String>,
    onFavorites: (Set<String>) -> Unit,
    onLive: (Uri) -> Unit,
    onChanged: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var open by rememberSaveable { mutableStateOf(start) }
    val all by produceState<List<Shot>?>(null, version) { value = withContext(Dispatchers.IO) { query(context) } }
    val shots = all.orEmpty().filter {
        when (filter) {
            Filter.ALL -> true
            Filter.PHOTO -> !it.video
            Filter.VIDEO -> it.video
            Filter.LIVE -> it.live
            Filter.FAVORITE -> it.uri.toString() in favorites
        }
    }
    BackHandler { if (open != null) open = null else onClose() }
    Column(Modifier.fillMaxSize().background(LocalTone.current.background).clickable(onClick = {})) {
        val index = shots.indexOfFirst { it.uri == open }
        if (index >= 0) {
            Viewer(
                shots, index, favorites, onFavorites, onLive,
                onShow = { open = it },
                onDelete = { shot ->
                    val next = shots.getOrNull(shots.indexOf(shot) + 1) ?: shots.getOrNull(shots.indexOf(shot) - 1)
                    if (runCatching { context.contentResolver.delete(shot.uri, null, null) }.getOrDefault(0) > 0) {
                        open = next?.uri
                        onFavorites(favorites - shot.uri.toString())
                        version++
                        onChanged()
                    }
                },
                onBack = { open = null },
            )
        } else {
            Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Label("Album", bold = true, size = 28)
                Chip("Kamera", true, onClose)
            }
            ChipRow { Filter.entries.forEach { Chip(it.label, it == filter) { filter = it } } }
            if (all != null && shots.isEmpty()) Label("Belum ada apa-apa di sini", Palette.Dim, Modifier.padding(24.dp))
            LazyVerticalGrid(
                GridCells.Fixed(3), Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                shots.groupBy { day(it.millis) }.forEach { (date, group) ->
                    item(span = { GridItemSpan(maxLineSpan) }) { Label(date, modifier = Modifier.padding(12.dp), bold = true, size = 17) }
                    items(group, key = { it.uri.toString() }) { shot -> Tile(shot, shot.uri.toString() in favorites) { open = shot.uri } }
                }
            }
        }
    }
}

@Composable
private fun Tile(shot: Shot, favorite: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, shot.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(shot.uri, Size(384, 384), null) }.getOrNull()
        }
    }
    Box(Modifier.aspectRatio(1f).background(Palette.Surface).clickable(onClick = onClick)) {
        bitmap?.let { Image(it.asImageBitmap(), shot.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        val badge = listOfNotNull("▶".takeIf { shot.video }, "LIVE".takeIf { shot.live }, "♥".takeIf { favorite })
        if (badge.isNotEmpty()) {
            Label(badge.joinToString(" "), Palette.Text, Modifier.align(Alignment.BottomStart).padding(6.dp), bold = true, size = 11)
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.Viewer(
    shots: List<Shot>,
    index: Int,
    favorites: Set<String>,
    onFavorites: (Set<String>) -> Unit,
    onLive: (Uri) -> Unit,
    onShow: (Uri) -> Unit,
    onDelete: (Shot) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val pager = rememberPagerState(index) { shots.size }
    var zoomed by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val shot = shots[pager.currentPage.coerceAtMost(shots.lastIndex)]
    LaunchedEffect(pager.settledPage, shots.size) {
        shots.getOrNull(pager.settledPage)?.let { onShow(it.uri) }
        confirm = false
    }

    Row(Modifier.fillMaxWidth().padding(12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Chip("Album", true, onBack)
        Label(SimpleDateFormat("d MMM yyyy · HH.mm", Locale("id")).format(Date(shot.millis)), size = 12)
        if (shot.live) Chip("Putar Live", true) { onLive(shot.uri) } else Box(Modifier)
    }
    HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), userScrollEnabled = !zoomed, key = { shots[it].uri.toString() }) {
        val page = shots[it]
        if (page.video) Video(page.uri, playing = pager.settledPage == it) else Photo(page.uri) { large -> zoomed = large }
    }
    if (info) Details(shot)
    ChipRow {
        val favorite = shot.uri.toString() in favorites
        val type = if (shot.video) "video/mp4" else context.contentResolver.getType(shot.uri) ?: "image/jpeg"
        Chip("Bagikan", false) {
            val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, shot.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(send, "Bagikan"))
        }
        Chip(if (favorite) "♥ Favorit" else "♡ Favorit", favorite) {
            onFavorites(if (favorite) favorites - shot.uri.toString() else favorites + shot.uri.toString())
        }
        Chip("Edit", false) {
            val edit = Intent(Intent.ACTION_EDIT).setDataAndType(shot.uri, type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            runCatching { context.startActivity(Intent.createChooser(edit, "Edit")) }
        }
        Chip("Info", info) { info = !info }
        Chip(if (confirm) "Yakin hapus?" else "Hapus", confirm) {
            if (confirm) onDelete(shot)
            confirm = !confirm
        }
    }
}

@Composable
private fun Photo(uri: Uri, onZoom: (Boolean) -> Unit) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    val largest = maxOf(info.size.width, info.size.height)
                    decoder.setTargetSampleSize(maxOf(1, largest / 2048))
                }
            }.getOrNull()
        }
    }
    var scale by remember(uri) { mutableFloatStateOf(1f) }
    var offset by remember(uri) { mutableStateOf(Offset.Zero) }
    Box(
        Modifier.fillMaxSize().pointerInput(uri) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                do {
                    val event = awaitPointerEvent()
                    // One finger on an unzoomed photo belongs to the pager.
                    if (event.changes.count { it.pressed } > 1 || scale > 1f) {
                        scale = (scale * event.calculateZoom()).coerceIn(1f, 6f)
                        offset = if (scale == 1f) Offset.Zero else offset + event.calculatePan()
                        onZoom(scale > 1f)
                        event.changes.forEach { it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        },
    ) {
        bitmap?.let {
            Image(
                it.asImageBitmap(), null,
                Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
                contentScale = ContentScale.Fit,
            )
        }
    }
}

@Composable
private fun Video(uri: Uri, playing: Boolean) {
    Box(Modifier.fillMaxSize(), Alignment.Center) {
        if (!playing) return@Box
        AndroidView({ context ->
            VideoView(context).apply {
                setMediaController(MediaController(context).also { it.setAnchorView(this) })
                setVideoURI(uri)
                setOnPreparedListener { start() }
            }
        })
    }
}

@Composable
private fun Details(shot: Shot) {
    val context = LocalContext.current
    val text by produceState("", shot.uri) {
        value = withContext(Dispatchers.IO) {
            val file = "${shot.name}\n${Formatter.formatFileSize(context, shot.bytes)}"
            if (shot.video) return@withContext file
            val exif = runCatching { context.contentResolver.openInputStream(shot.uri)?.use(::ExifInterface) }.getOrNull()
                ?: return@withContext file
            val width = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
            val height = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
            val camera = listOfNotNull(
                exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { "ISO $it" },
                exif.getAttribute(ExifInterface.TAG_F_NUMBER)?.let { "f/$it" },
                exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 }
                    ?.let { if (it < 1) "1/${Math.round(1 / it)} dtk" else "$it dtk" },
            ).joinToString("  ")
            listOf(file, "$width × $height".takeIf { width > 0 }, camera).filterNot { it.isNullOrEmpty() }.joinToString("\n")
        }
    }
    Label(text, modifier = Modifier.padding(16.dp).glass(RoundedCornerShape(14.dp)).padding(12.dp), size = 12)
}

private fun day(millis: Long): String = when {
    DateUtils.isToday(millis) -> "Hari Ini"
    DateUtils.isToday(millis + DateUtils.DAY_IN_MILLIS) -> "Kemarin"
    else -> SimpleDateFormat("d MMMM yyyy", Locale("id")).format(Date(millis))
}

private fun query(context: Context): List<Shot> {
    val columns = arrayOf(
        MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME,
        MediaStore.Files.FileColumns.DATE_ADDED, MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.Files.FileColumns.SIZE,
    )
    return context.contentResolver.query(
        MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), columns,
        "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf("DCIM/FhhmiCam/"),
        "${MediaStore.MediaColumns.DATE_ADDED} DESC",
    )?.use {
        buildList {
            while (it.moveToNext()) {
                val video = it.getInt(3) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                add(Shot(ContentUris.withAppendedId(base, it.getLong(0)), it.getString(1), it.getLong(2) * 1000, video, it.getLong(4)))
            }
        }
    }.orEmpty()
}
