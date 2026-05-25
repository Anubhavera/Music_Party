package com.musicparty.audio

import com.google.common.truth.Truth.assertThat
import com.musicparty.transport.AudioFormat
import org.junit.Test

class PcmChunkerTest {

    private val format = AudioFormat(sampleRate = 48_000, channelCount = 2) // 16-bit => 4 bytes/frame
    private val budget = 300_000_000L

    // 20 ms @ 48k stereo 16-bit: 960 frames * 4 bytes = 3840 bytes, spaced 20 ms apart.
    private val chunkBytes = 3840
    private val chunkSpacingNanos = 20_000_000L

    private fun chunker() = PcmChunker(format, chunkDurationMs = 20, latencyBudgetNanos = budget)

    @Test
    fun `produces full chunks with sequential seq and gapless play-at`() {
        val c = chunker()
        c.start(hostNowNanos = 1_000L)
        val chunks = c.offer(ByteArray(chunkBytes * 3))

        assertThat(chunks.map { it.seq }).containsExactly(0L, 1L, 2L).inOrder()
        assertThat(chunks[0].playAtNanos).isEqualTo(1_000L + budget)
        assertThat(chunks[1].playAtNanos - chunks[0].playAtNanos).isEqualTo(chunkSpacingNanos)
        assertThat(chunks[2].playAtNanos - chunks[1].playAtNanos).isEqualTo(chunkSpacingNanos)
        chunks.forEach { assertThat(it.payload.size).isEqualTo(chunkBytes) }
    }

    @Test
    fun `accumulates partial feeds across calls`() {
        val c = chunker()
        c.start(0L)
        assertThat(c.offer(ByteArray(chunkBytes - 10))).isEmpty()
        val chunks = c.offer(ByteArray(10)) // completes exactly one chunk
        assertThat(chunks).hasSize(1)
        assertThat(chunks[0].seq).isEqualTo(0L)
    }

    @Test
    fun `flush emits the trailing partial chunk and continues the timeline`() {
        val c = chunker()
        c.start(0L)
        c.offer(ByteArray(chunkBytes)) // seq 0
        val tail = c.offer(ByteArray(100)) // buffered, no full chunk
        assertThat(tail).isEmpty()

        val last = c.flush()!!
        assertThat(last.seq).isEqualTo(1L)
        assertThat(last.payload.size).isEqualTo(100)
        assertThat(last.playAtNanos).isEqualTo(budget + chunkSpacingNanos) // right after chunk 0
    }

    @Test
    fun `play-at uses exact rational frame math (no truncation drift)`() {
        val c = chunker()
        c.start(0L)
        // 100 chunks: the 100th play-at must be exactly 100 * 20ms, with zero accumulated error.
        var last = 0L
        repeat(100) { i ->
            val produced = c.offer(ByteArray(chunkBytes))
            last = produced.single().playAtNanos
            assertThat(last).isEqualTo(budget + i * chunkSpacingNanos)
        }
        assertThat(last).isEqualTo(budget + 99 * chunkSpacingNanos)
    }
}
