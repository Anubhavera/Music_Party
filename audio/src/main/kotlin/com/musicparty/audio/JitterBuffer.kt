package com.musicparty.audio

import com.musicparty.transport.AudioChunk
import java.util.concurrent.ConcurrentSkipListMap

/**
 * Ordered, bounded buffer between the network-receive thread (producer) and the
 * realtime render thread (consumer). Keyed by seq so chunks render in order
 * regardless of arrival order. Backed by a ConcurrentSkipListMap so the consumer
 * never blocks on the producer (architecture threading rules).
 *
 * Policy:
 *  - duplicate / already-rendered seq → ignored.
 *  - over capacity → drop the OLDEST buffered chunk (favor fresh audio).
 *  - a chunk whose local play-at is already in the past (beyond tolerance) → dropped,
 *    never rushed (sync invariant 4), and counted as a late/loss metric.
 *
 * Assumes a SINGLE producer (the one network-receive loop) and a single consumer
 * (the render thread); the size-check/evict pair in [offer] is only race-free under
 * that assumption, which the architecture guarantees.
 */
class JitterBuffer(
    private val capacityChunks: Int = AudioConstants.JITTER_CAPACITY_CHUNKS,
    private val lateToleranceNanos: Long = AudioConstants.LATE_DROP_TOLERANCE_NANOS,
) {
    private val chunks = ConcurrentSkipListMap<Long, AudioChunk>()

    @Volatile private var lastRenderedSeq: Long = -1L
    @Volatile var droppedLate: Long = 0L; private set
    @Volatile var droppedOverflow: Long = 0L; private set

    fun offer(chunk: AudioChunk) {
        if (chunk.seq <= lastRenderedSeq) return // already rendered or passed
        chunks.putIfAbsent(chunk.seq, chunk)
        while (chunks.size > capacityChunks) {
            chunks.pollFirstEntry() ?: break
            droppedOverflow++
        }
    }

    /**
     * Returns the next chunk that is due to render now (within [leadNanos] of its
     * local play-at), removing it. Drops any chunks already past their deadline.
     * Returns null if nothing is due yet.
     *
     * @param toLocalNanos converts a host play-at to this device's local clock.
     */
    fun pollDue(nowLocalNanos: Long, leadNanos: Long, toLocalNanos: (Long) -> Long): AudioChunk? {
        while (true) {
            val entry = chunks.firstEntry() ?: return null
            val localPlayAt = toLocalNanos(entry.value.playAtNanos)
            when {
                localPlayAt < nowLocalNanos - lateToleranceNanos -> {
                    chunks.remove(entry.key)
                    lastRenderedSeq = entry.key
                    droppedLate++
                }
                localPlayAt <= nowLocalNanos + leadNanos -> {
                    chunks.remove(entry.key)
                    lastRenderedSeq = entry.key
                    return entry.value
                }
                else -> return null // head not due yet
            }
        }
    }

    /** Lowest-seq buffered chunk without removing it (used for start-alignment). */
    fun peek(): AudioChunk? = chunks.firstEntry()?.value

    /** Remove and return the lowest-seq chunk unconditionally, marking it rendered. */
    fun removeFirst(): AudioChunk? {
        val entry = chunks.pollFirstEntry() ?: return null
        lastRenderedSeq = entry.key
        return entry.value
    }

    fun size(): Int = chunks.size

    /** 0..1 fill ratio, for host-side buffer-health monitoring. */
    fun health(): Float = (chunks.size.toFloat() / capacityChunks).coerceIn(0f, 1f)

    fun reset() {
        chunks.clear()
        lastRenderedSeq = -1L
        droppedLate = 0L
        droppedOverflow = 0L
    }
}
