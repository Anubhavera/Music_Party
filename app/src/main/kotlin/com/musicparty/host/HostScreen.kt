package com.musicparty.host

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.musicparty.audio.PlaybackState
import com.musicparty.transport.ClientInfo
import com.musicparty.transport.HotspotState
import com.musicparty.ui.PermissionsGate
import com.musicparty.ui.QrCode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostScreen(onLeave: () -> Unit, vm: HostViewModel = viewModel()) {
    PermissionsGate(permissions = hostPermissions(), rationale = HOST_RATIONALE) {
        val track by vm.track.collectAsState()
        val playback by vm.playback.collectAsState()
        val positionMs by vm.positionMs.collectAsState()
        val clients by vm.clients.collectAsState()
        val hotspot by vm.hotspotState.collectAsState()

        val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            uri?.let(vm::pickTrack)
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Hosting") },
                    actions = { OutlinedButton(onClick = onLeave) { Text("Leave") } },
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                NowPlaying(
                    title = track?.title ?: "No track selected",
                    artist = track?.artist,
                    state = playback,
                    positionMs = positionMs,
                    durationMs = track?.durationMs ?: 0L,
                    onPick = { picker.launch("audio/*") },
                    onPlay = vm::play,
                    onPause = vm::pause,
                    onStop = vm::stop,
                    onSeek = vm::seekTo,
                )

                HotspotCard(hotspot = hotspot, onStart = vm::startHotspot)

                Text("Connected devices (${clients.size})", style = MaterialTheme.typography.titleMedium)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(clients) { ClientRow(it) }
                }
            }
        }
    }
}

@Composable
private fun NowPlaying(
    title: String,
    artist: String?,
    state: PlaybackState,
    positionMs: Long,
    durationMs: Long,
    onPick: () -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
    onSeek: (Long) -> Unit,
) {
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            artist?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Text("State: $state", style = MaterialTheme.typography.labelMedium)

            if (durationMs > 0) {
                Slider(
                    value = positionMs.coerceIn(0, durationMs).toFloat(),
                    onValueChange = { onSeek(it.toLong()) },
                    valueRange = 0f..durationMs.toFloat(),
                )
                Text("${positionMs / 1000}s / ${durationMs / 1000}s", style = MaterialTheme.typography.labelSmall)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onPick) { Text("Pick track") }
                FilledIconButton(onClick = if (state == PlaybackState.PLAYING) onPause else onPlay) {
                    Icon(
                        if (state == PlaybackState.PLAYING) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = "Play/Pause",
                    )
                }
                FilledIconButton(onClick = onStop) { Icon(Icons.Filled.Stop, contentDescription = "Stop") }
            }
        }
    }
}

@Composable
private fun HotspotCard(hotspot: HotspotState?, onStart: () -> Unit) {
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Offline join", style = MaterialTheme.typography.titleMedium)
            when (hotspot) {
                is HotspotState.Active -> {
                    Text("SSID: ${hotspot.ssid ?: "?"}")
                    Text("Password: ${hotspot.passphrase ?: "?"}")
                    val payload = com.musicparty.ui.JoinPayload(hotspot.ssid, hotspot.passphrase).encode()
                    androidx.compose.foundation.Image(
                        bitmap = QrCode.encode(payload),
                        contentDescription = "Join QR",
                        modifier = Modifier.height(220.dp),
                    )
                }
                is HotspotState.Failed -> Text("Hotspot failed (${hotspot.reason})")
                HotspotState.Starting -> Text("Starting hotspot…")
                HotspotState.Stopped, null -> Button(onClick = onStart) { Text("Start offline hotspot") }
            }
        }
    }
}

@Composable
private fun ClientRow(client: ClientInfo) {
    Card {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(client.name, style = MaterialTheme.typography.bodyLarge)
            Text("offset ${client.offsetNanos / 1_000_000}ms", style = MaterialTheme.typography.labelMedium)
        }
    }
}

private fun hostPermissions(): List<String> = buildList {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(android.Manifest.permission.READ_MEDIA_AUDIO)
        add(android.Manifest.permission.NEARBY_WIFI_DEVICES)
    } else {
        add(android.Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    add(android.Manifest.permission.ACCESS_FINE_LOCATION)
}

private const val HOST_RATIONALE =
    "Music Party needs access to your audio files and nearby-WiFi/location so it can " +
        "share the host network and discover client phones on it."
