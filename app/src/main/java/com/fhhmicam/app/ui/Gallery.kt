package com.fhhmicam.app.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import kotlinx.coroutines.launch
import com.fhhmicam.app.R
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.layout.size
import android.os.Bundle
import android.os.Build
import android.content.ContentValues
import android.content.ContentResolver
import android.content.ClipData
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

private class Shot(val uri: Uri, val name: String, val millis: Long, val video: Boolean, val bytes: Long, val trashed: Boolean) {
    val live get() = name.endsWith("MP.jpg")
}

private enum class Filter(val label: String) {
    ALL("Perpustakaan"), FAVORITE("Favorit"), PHOTO("Foto"), VIDEO("Video"), LIVE("Live Photo"), TRASH("Baru Dihapus")
}

/** Android 11 keeps deleted files for a while; older versions only know how to remove them. */
private val HAS_TRASH = Build.VERSION.SDK_INT >= 30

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
    var collections by rememberSaveable { mutableStateOf(false) }
    var columns by rememberSaveable { mutableIntStateOf(3) }
    var open by rememberSaveable { mutableStateOf(start) }
    var selected by remember { mutableStateOf<Set<Uri>?>(null) }
    var confirm by remember { mutableStateOf(false) }
    val all by produceState<List<Shot>?>(null, version) { value = withContext(Dispatchers.IO) { query(context) } }
    fun matching(kind: Filter) = all.orEmpty().filter {
        if (kind == Filter.TRASH) return@filter it.trashed
        !it.trashed && when (kind) {
            Filter.PHOTO -> !it.video
            Filter.VIDEO -> it.video
            Filter.LIVE -> it.live
            Filter.FAVORITE -> it.uri.toString() in favorites
            else -> true
        }
    }
    // Oldest first with the view parked at the bottom, so the newest shot is nearest the thumb.
    val shots = matching(filter).asReversed()
    val grid = rememberLazyGridState()
    LaunchedEffect(filter, collections, shots.isEmpty()) {
        if (shots.isNotEmpty()) grid.scrollToItem(shots.lastIndex)
    }

    fun changed(uris: Collection<Uri>, block: (Uri) -> Int) {
        uris.forEach { runCatching { block(it) } }
        selected = null
        confirm = false
        version++
        onChanged()
    }
    fun trash(uris: Collection<Uri>, trashed: Boolean) = changed(uris) {
        context.contentResolver.update(it, ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, if (trashed) 1 else 0) }, null, null)
    }
    fun remove(uris: Collection<Uri>) {
        if (HAS_TRASH && filter != Filter.TRASH) return trash(uris, true)
        onFavorites(favorites - uris.map(Uri::toString).toSet())
        changed(uris) { context.contentResolver.delete(it, null, null) }
    }

    BackHandler {
        when {
            open != null -> open = null
            selected != null -> selected = null
            filter != Filter.ALL -> filter = Filter.ALL
            else -> onClose()
        }
    }
    Column(Modifier.fillMaxSize().background(LocalTone.current.background).clickable(onClick = {})) {
        val index = shots.indexOfFirst { it.uri == open }
        if (index >= 0) {
            Viewer(
                shots, index, favorites, onFavorites, onLive,
                onShow = { open = it },
                onDelete = { shot ->
                    open = (shots.getOrNull(shots.indexOf(shot) + 1) ?: shots.getOrNull(shots.indexOf(shot) - 1))?.uri
                    remove(listOf(shot.uri))
                },
                onRestore = { shot ->
                    open = null
                    trash(listOf(shot.uri), false)
                },
                onBack = { open = null },
            )
            return@Column
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (collections && filter == Filter.ALL) {
                Box(Modifier.padding(top = 76.dp)) {
                    Collections(Filter.entries.filter { it != Filter.ALL && (it != Filter.TRASH || HAS_TRASH) }, ::matching) {
                        filter = it
                    }
                }
            } else {
                if (all != null && shots.isEmpty()) Label("Belum ada apa-apa di sini", Palette.Dim, Modifier.padding(24.dp, 96.dp))
                LazyVerticalGrid(
                    GridCells.Fixed(columns),
                    // Spreading or pinching two fingers changes how many tiles fit a row.
                    Modifier.fillMaxSize().pointerInput(Unit) {
                        awaitEachGesture {
                            var zoom = 1f
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.changes.count { it.pressed } > 1) {
                                    zoom *= event.calculateZoom()
                                    if (zoom > 1.25f && columns > 1) columns -= 2.coerceAtMost(columns - 1)
                                    if (zoom < 0.8f && columns < 7) columns += 2
                                    if (zoom > 1.25f || zoom < 0.8f) zoom = 1f
                                    event.changes.forEach { it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    },
                    state = grid,
                    contentPadding = PaddingValues(top = 76.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(shots, key = { it.uri.toString() }) { shot ->
                        val picked = selected
                        Tile(shot, shot.uri.toString() in favorites, picked?.contains(shot.uri)) {
                            if (picked == null) open = shot.uri
                            else selected = if (shot.uri in picked) picked - shot.uri else picked + shot.uri
                        }
                    }
                }
            }
            // The title floats over the pictures and follows the date at the top of the screen.
            Row(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(LocalTone.current.background, Color.Transparent)))
                    .padding(16.dp),
                Arrangement.SpaceBetween, Alignment.Top,
            ) {
                Column {
                    Label(if (collections && filter == Filter.ALL) "Koleksi" else filter.label, bold = true, size = 30)
                    val first by remember { derivedStateOf { grid.firstVisibleItemIndex } }
                    if (!collections || filter != Filter.ALL) {
                        shots.getOrNull(first)?.let { Label(day(it.millis), bold = true, size = 13) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!collections || filter != Filter.ALL) {
                        Chip(if (selected == null) "Pilih" else "Batal", selected != null) {
                            selected = if (selected == null) emptySet() else null
                            confirm = false
                        }
                    }
                    Chip("Kamera", true, onClose)
                }
            }
        }
        val picked = selected
        if (picked != null) {
            Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                if (filter == Filter.TRASH) Chip("Pulihkan", false) { trash(picked, false) }
                else IconChip(R.drawable.ic_share, "Bagikan", false, { if (picked.isNotEmpty()) share(context, picked.toList(), "*/*") })
                Label("${picked.size} dipilih", bold = true)
                if (confirm) Chip("Yakin hapus?", true) { remove(picked) }
                else IconChip(R.drawable.ic_trash, "Hapus", false, { confirm = picked.isNotEmpty() })
            }
        } else {
            Row(
                Modifier.align(Alignment.CenterHorizontally).padding(10.dp).glass(CircleShape).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Chip("Perpustakaan", !collections) {
                    collections = false
                    filter = Filter.ALL
                }
                Chip("Koleksi", collections) {
                    collections = true
                    filter = Filter.ALL
                }
            }
        }
    }
}

@Composable
private fun Collections(kinds: List<Filter>, matching: (Filter) -> List<Shot>, onOpen: (Filter) -> Unit) {
    LazyVerticalGrid(
        GridCells.Fixed(2), Modifier.fillMaxSize().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(kinds) { kind ->
            val found = matching(kind)
            Column(Modifier.clickable { onOpen(kind) }) {
                Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(18.dp)).background(Palette.Surface)) {
                    found.firstOrNull()?.let { Thumbnail(it) }
                }
                Label(kind.label, modifier = Modifier.padding(top = 6.dp), bold = true)
                Label("${found.size}", Palette.Dim, size = 12)
            }
        }
    }
}

@Composable
private fun Thumbnail(shot: Shot) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, shot.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(shot.uri, Size(384, 384), null) }.getOrNull()
        }
    }
    bitmap?.let { Image(it.asImageBitmap(), shot.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
}

@Composable
private fun Tile(shot: Shot, favorite: Boolean, picked: Boolean?, onClick: () -> Unit) {
    Box(Modifier.aspectRatio(1f).background(Palette.Surface).clickable(onClick = onClick)) {
        Thumbnail(shot)
        val badge = listOfNotNull("▶".takeIf { shot.video }, "LIVE".takeIf { shot.live }, "♥".takeIf { favorite })
        if (badge.isNotEmpty()) {
            Label(badge.joinToString(" "), Palette.Text, Modifier.align(Alignment.BottomStart).padding(6.dp), bold = true, size = 11)
        }
        if (picked == true) {
            Box(Modifier.fillMaxSize().background(Palette.Black.copy(alpha = 0.35f)))
            Label("✓", Palette.Yellow, Modifier.align(Alignment.BottomEnd).padding(8.dp), bold = true, size = 20)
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
    onRestore: (Shot) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val pager = rememberPagerState(index) { shots.size }
    var zoomed by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // A tap on the photo hides every bar, like the iPhone.
    var bare by remember { mutableStateOf(false) }
    val shot = shots[pager.currentPage.coerceAtMost(shots.lastIndex)]
    LaunchedEffect(pager.settledPage, shots.size) {
        shots.getOrNull(pager.settledPage)?.let { onShow(it.uri) }
        confirm = false
    }

    // The player has its own controls, so a video never hides the bars that lead back.
    val hidden = bare && !shot.video
    if (!hidden) Row(Modifier.fillMaxWidth().padding(12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        IconChip(R.drawable.ic_back, "Album", false, onBack)
        Column(
            Modifier.glass(CircleShape).padding(horizontal = 20.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Label(day(shot.millis), bold = true, size = 13)
            Label(SimpleDateFormat("HH.mm", Locale.US).format(Date(shot.millis)), size = 11)
        }
        if (shot.live) Chip("LIVE ▶", true) { onLive(shot.uri) } else Box(Modifier.size(40.dp))
    }
    HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), userScrollEnabled = !zoomed, key = { shots[it].uri.toString() }) {
        val page = shots[it]
        if (page.video) Video(page.uri, playing = pager.settledPage == it) else Photo(page.uri, onTap = { bare = !bare }) { large -> zoomed = large }
    }
    if (hidden) return
    if (info) Details(shot)
    // The filmstrip under the picture, for jumping further than one swipe.
    val strip = rememberLazyListState()
    LaunchedEffect(pager.currentPage) { strip.animateScrollToItem((pager.currentPage - 3).coerceAtLeast(0)) }
    LazyRow(state = strip, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        itemsIndexed(shots, key = { _, it -> it.uri.toString() }) { i, it ->
            val current = i == pager.currentPage
            Box(
                Modifier.size(if (current) 48.dp else 36.dp, 48.dp).clip(RoundedCornerShape(4.dp))
                    .clickable { scope.launch { pager.scrollToPage(i) } },
            ) { Thumbnail(it) }
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        val favorite = shot.uri.toString() in favorites
        val type = if (shot.video) "video/mp4" else context.contentResolver.getType(shot.uri) ?: "image/jpeg"
        if (shot.trashed) Chip("Pulihkan", true) { onRestore(shot) }
        else IconChip(R.drawable.ic_share, "Bagikan", false, { share(context, listOf(shot.uri), type) }, size = 48.dp)
        Row(Modifier.glass(CircleShape).padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BarIcon(if (favorite) R.drawable.ic_heart_fill else R.drawable.ic_heart, "Favorit", favorite) {
                onFavorites(if (favorite) favorites - shot.uri.toString() else favorites + shot.uri.toString())
            }
            BarIcon(R.drawable.ic_info, "Info", info) { info = !info }
            BarIcon(R.drawable.ic_edit, "Edit", false) {
                val edit = Intent(Intent.ACTION_EDIT).setDataAndType(shot.uri, type)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                runCatching { context.startActivity(Intent.createChooser(edit, "Edit")) }
            }
        }
        if (confirm) Chip("Yakin?", true) { onDelete(shot) }
        else IconChip(R.drawable.ic_trash, "Hapus", false, { confirm = true }, size = 48.dp)
    }
}

@Composable
private fun BarIcon(icon: Int, description: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painterResource(icon), null, Modifier.size(22.dp),
            colorFilter = ColorFilter.tint(if (active) LocalStyle.current.accent else LocalTone.current.text),
        )
    }
}

private fun share(context: Context, uris: List<Uri>, type: String) {
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }
    send.setType(type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri("", uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
    context.startActivity(Intent.createChooser(send, "Bagikan"))
}

@Composable
private fun Photo(uri: Uri, onTap: () -> Unit, onZoom: (Boolean) -> Unit) {
    val tap by rememberUpdatedState(onTap)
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
            detectTapGestures(
                onTap = { tap() },
                onDoubleTap = {
                    scale = if (scale > 1f) 1f else 2.5f
                    offset = Offset.Zero
                    onZoom(scale > 1f)
                },
            )
        }.pointerInput(uri) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var travel = Offset.Zero
                do {
                    val event = awaitPointerEvent()
                    travel += event.calculatePan()
                    // One finger belongs to the pager until zoomed, and a still one is left for the tap detector.
                    val dragging = scale > 1f && travel.getDistance() > viewConfiguration.touchSlop
                    if (event.changes.count { it.pressed } > 1 || dragging) {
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
    ) + if (HAS_TRASH) arrayOf(MediaStore.MediaColumns.IS_TRASHED) else emptyArray()
    val arguments = Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} = ?")
        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("DCIM/FhhmiCam/"))
        putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.MediaColumns.DATE_ADDED} DESC")
        if (HAS_TRASH) putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
    }
    return context.contentResolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), columns, arguments, null)?.use {
        buildList {
            while (it.moveToNext()) {
                val video = it.getInt(3) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val uri = ContentUris.withAppendedId(base, it.getLong(0))
                add(Shot(uri, it.getString(1), it.getLong(2) * 1000, video, it.getLong(4), HAS_TRASH && it.getInt(5) == 1))
            }
        }
    }.orEmpty()
}
