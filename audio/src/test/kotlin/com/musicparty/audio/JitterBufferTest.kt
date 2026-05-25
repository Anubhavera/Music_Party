package com.musicparty.audio

import com.google.common.truth.Truth.assertThat
import com.musicparty.transport.AudioChunk
import org.junit.Test

class JitterBufferTest {

    private val identity: (Long) -> Long = { it }

    private fun chunk(seq: Long, playAt: Long) =
        AudioChunk(seq = seq, playAtNanos = playAt, flags = 0, payload = ByteArray(4))

    @Test
    fun `renders chunks in seq order regardless of arrival order`() {
        val jb = JitterBuffer()
        jb.offer(chunk(2, playAt = 300))
        jb.offer(chunk(0, playAt = 100))
        jb.offer(chunk(1, playAt = 200))

        assertThat(jb.pollDue(nowLocalNanos = 1000, leadNanos = 0, identity)?.seq).isEqualTo(0L)
        assertThat(jb.pollDue(nowLocalNanos = 1000, leadNanos = 0, identity)?.seq).isEqualTo(1L)
        assertThat(jb.pollDue(nowLocalNanos = 1000, leadNanos = 0, identity)?.seq).isEqualTo(2L)
        assertThat(jb.pollDue(nowLocalNanos = 1000, leadNanos = 0, identity)).isNull()
    }

    @Test
    fun `does not return a chunk before it is due`() {
        val jb = JitterBuffer()
        jb.offer(chunk(0, playAt = 200))
        assertThat(jb.pollDue(nowLocalNanos = 100, leadNanos = 10, identity)).isNull()
        assertThat(jb.pollDue(nowLocalNanos = 195, leadNanos = 10, identity)?.seq).isEqualTo(0L)
    }

    @Test
    fun `drops late chunks instead of rushing them`() {
        val jb = JitterBuffer(lateToleranceNanos = 0)
        jb.offer(chunk(0, playAt = 100))
        jb.offer(chunk(1, playAt = 200))
        jb.offer(chunk(2, playAt = 300))

        // now well past 100 and 200; only seq2 is still future.
        assertThat(jb.pollDue(nowLocalNanos = 250, leadNanos = 0, identity)).isNull()
        assertThat(jb.droppedLate).isEqualTo(2L)
        // seq2 renders once due.
        assertThat(jb.pollDue(nowLocalNanos = 300, leadNanos = 0, identity)?.seq).isEqualTo(2L)
    }

    @Test
    fun `ignores duplicates and already-rendered seqs`() {
        val jb = JitterBuffer()
        jb.offer(chunk(5, playAt = 100))
        jb.offer(chunk(5, playAt = 100))
        assertThat(jb.size()).isEqualTo(1)

        assertThat(jb.pollDue(1000, 0, identity)?.seq).isEqualTo(5L)
        jb.offer(chunk(5, playAt = 100)) // already rendered
        assertThat(jb.size()).isEqualTo(0)
    }

    @Test
    fun `drops the oldest chunk when over capacity`() {
        val jb = JitterBuffer(capacityChunks = 2)
        jb.offer(chunk(0, playAt = 100))
        jb.offer(chunk(1, playAt = 200))
        jb.offer(chunk(2, playAt = 300))

        assertThat(jb.size()).isEqualTo(2)
        assertThat(jb.droppedOverflow).isEqualTo(1L)
        // oldest (seq0) was evicted; seq1 is now head.
        assertThat(jb.pollDue(1000, 0, identity)?.seq).isEqualTo(1L)
    }

    @Test
    fun `health reflects fill ratio`() {
        val jb = JitterBuffer(capacityChunks = 4)
        assertThat(jb.health()).isEqualTo(0f)
        jb.offer(chunk(0, 100))
        jb.offer(chunk(1, 200))
        assertThat(jb.health()).isEqualTo(0.5f)
    }

    @Test
    fun `offset conversion shifts the due check`() {
        val jb = JitterBuffer()
        jb.offer(chunk(0, playAt = 1_000))
        // Host play-at 1000, client is +500 ahead: localPlayAt = host - offset(=-500) = 1500.
        val toLocal: (Long) -> Long = { it + 500 }
        assertThat(jb.pollDue(nowLocalNanos = 1_200, leadNanos = 0, toLocal)).isNull() // not due (1500 > 1200)
        assertThat(jb.pollDue(nowLocalNanos = 1_500, leadNanos = 0, toLocal)?.seq).isEqualTo(0L)
    }
}
