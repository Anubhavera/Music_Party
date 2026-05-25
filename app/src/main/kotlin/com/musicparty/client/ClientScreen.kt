package com.musicparty.client

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.musicparty.audio.ClientConnectionState
import com.musicparty.ui.PermissionsGate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClientScreen(onLeave: () -> Unit, vm: ClientViewModel = viewModel()) {
    PermissionsGate(permissions = clientPermissions(), rationale = CLIENT_RATIONALE) {
        val connection by vm.connection.collectAsState()
        val format by vm.format.collectAsState()
        val estimate by vm.syncEstimate.collectAsState()
        val timing by vm.lastTiming.collectAsState()

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Joined") },
                    actions = { OutlinedButton(onClick = onLeave) { Text("Leave") } },
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                StatusCard(connection)

                Card {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Sync", style = MaterialTheme.typography.titleMedium)
                        Text("Clock offset: ${estimate.offsetNanos / 1_000_000}ms")
                        val confidence = if (estimate.confidenceNanos == Long.MAX_VALUE) {
                            "—"
                        } else {
                            "±${estimate.confidenceNanos / 1000}µs"
                        }
                        Text("Sync confidence: $confidence")
                        timing?.let { Text("Last render error: ${it.errorNanos / 1000}µs") }
                        format?.let { Text("Format: ${it.sampleRate}Hz ${it.channelCount}ch") }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusCard(state: ClientConnectionState) {
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val label = when (state) {
                ClientConnectionState.DISCOVERING -> "Looking for a host…"
                ClientConnectionState.JOINING -> "Joining…"
                ClientConnectionState.CONNECTED -> "Connected — playing in sync"
                ClientConnectionState.DISCONNECTED -> "Disconnected"
            }
            Text(label, style = MaterialTheme.typography.titleLarge)
            if (state == ClientConnectionState.DISCOVERING || state == ClientConnectionState.JOINING) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

private fun clientPermissions(): List<String> = buildList {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(android.Manifest.permission.NEARBY_WIFI_DEVICES)
    }
    add(android.Manifest.permission.ACCESS_FINE_LOCATION)
}

private const val CLIENT_RATIONALE =
    "Music Party needs nearby-WiFi/location access to discover the host phone on the local network."
