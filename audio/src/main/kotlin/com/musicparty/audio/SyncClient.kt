package com.musicparty.audio

import com.musicparty.sync.ClockEstimate
import com.musicparty.sync.ClockOffsetEstimator
import com.musicparty.sync.ClockSample
import com.musicparty.sync.MonotonicClock
import com.musicparty.sync.SharedClock
import com.musicparty.sync.SyncConfig
import com.musicparty.transport.ClientId
import com.musicparty.transport.SyncPing
import com.musicparty.transport.SyncPong
import com.musicparty.transport.Transport
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

/**
 * Client side of clock sync. Periodically fires a burst of SYNC_PINGs, pairs each
 * SYNC_PONG with the local receive time into a [ClockSample], folds the burst into
 * the [ClockOffsetEstimator], and publishes the new estimate to the [SharedClock]
 * read by the render thread. Backs off once stable; re-syncs sooner if jitter rises.
 */
class SyncClient(
    private val transport: Transport,
    private val sharedClock: SharedClock,
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    private val config: SyncConfig = SyncConfig(),
    private val pingSpacingMs: Long = 25L,
) {
    private val estimator = ClockOffsetEstimator(config, clock)
    private val pongs = Channel<SyncPong>(capacity = Channel.UNLIMITED)

    private val _estimate = MutableStateFlow(ClockEstimate.UNSYNCED)
    val estimate: StateFlow<ClockEstimate> = _estimate.asStateFlow()

    /** Feed a received pong (called from the client engine's inbound collector). */
    fun onPong(pong: SyncPong) {
        pongs.trySend(pong)
    }

    /** Runs until the surrounding coroutine is cancelled. */
    suspend fun run() {
        while (coroutineContext.isActive) {
            drainStale()
            val burst = runBurst()
            if (burst.isNotEmpty()) {
                val est = estimator.acceptBurst(burst)
                sharedClock.update(est)
                _estimate.value = est
            }
            waitForNextResync()
        }
    }

    private suspend fun runBurst(): List<ClockSample> {
        val samples = ArrayList<ClockSample>(config.pingsPerBurst)
        repeat(config.pingsPerBurst) { index ->
            if (index > 0) delay(pingSpacingMs) // space pings, but not after the last one
            val t0 = clock.nowNanos()
            transport.send(ClientId.HOST, SyncPing(t0))
            // Collect this ping's reply (or skip it on timeout) before firing the next.
            val pong = withTimeoutOrNull(PONG_TIMEOUT_MS) { pongs.receive() }
            if (pong != null && pong.t0 == t0) {
                // Use the LOCALLY recorded t0, never the host-echoed value (untrusted wire);
                // a mismatched echo means a stale/spurious reply — skip it.
                val t3 = clock.nowNanos()
                samples += ClockSample(t0, pong.t1, pong.t2, t3)
            }
        }
        return samples
    }

    private suspend fun waitForNextResync() {
        do {
            delay(RESYNC_POLL_MS)
        } while (coroutineContext.isActive && !estimator.shouldResync(clock.nowNanos()))
    }

    private fun drainStale() {
        while (pongs.tryReceive().isSuccess) { /* discard replies left over from a prior burst */ }
    }

    private companion object {
        const val PONG_TIMEOUT_MS = 200L
        const val RESYNC_POLL_MS = 250L
    }
}
