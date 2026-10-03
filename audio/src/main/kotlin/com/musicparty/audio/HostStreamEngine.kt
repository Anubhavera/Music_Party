package com.musicparty.audio

import android.content.Context
import android.net.Uri
import com.musicparty.sync.LATENCY_BUDGET_NANOS
import com.musicparty.sync.MonotonicClock
import com.musicparty.sync.SharedClock
import com.musicparty.transport.AudioChunk
import com.musicparty.transport.AudioFormat
import com.musicparty.transport.ClientInfo
import com.musicparty.transport.Hello
import com.musicparty.transport.PlaybackCommand
import com.musicparty.transport.RejectReason
import com.musicparty.transport.Role
import com.musicparty.transport.SyncPing
import com.musicparty.transport.Transport
import com.musicparty.transport.TransportControl
import com.musicparty.transport.Welcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Host orchestration: owns the master clock and the music source. Answers join +
 * clock-sync requests, decodes the chosen track to PCM, chunks it onto the shared
 * play-at timeline, and streams each chunk by unicast to every client while
 * rendering it locally through the same scheduled path (so the host obeys the same
 * latency budget). The host's SharedClock is identity — hostNow == its own clock.
 */
class HostStreamEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val transport: Transport,
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    private val latencyBudgetNanos: Long = LATENCY_BUDGET_NANOS,
) {
    private val sharedClock = SharedClock(clock)
    private val syncServer = SyncServer(transport, clock)
    // sessionId is a u32 on the wire (api-contracts.md); keep it in range so it isn't truncated on encode.
    private val sessionId = Random.nextInt().toLong() and 0xFFFF_FFFFL
    private val decoder = PcmDecoder(context)

    private val _format = MutableStateFlow(AudioFormat())
    val format: StateFlow<AudioFormat> = _format.asStateFlow()

    private val _playback = MutableStateFlow(PlaybackState.IDLE)
    val playback: StateFlow<PlaybackState> = _playback.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    val clients: StateFlow<List<ClientInfo>> get() = transport.connectedClients()

    private val localJitter = JitterBuffer()
    private var renderer: ScheduledRenderer? = null

    private var collectJob: Job? = null
    private var decodeJob: Job? = null
    private var controlJob: Job? = null

    private var currentUri: Uri? = null
    private var resumeFromMs: Long = 0L

    suspend fun start() {
        transport.start(Role.HOST)
        collectJob = scope.launch {
            transport.incoming.collect { inbound ->
                when (val m = inbound.message) {
                    is SyncPing -> syncServer.handle(inbound.from, m)
                    is Hello -> welcome(inbound.from, m)
                    else -> Unit // ACK handling for reliable control would live here
                }
            }
        }
    }

    private suspend fun welcome(to: com.musicparty.transport.ClientId, hello: Hello) {
        val accepted = hello.protocolVersion == com.musicparty.transport.PROTOCOL_VERSION
        transport.send(
            to,
            Welcome(
                accepted = accepted,
                rejectReason = if (accepted) RejectReason.NONE else RejectReason.PROTOCOL_MISMATCH,
                sessionId = sessionId,
                format = _format.value,
                latencyBudgetNanos = latencyBudgetNanos,
                clientId = to,
            ),
        )
        if (accepted && _playback.value == PlaybackState.PLAYING) {
            transport.send(to, TransportControl(PlaybackCommand.PLAY, clock.nowNanos() + latencyBudgetNanos, 0L))
        }
    }

    /** Load and start streaming a track from the beginning. */
    fun play(track: TrackRef) {
        currentUri = Uri.parse(track.uri)
        resumeFromMs = 0L
        startDecode(resumeFromMs)
    }

    fun pause() {
        resumeFromMs = _positionMs.value
        decodeJob?.cancel()
        decodeJob = null
        renderer?.stop()
        renderer = null
        _playback.value = PlaybackState.PAUSED
        broadcastControl(PlaybackCommand.PAUSE)
    }

    fun resume() {
        if (currentUri == null) return
        startDecode(resumeFromMs)
    }

    fun seekTo(positionMs: Long) {
        resumeFromMs = positionMs
        broadcastControl(PlaybackCommand.SEEK, arg = positionMs)
        if (decodeJob != null || _playback.value == PlaybackState.PLAYING) startDecode(positionMs)
    }

    fun stop() {
        decodeJob?.cancel()
        decodeJob = null
        renderer?.stop()
        renderer = null
        localJitter.reset()
        resumeFromMs = 0L
        _playback.value = PlaybackState.STOPPED
        broadcastControl(PlaybackCommand.STOP)
    }

    private fun startDecode(fromMs: Long) {
        val uri = currentUri ?: return
        val previousDecode = decodeJob
        val previousControl = controlJob
        previousDecode?.cancel()
        _playback.value = PlaybackState.BUFFERING
        decodeJob = scope.launch(Dispatchers.Default) {
            previousDecode?.join()
            previousControl?.join()
            var chunker: PcmChunker? = null
            var framesBase = fromMs * _format.value.sampleRate / 1000

            decoder.decodeFrom(
                uri = uri,
                startMs = fromMs,
                onFormat = { fmt ->
                    _format.value = fmt
                    announceFormatToClients(fmt)
                    transport.broadcastUnicast(
                        TransportControl(PlaybackCommand.PLAY, clock.nowNanos() + latencyBudgetNanos, 0L),
                    )
                    framesBase = fromMs * fmt.sampleRate / 1000
                    chunker = PcmChunker(fmt, latencyBudgetNanos = latencyBudgetNanos).also { it.start(clock.nowNanos()) }
                    restartLocalRenderer(fmt)
                    _playback.value = PlaybackState.PLAYING
                },
                onPcm = { bytes, len ->
                    val c = chunker
                    if (c != null) {
                        for (chunk in c.offer(bytes, len)) emit(chunk)
                        _positionMs.value = (framesBase + c.framesEmitted) * 1000 / _format.value.sampleRate
                    }
                },
            )
            chunker?.flush()?.let { emit(it) }
            if (_playback.value == PlaybackState.PLAYING) _playback.value = PlaybackState.IDLE
        }
    }

    // Emit one chunk: pace to realtime (stay ~budget ahead), then unicast + render locally.
    private suspend fun emit(chunk: AudioChunk) {
        val emitAtLocal = chunk.playAtNanos - latencyBudgetNanos - EMIT_LEAD_NANOS
        val waitNanos = emitAtLocal - clock.nowNanos()
        if (waitNanos > 0) delay(waitNanos / 1_000_000)
        transport.broadcastUnicast(chunk)
        localJitter.offer(chunk)
    }

    private fun restartLocalRenderer(fmt: AudioFormat) {
        renderer?.stop()
        localJitter.reset()
        renderer = ScheduledRenderer(fmt, sharedClock, localJitter).also { it.start() }
    }

    private suspend fun announceFormatToClients(fmt: AudioFormat) {
        for (client in transport.connectedClients().value) {
            transport.send(
                client.clientId,
                Welcome(true, RejectReason.NONE, sessionId, fmt, latencyBudgetNanos, client.clientId),
            )
        }
    }

    private fun broadcastControl(command: PlaybackCommand, arg: Long = 0L) {
        val atNanos = clock.nowNanos() + latencyBudgetNanos
        val previousControl = controlJob
        controlJob = scope.launch {
            previousControl?.join()
            transport.broadcastUnicast(TransportControl(command, atNanos, arg))
        }
    }

    suspend fun shutdown() {
        stop()
        collectJob?.cancel()
        transport.stop()
    }

    private companion object {
        const val EMIT_LEAD_NANOS = 10_000_000L // emit ~10 ms before realtime cadence
    }
}
