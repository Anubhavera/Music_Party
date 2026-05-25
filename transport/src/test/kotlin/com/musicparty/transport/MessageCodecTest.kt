package com.musicparty.transport

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MessageCodecTest {

    private fun roundTrip(message: WireMessage): WireMessage? =
        MessageCodec.encode(message).let { MessageCodec.decode(it) }

    @Test
    fun `hello round-trips`() {
        val msg = Hello(PROTOCOL_VERSION, "Anubhav's Pixel", Capabilities.OPUS)
        assertThat(roundTrip(msg)).isEqualTo(msg)
    }

    @Test
    fun `welcome accept round-trips with format and budget`() {
        val msg = Welcome(
            accepted = true,
            rejectReason = RejectReason.NONE,
            sessionId = 0xDEAD_BEEFL,
            format = AudioFormat(48_000, 2, PcmEncoding.PCM_16BIT),
            latencyBudgetNanos = 300_000_000L,
            clientId = ClientId(7),
        )
        assertThat(roundTrip(msg)).isEqualTo(msg)
    }

    @Test
    fun `welcome reject round-trips`() {
        val msg = Welcome(false, RejectReason.PROTOCOL_MISMATCH, 1, AudioFormat(), 300_000_000L, ClientId.UNASSIGNED)
        // clientId encodes as u32; UNASSIGNED (-1) becomes 0xFFFFFFFF on decode — compare the decoded form.
        val decoded = roundTrip(msg) as Welcome
        assertThat(decoded.accepted).isFalse()
        assertThat(decoded.rejectReason).isEqualTo(RejectReason.PROTOCOL_MISMATCH)
        assertThat(decoded.format).isEqualTo(AudioFormat())
    }

    @Test
    fun `sync ping and pong round-trip`() {
        assertThat(roundTrip(SyncPing(123_456_789L))).isEqualTo(SyncPing(123_456_789L))
        val pong = SyncPong(1L, 2L, 3L)
        assertThat(roundTrip(pong)).isEqualTo(pong)
    }

    @Test
    fun `audio chunk round-trips including payload and opus flag`() {
        val payload = ByteArray(3840) { (it % 256).toByte() } // ~20ms @ 48k stereo 16-bit
        val msg = AudioChunk(seq = 42, playAtNanos = 9_000_000_000L, flags = ChunkFlags.OPUS, payload = payload)
        val decoded = roundTrip(msg) as AudioChunk
        assertThat(decoded).isEqualTo(msg)
        assertThat(decoded.isOpus).isTrue()
        assertThat(decoded.payload).isEqualTo(payload)
    }

    @Test
    fun `large sequence numbers survive the u32 boundary`() {
        val msg = AudioChunk(seq = 0xFFFF_FFFEL, playAtNanos = 1L, flags = 0, payload = ByteArray(0))
        assertThat((roundTrip(msg) as AudioChunk).seq).isEqualTo(0xFFFF_FFFEL)
    }

    @Test
    fun `all transport commands round-trip`() {
        for (cmd in PlaybackCommand.entries) {
            val msg = TransportControl(cmd, atNanos = 5L, arg = 12_000L)
            assertThat(roundTrip(msg)).isEqualTo(msg)
        }
    }

    @Test
    fun `ack round-trips`() {
        val msg = Ack(PlaybackCommand.SEEK, seq = 99)
        assertThat(roundTrip(msg)).isEqualTo(msg)
    }

    // --- malformed input is dropped (returns null), never throws ---

    @Test
    fun `empty datagram decodes to null`() {
        assertThat(MessageCodec.decode(ByteArray(0))).isNull()
    }

    @Test
    fun `unknown type byte decodes to null`() {
        assertThat(MessageCodec.decode(byteArrayOf(0x7F))).isNull()
    }

    @Test
    fun `truncated message decodes to null`() {
        val full = MessageCodec.encode(SyncPong(1, 2, 3))
        val truncated = full.copyOf(full.size - 4)
        assertThat(MessageCodec.decode(truncated)).isNull()
    }

    @Test
    fun `chunk lying about payload length is dropped`() {
        // type, seq(4), playAt(8), flags(1), payloadLen(2)=9999, but no payload bytes follow.
        val b = java.nio.ByteBuffer.allocate(1 + 4 + 8 + 1 + 2)
            .put(MessageType.AUDIO_CHUNK)
            .putInt(1)
            .putLong(1L)
            .put(0)
            .putShort(9999.toShort())
            .array()
        assertThat(MessageCodec.decode(b)).isNull()
    }

    @Test
    fun `unknown pcm encoding is dropped`() {
        val b = java.nio.ByteBuffer.allocate(1 + 1 + 1 + 4 + 4 + 1 + 1 + 8 + 4)
            .put(MessageType.WELCOME).put(1).put(0).putInt(1).putInt(48_000).put(2).put(99) // bad encoding
            .putLong(1L).putInt(1).array()
        assertThat(MessageCodec.decode(b)).isNull()
    }

    @Test
    fun `oversized client name is dropped`() {
        val b = java.nio.ByteBuffer.allocate(1 + 2 + 2 + 1)
            .put(MessageType.HELLO).putShort(1).putShort(0).put(100.toByte()) // claims 100-byte name
            .array()
        assertThat(MessageCodec.decode(b)).isNull()
    }
}
