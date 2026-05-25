package com.musicparty.client

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import com.musicparty.audio.ClientConnectionState
import com.musicparty.audio.ClientPlaybackEngine
import com.musicparty.sync.ClockEstimate
import com.musicparty.transport.TransportFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ClientViewModel(app: Application) : AndroidViewModel(app) {

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val transport = TransportFactory.createWifiUnicast(app, engineScope)
    private val engine = ClientPlaybackEngine(engineScope, transport, clientName = deviceName())

    val connection: StateFlow<ClientConnectionState> = engine.connection
    val format = engine.format
    val syncEstimate: StateFlow<ClockEstimate> = engine.syncEstimate
    val lastTiming = engine.lastTiming

    init {
        engineScope.launch { engine.start() }
    }

    private fun deviceName(): String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

    override fun onCleared() {
        engineScope.launch {
            withContext(NonCancellable) { engine.shutdown() }
            engineScope.coroutineContext[Job]?.cancel()
        }
    }
}
