package com.musicparty.audio

import com.musicparty.sync.LATENCY_BUDGET_NANOS
import com.musicparty.sync.NANOS_PER_SECOND
import com.musicparty.transport.AudioChunk
import com.musicparty.transport.AudioFormat

/**
 * Cuts a PCM stream into fixed-duration [AudioChunk]s with absolute play-at times.
 *
 * The play-at timeline is anchored ONCE at stream start (hostNow + budget) and
 * advances by exact frame counts — never re-sampled from the clock per chunk —
 * so consecutive chunks are perfectly gapless and a started client never drifts
 * from the schedule (drift correction then handles only DAC divergence). Pure
 * Kotlin; runs on the host decode coroutine, not the realtime audio thread.
 *
 * play-at(frameIndex) = anchorHostNanos + frameIndex * NANOS_PER_SECOND / sampleRate
 * (division performed last to avoid integer-truncation drift).
 */
class PcmChunker(
    private val format: AudioFormat,
    chunkDurationMs: Int = AudioConstants.CHUNK_DURATION_MS,
    private val latencyBudgetNanos: Long = LATENCY_BUDGET_NANOS,
) {
    private val framesPerChunk: Int = format.sampleRate * chunkDurationMs / 1000
    private val chunkBytes: Int = framesPerChunk * format.frameBytes

    private var pending = ByteArray(chunkBytes * 2)
    private var pendingSize = 0
    private var seq = 0L

    /** Frames emitted since [start]; used by the host to report playback position. */
    var framesEmitted = 0L
        private set

    private var anchorHostNanos = 0L
    private var started = false

    init {
        require(framesPerChunk > 0) { "chunk duration too small for sample rate" }
    }

    /** Begin a new stream; sets the play-at anchor. Call before [offer]. */
    fun start(hostNowNanos: Long) {
        anchorHostNanos = hostNowNanos + latencyBudgetNanos
        seq = 0
        framesEmitted = 0
        pendingSize = 0
        started = true
    }

    /** Feed decoded PCM; returns any full chunks produced (possibly empty). */
    fun offer(pcm: ByteArray, length: Int = pcm.size): List<AudioChunk> {
        check(started) { "call start() before offer()" }
        appendPending(pcm, length)
        if (pendingSize < chunkBytes) return emptyList()

        val out = ArrayList<AudioChunk>(pendingSize / chunkBytes)
        var offset = 0
        while (pendingSize - offset >= chunkBytes) {
            out += cut(pending, offset, chunkBytes)
            offset += chunkBytes
        }
        compactPending(offset)
        return out
    }

    /** Emit the final partial chunk (if any). Call once at end of stream. */
    fun flush(): AudioChunk? {
        if (pendingSize == 0) return null
        val chunk = cut(pending, 0, pendingSize)
        pendingSize = 0
        return chunk
    }

    private fun cut(src: ByteArray, offset: Int, len: Int): AudioChunk {
        val payload = src.copyOfRange(offset, offset + len)
        val playAt = anchorHostNanos + framesEmitted * NANOS_PER_SECOND / format.sampleRate
        framesEmitted += len / format.frameBytes
        return AudioChunk(seq = seq++, playAtNanos = playAt, flags = 0, payload = payload)
    }

    private fun appendPending(pcm: ByteArray, length: Int) {
        ensureCapacity(pendingSize + length)
        System.arraycopy(pcm, 0, pending, pendingSize, length)
        pendingSize += length
    }

    private fun compactPending(consumed: Int) {
        val remaining = pendingSize - consumed
        if (remaining > 0) System.arraycopy(pending, consumed, pending, 0, remaining)
        pendingSize = remaining
    }

    private fun ensureCapacity(needed: Int) {
        if (needed <= pending.size) return
        var newSize = pending.size * 2
        while (newSize < needed) newSize *= 2
        pending = pending.copyOf(newSize)
    }
}
