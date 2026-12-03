package com.glassrec.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun HomeScreen(
    prefs: Prefs,
    rec: RecState,
    recordings: List<Recording>,
    onStart: () -> Unit,
    onPauseResume: () -> Unit,
    onToggleMic: () -> Unit,
    onStop: () -> Unit,
    /** Mengembalikan true bila overlay boleh dinyalakan (izin tampil di atas aplikasi lain sudah ada). */
    onOverlayToggle: (Boolean) -> Boolean,
    onPlay: (Recording) -> Unit,
    onShare: (Recording) -> Unit,
    onDelete: (Recording) -> Unit
) {
    var audio by remember { mutableStateOf(prefs.audioMode) }
    var scale by remember { mutableStateOf(prefs.scale) }
    var fps by remember { mutableStateOf(prefs.fps) }
    var bitrate by remember { mutableStateOf(prefs.bitrateMbps) }
    var overlay by remember { mutableStateOf(prefs.overlay) }
    var facecam by remember { mutableStateOf(prefs.facecam) }
    val idle = rec.status == RecStatus.IDLE

    Box(Modifier.fillMaxSize()) {
        GlassBackdrop()
        LazyColumn(
            modifier = Modifier.fillMaxSize().systemBarsPadding(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_record), null, tint = Ink, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.size(10.dp))
                    Text("GlassRec", color = Ink, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                }
            }

            // ---- Kartu utama
            item {
                Column(
                    Modifier.fillMaxWidth().glass().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        formatTime(rec.elapsedMs),
                        color = Ink, fontSize = 48.sp, fontWeight = FontWeight.Light
                    )
                    Text(
                        when (rec.status) {
                            RecStatus.IDLE -> "Siap merekam"
                            RecStatus.RECORDING -> "Sedang merekam"
                            RecStatus.PAUSED -> "Dijeda"
                        },
                        color = Ink.copy(alpha = 0.6f), fontSize = 14.sp
                    )
                    Spacer(Modifier.height(20.dp))
                    if (idle) {
                        GlassIconButton(R.drawable.ic_record, size = 88.dp, iconSize = 44.dp, description = "Mulai rekam", onClick = onStart)
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (rec.hasMic) {
                                GlassIconButton(
                                    R.drawable.ic_mic, description = "Bisukan mikrofon",
                                    onClick = onToggleMic
                                )
                            }
                            GlassIconButton(
                                if (rec.status == RecStatus.PAUSED) R.drawable.ic_play else R.drawable.ic_pause,
                                size = 72.dp, iconSize = 32.dp, description = "Jeda atau lanjut", onClick = onPauseResume
                            )
                            GlassIconButton(R.drawable.ic_stop, size = 72.dp, iconSize = 32.dp, description = "Berhenti", onClick = onStop)
                        }
                        if (rec.hasMic && rec.micMuted) {
                            Spacer(Modifier.height(10.dp))
                            Text("Mikrofon dibisukan", color = Ink.copy(alpha = 0.6f), fontSize = 12.sp)
                        }
                    }
                }
            }

            // ---- Audio
            item {
                SettingsCard("Sumber suara") {
                    Text(
                        "“Suara aplikasi” merekam audio yang diputar HP (game, video, musik), bukan suara Anda.",
                        color = Ink.copy(alpha = 0.6f), fontSize = 12.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    val modes = AudioMode.values().toList()
                    modes.chunked(2).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { m ->
                                GlassChip(m.label, audio == m, Modifier.weight(1f)) {
                                    if (idle) { audio = m; prefs.audioMode = m }
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }

            // ---- Kualitas
            item {
                SettingsCard("Kualitas") {
                    Label("Resolusi")
                    ChipRow(listOf(100, 75, 50), scale, { "$it%" }) { if (idle) { scale = it; prefs.scale = it } }
                    Label("Frame rate")
                    ChipRow(listOf(24, 30, 60), fps, { "$it fps" }) { if (idle) { fps = it; prefs.fps = it } }
                    Label("Bitrate")
                    ChipRow(listOf(4, 8, 16), bitrate, { "$it Mbps" }) { if (idle) { bitrate = it; prefs.bitrateMbps = it } }
                }
            }

            // ---- Tambahan
            item {
                SettingsCard("Tambahan") {
                    ToggleRow("Tombol kontrol melayang", overlay) { on ->
                        if (!on || onOverlayToggle(true)) { overlay = on; prefs.overlay = on }
                    }
                    Spacer(Modifier.height(6.dp))
                    ToggleRow("Kamera depan (facecam)", facecam) { on ->
                        if (!on || onOverlayToggle(true)) { facecam = on; prefs.facecam = on }
                    }
                }
            }

            // ---- Rekaman
            item {
                Text("Rekaman", color = Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 4.dp, top = 6.dp))
            }
            if (recordings.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().glass(strength = 0.8f).padding(24.dp), contentAlignment = Alignment.Center) {
                        Text("Belum ada rekaman", color = Ink.copy(alpha = 0.6f), fontSize = 14.sp)
                    }
                }
            } else {
                items(recordings, key = { it.uri.toString() }) { r ->
                    RecordingRow(r, onPlay, onShare, onDelete)
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().glass().padding(18.dp)) {
        Text(title, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun Label(text: String) {
    Text(text, color = Ink.copy(alpha = 0.6f), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp, bottom = 6.dp))
}

@Composable
private fun <T> ChipRow(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o ->
            GlassChip(label(o), o == selected, Modifier.weight(1f)) { onSelect(o) }
        }
    }
}

@Composable
private fun ToggleRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = Ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Ink,
                uncheckedThumbColor = Ink,
                uncheckedTrackColor = Color.White.copy(alpha = 0.5f),
                uncheckedBorderColor = Ink.copy(alpha = 0.4f)
            )
        )
    }
}

@Composable
private fun RecordingRow(
    r: Recording,
    onPlay: (Recording) -> Unit,
    onShare: (Recording) -> Unit,
    onDelete: (Recording) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(22.dp), strength = 0.9f)
            .clickable { onPlay(r) }.padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(r.name, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            Text("${formatTime(r.durationMs)} · ${formatSize(r.sizeBytes)}", color = Ink.copy(alpha = 0.6f), fontSize = 12.sp)
        }
        GlassIconButton(R.drawable.ic_share, size = 40.dp, iconSize = 20.dp, description = "Bagikan") { onShare(r) }
        Spacer(Modifier.size(8.dp))
        GlassIconButton(R.drawable.ic_trash, size = 40.dp, iconSize = 20.dp, description = "Hapus") { onDelete(r) }
    }
}
