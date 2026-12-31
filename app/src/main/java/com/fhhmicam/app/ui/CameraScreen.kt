package com.fhhmicam.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import android.content.Context
import android.net.Uri
import android.opengl.GLSurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.fhhmicam.app.CameraViewModel
import com.fhhmicam.app.UiState
import com.fhhmicam.app.camera.Aspect
import com.fhhmicam.app.camera.CaptureMode
import com.fhhmicam.app.camera.GridMode
import kotlinx.coroutines.flow.StateFlow

/** The viewfinder sits outside the HUD so switching theme never rebuilds the GL surface or session. */
@Composable
fun CameraScreen(viewModel: CameraViewModel, createView: (Context) -> GLSurfaceView) {
    val state by viewModel.state.collectAsState()
    val prefs = state.prefs
    var settings by rememberSaveable { mutableStateOf(false) }
    var viewing by rememberSaveable { mutableStateOf<Uri?>(null) }
    var album by rememberSaveable { mutableStateOf(false) }
    val dark = when (prefs.appearance) {
        Appearance.AUTO -> isSystemInDarkTheme()
        Appearance.DARK -> true
        Appearance.LIGHT -> false
    }
    val tone = if (dark) DarkTone else LightTone
    LaunchedEffect(album, settings) { viewModel.covered = album || settings }
    val style = if (prefs.ios) {
        Style(Color(prefs.accent.argb), IosStyle.font, IosStyle.shape, prefs.glass.tint)
    } else {
        ProStyle
    }
    val blink = remember { Animatable(0f) }
    LaunchedEffect(state.shots) {
        if (state.shots == 0) return@LaunchedEffect
        blink.snapTo(1f)
        blink.animateTo(0f, tween(220))
    }

    Box(Modifier.fillMaxSize().background(Palette.Black).safeDrawingPadding()) {
        CompositionLocalProvider(LocalStyle provides style) {
            // A square frame stays centred in the 4:3 slot, so the controls never jump between modes.
            val top = if (state.viewfinderAspect == Aspect.R1_1) 52.dp + LocalConfiguration.current.screenWidthDp.dp / 6 else 52.dp
            Box(Modifier.padding(top = top).fillMaxWidth().aspectRatio(state.viewfinderAspect.portrait).clipToBounds()) {
                AndroidView(createView, Modifier.fillMaxSize())
                if (prefs.cinemaFrame) CinemaFrame()
                Grid(prefs.grid)
                if (state.mode == CaptureMode.DOCUMENT) DocumentOutline(viewModel.renderer.document, style.accent)
                if (prefs.level) LevelIndicator(viewModel.tilt, style.accent)
                FocusReticle(
                    state.focusPoint, style.accent, state.manual.ev,
                    onFocus = { x, y ->
                        viewModel.focusAt(x, y)
                        if (prefs.tapToCapture && !state.mode.video) viewModel.shutter()
                    },
                    onLock = viewModel::lockFocus,
                    onEv = viewModel::setEv,
                    onPinch = viewModel::pinch,
                )
                if (prefs.histogram || state.mode == CaptureMode.PRO) {
                    HistogramView(viewModel.renderer.histogram, Modifier.align(Alignment.TopEnd).padding(8.dp))
                }
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = blink.value }.background(Palette.Black))
                Status(state, Modifier.align(Alignment.TopCenter).padding(top = 8.dp))
            }
            CameraHud(state, viewModel, onSettings = { settings = true }, onAlbum = { album = true })
            if (album) {
                CompositionLocalProvider(LocalTone provides tone) {
                    Gallery(
                        state.lastMedia, prefs.favorites, { viewModel.setPrefs(prefs.copy(favorites = it)) },
                        onLive = { viewing = it }, onChanged = viewModel::refreshLatest, onClose = { album = false },
                    )
                }
            }
            viewing?.let {
                BackHandler { viewing = null }
                LiveViewer(it) { viewing = null }
            }
            if (settings) {
                BackHandler { settings = false }
                CompositionLocalProvider(LocalTone provides tone) {
                    SettingsScreen(state, viewModel::setPrefs) { settings = false }
                }
            }
        }
    }
}

@Composable
private fun Status(state: UiState, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        state.recordingSeconds?.let {
            Label(
                "%02d:%02d".format(it / 60, it % 60),
                modifier = Modifier.background(Palette.Red, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
                bold = true,
            )
        }
        if (state.prefs.live && state.mode == CaptureMode.PHOTO) {
            Label(
                "LIVE", Palette.Black,
                Modifier.background(LocalStyle.current.accent, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                size = 11,
            )
        }
        if (state.exposureLocked) {
            Label(
                "AE/AF TERKUNCI", Palette.Black,
                Modifier.background(LocalStyle.current.accent, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                size = 11,
            )
        }
        if (state.countdown > 0) Label("${state.countdown}", size = 56)
        if (state.busy) Label("Menyimpan")
        state.message?.let { Label(it, modifier = Modifier.glass(RoundedCornerShape(10.dp)).padding(8.dp)) }
    }
}

@Composable
private fun DocumentOutline(corners: StateFlow<FloatArray?>, color: Color) {
    val found by corners.collectAsState()
    Canvas(Modifier.fillMaxSize()) {
        val c = found ?: return@Canvas
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            drawLine(
                color, Offset(c[2 * i] * size.width, c[2 * i + 1] * size.height),
                Offset(c[2 * j] * size.width, c[2 * j + 1] * size.height), 2.dp.toPx(),
            )
        }
    }
}

@Composable
private fun CinemaFrame() {
    Canvas(Modifier.fillMaxSize()) {
        val bar = (size.height - size.width / 2.39f) / 2
        if (bar <= 0f) return@Canvas
        val color = Palette.Black.copy(alpha = 0.7f)
        drawRect(color, size = Size(size.width, bar))
        drawRect(color, Offset(0f, size.height - bar), Size(size.width, bar))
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
