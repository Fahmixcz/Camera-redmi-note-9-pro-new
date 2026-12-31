package com.fhhmicam.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fhhmicam.app.UiState
import com.fhhmicam.app.camera.Antibanding
import com.fhhmicam.app.camera.Lens

private val QUALITIES = listOf(98 to "Tinggi", 90 to "Standar", 80 to "Rendah")
private val BITRATES = listOf(30, 60, 100)

@Composable
fun SettingsScreen(state: UiState, onPrefs: (Prefs) -> Unit, onClose: () -> Unit) {
    val prefs = state.prefs
    Column(
        // The empty click keeps taps from reaching the camera controls underneath.
        Modifier.fillMaxSize().background(Palette.Black).clickable(onClick = {})
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Label("Setelan", bold = true, size = 24)
            Chip("Selesai", true, onClose)
        }
        Section("Foto") {
            Choice("Kualitas gambar", QUALITIES.first { it.first == prefs.jpegQuality }.second) {
                onPrefs(prefs.copy(jpegQuality = QUALITIES.map { it.first }.next(prefs.jpegQuality)))
            }
            Toggle("Ketuk untuk mengambil foto", prefs.tapToCapture) { onPrefs(prefs.copy(tapToCapture = it)) }
            Toggle("Cerminkan kamera depan", prefs.mirrorFront) { onPrefs(prefs.copy(mirrorFront = it)) }
            Toggle("Bunyi rana", prefs.shutterSound) { onPrefs(prefs.copy(shutterSound = it)) }
        }
        Section("Watermark") {
            Toggle("Tambah info waktu di foto", prefs.watermarkTime) { onPrefs(prefs.copy(watermarkTime = it)) }
            Toggle("Watermark perangkat", prefs.watermarkDevice) { onPrefs(prefs.copy(watermarkDevice = it)) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                Label("Teks  ", Palette.Dim)
                BasicTextField(
                    prefs.watermarkText,
                    { onPrefs(prefs.copy(watermarkText = it.take(40))) },
                    Modifier.fillMaxWidth().semantics { contentDescription = "Teks watermark" },
                    textStyle = TextStyle(color = Palette.Text, fontSize = 14.sp),
                    cursorBrush = SolidColor(LocalStyle.current.accent),
                    singleLine = true,
                )
            }
        }
        Section("Video") {
            Choice("Bitrate", "${prefs.bitrateMbps} Mbps") {
                onPrefs(prefs.copy(bitrateMbps = BITRATES.next(prefs.bitrateMbps)))
            }
            Toggle("Codec H.265 (HEVC)", prefs.hevc) { onPrefs(prefs.copy(hevc = it)) }
            Toggle("Stabilisasi video & Live", prefs.stabilize) { onPrefs(prefs.copy(stabilize = it)) }
        }
        Section("Kontrol") {
            Choice("Fungsi tombol Volume", prefs.volumeKey.label) {
                onPrefs(prefs.copy(volumeKey = VolumeKey.entries.next(prefs.volumeKey)))
            }
            Choice("Anti banding", prefs.antibanding.label) {
                onPrefs(prefs.copy(antibanding = Antibanding.entries.next(prefs.antibanding)))
            }
            Toggle("Garis level", prefs.level) { onPrefs(prefs.copy(level = it)) }
            Toggle("Histogram", prefs.histogram) { onPrefs(prefs.copy(histogram = it)) }
        }
        Section("Tampilan") {
            Choice("Tema", if (prefs.ios) "Liquid Glass" else "Elegant Pro") { onPrefs(prefs.copy(ios = !prefs.ios)) }
            Choice("Kepadatan kaca", prefs.glass.label) { onPrefs(prefs.copy(glass = GlassDensity.entries.next(prefs.glass))) }
            Choice("Warna", prefs.accent.label) { onPrefs(prefs.copy(accent = Accent.entries.next(prefs.accent))) }
        }
        Section("Diagnostik lensa") {
            state.lenses.forEach { LensRow(it) }
        }
        Section("Lainnya") {
            Choice("Pulihkan setelan bawaan", "") { onPrefs(Prefs()) }
        }
    }
}

@Composable
private fun Section(title: String, rows: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(title, Palette.Dim, Modifier.padding(start = 16.dp), size = 12)
        Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(16.dp))) { rows() }
    }
}

@Composable
private fun Choice(name: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Label(name, size = 14)
        Label(value, LocalStyle.current.accent)
    }
}

@Composable
private fun Toggle(name: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Choice(name, if (on) "Aktif" else "Mati") { onChange(!on) }
}

@Composable
private fun LensRow(lens: Lens) {
    val jpeg = lens.jpegSizes.maxByOrNull { it.width.toLong() * it.height }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Label("${lens.kind.label} · ID ${lens.id} · JPEG ${jpeg?.width}×${jpeg?.height}", size = 13)
        Label(
            "RAW ${yesNo(lens.raw)} · manual ${yesNo(lens.manualSensor)} · flash ${yesNo(lens.hasFlash)} · " +
                "maks ${lens.fpsRanges.maxOfOrNull { it.upper }}fps",
            Palette.Dim, size = 11,
        )
    }
}

private fun yesNo(value: Boolean) = if (value) "ya" else "tidak"
