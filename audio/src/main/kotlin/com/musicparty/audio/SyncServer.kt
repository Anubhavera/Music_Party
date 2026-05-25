package com.musicparty.audio

import com.musicparty.sync.MonotonicClock
import com.musicparty.transport.ClientId
import com.musicparty.transport.SyncPing
import com.musicparty.transport.SyncPong
import com.musicparty.transport.Transport

/**
 * Host side of clock sync: answers each SYNC_PING with a SYNC_PONG carrying the
 * host receive (t1) and reply-send (t2) timestamps. Stateless; the host engine
 * routes pings here from its single inbound collector.
 *
 * t1/t2 are stamped here rather than in the socket layer; the small, roughly
 * constant handling delay is subtracted out by the client's delay computation and
 * filtered away by lowest-delay sample selection.
 */
class SyncServer(
    private val transport: Transport,
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
) {
    suspend fun handle(from: ClientId, ping: SyncPing) {
        val t1 = clock.nowNanos()
        val pong = SyncPong(t0 = ping.t0, t1 = t1, t2 = clock.nowNanos())
        transport.send(from, pong)
    }
}
