package com.musicparty.audio

import com.musicparty.sync.ClockEstimate
import com.musicparty.sync.MonotonicClock
import com.musicparty.sync.SharedClock
import com.musicparty.transport.AudioChunk
import com.musicparty.transport.AudioFormat
import com.musicparty.transport.Capabilities
import com.musicparty.transport.ClientId
import com.musicparty.transport.Hello
import com.musicparty.transport.PROTOCOL_VERSION
import com.musicparty.transport.PlaybackCommand
import com.musicparty.transport.Role
import com.musicparty.transport.SyncPong
import com.musicparty.transport.Transport
import com.musicparty.transport.TransportControl
import com.musicparty.transport.Welcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Client orchestration: discover/join the host, run clock sync, and render the
 * incoming stream on the shared schedule. A pure renderer — it never decides when
 * to play, only translates the host's play-at into its own clock (architecture: roles).
 */
class ClientPlaybackEngine(
    private val scope: CoroutineScope,
    private val transport: Transport,
    private val clientName: String,
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    private val rendererFactory: (AudioFormat, SharedClock, JitterBuffer, (RenderTiming) -> Unit) -> PlaybackRenderer =
        { format, sharedClock, jitter, onTiming -> ScheduledRenderer(format, sharedClock, jitter, onTiming) },
) {
    private val sharedClock = SharedClock(clock)
    private val jitter = JitterBuffer()
    private var renderer: PlaybackRenderer? = null
    private var syncClient: SyncClient? = null

    private val _connection = MutableStateFlow(ClientConnectionState.DISCONNECTED)
    val connection: StateFlow<ClientConnectionState> = _connection.asStateFlow()

    private val _format = MutableStateFlow<AudioFormat?>(null)
    val format: StateFlow<AudioFormat?> = _format.asStateFlow()

    private val _estimate = MutableStateFlow(ClockEstimate.UNSYNCED)
    val syncEstimate: StateFlow<ClockEstimate> = _estimate.asStateFlow()

    private val _timing = MutableStateFlow<RenderTiming?>(null)
    val lastTiming: StateFlow<RenderTiming?> = _timing.asStateFlow()

    private var collectJob: Job? = null
    private var discoverJob: Job? = null
    private var syncJob: Job? = null
    private var helloSent = false

    suspend fun start() {
        transport.start(Role.CLIENT)
        _connection.value = ClientConnectionState.DISCOVERING

        collectJob = scope.launch {
            transport.incoming.collect { inbound ->
                when (val m = inbound.message) {
                    is Welcome -> onWelcome(m)
                    is SyncPong -> syncClient?.onPong(m)
                    is AudioChunk -> jitter.offer(m)
                    is TransportControl -> onControl(m)
                    else -> Unit
                }
            }
        }

        // Once NSD resolves the host (published via connectedClients), send HELLO once.
        discoverJob = scope.launch {
            transport.connectedClients().collect { hosts ->
                if (hosts.isNotEmpty() && !helloSent) {
                    helloSent = true
                    _connection.value = ClientConnectionState.JOINING
                    transport.send(ClientId.HOST, Hello(PROTOCOL_VERSION, clientName, Capabilities.NONE))
                }
            }
        }
    }

    private fun onWelcome(welcome: Welcome) {
        if (!welcome.accepted) {
            _connection.value = ClientConnectionState.DISCONNECTED
            return
        }
        _connection.value = ClientConnectionState.CONNECTED

        // WELCOME also announces a fresh stream whose chunk sequence starts at zero.
        _format.value = welcome.format
        rebuildRenderer(welcome.format)

        if (syncJob == null) {
            val sc = SyncClient(transport, sharedClock, clock)
            syncClient = sc
            syncJob = scope.launch { sc.run() }
            scope.launch { sc.estimate.collect { _estimate.value = it } }
        }
    }

    private fun onControl(control: TransportControl) {
        when (control.command) {
            PlaybackCommand.PAUSE, PlaybackCommand.STOP, PlaybackCommand.SEEK -> {
                // MVP: host stops/restarts the stream, so we clear buffered audio and the
                // renderer immediately; it re-aligns on the next batch of chunks (which carry
                // fresh play-at anchors). control.atNanos is not yet honored for a scheduled
                // teardown — fine while seeks are infrequent; a future scheduled-pause would
                // park the renderer until toLocalNanos(atNanos) instead.
                renderer?.stop()
                renderer = null
                jitter.reset()
            }
            PlaybackCommand.PLAY -> _format.value?.let { if (renderer == null) rebuildRenderer(it) }
        }
    }

    private fun rebuildRenderer(format: AudioFormat) {
        renderer?.stop()
        jitter.reset()
        renderer = rendererFactory(format, sharedClock, jitter) { _timing.value = it }.also { it.start() }
    }

    suspend fun shutdown() {
        syncJob?.cancel()
        discoverJob?.cancel()
        collectJob?.cancel()
        renderer?.stop()
        renderer = null
        transport.stop()
        _connection.value = ClientConnectionState.DISCONNECTED
    }
}
