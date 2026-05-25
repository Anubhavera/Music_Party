package com.musicparty.transport

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/**
 * Encodes/decodes [WireMessage] to/from big-endian datagrams. Pure Kotlin.
 *
 * Decoding treats the wire as UNTRUSTED (conventions.md): every length is
 * bounds-checked before use and any malformed datagram yields null (dropped at
 * the transport boundary, never propagated upward). Encoding is total.
 */
object MessageCodec {

    fun encode(message: WireMessage): ByteArray = when (message) {
        is Hello -> encodeHello(message)
        is Welcome -> encodeWelcome(message)
        is SyncPing -> buf(1 + 8).put(MessageType.SYNC_PING).putLong(message.t0).array()
        is SyncPong -> buf(1 + 24).put(MessageType.SYNC_PONG)
            .putLong(message.t0).putLong(message.t1).putLong(message.t2).array()
        is AudioChunk -> encodeChunk(message)
        is TransportControl -> buf(1 + 1 + 8 + 8).put(MessageType.TRANSPORT)
            .put(message.command.wire.toByte()).putLong(message.atNanos).putLong(message.arg).array()
        is Ack -> buf(1 + 1 + 4).put(MessageType.ACK)
            .put(message.command.wire.toByte()).putInt(message.seq.toInt()).array()
    }

    /** Returns the decoded message, or null if the bytes are malformed/truncated. */
    fun decode(bytes: ByteArray, length: Int = bytes.size): WireMessage? {
        if (length < 1) return null
        val b = ByteBuffer.wrap(bytes, 0, length)
        return try {
            when (b.get()) {
                MessageType.HELLO -> decodeHello(b)
                MessageType.WELCOME -> decodeWelcome(b)
                MessageType.SYNC_PING -> SyncPing(b.long)
                MessageType.SYNC_PONG -> SyncPong(b.long, b.long, b.long)
                MessageType.AUDIO_CHUNK -> decodeChunk(b)
                MessageType.TRANSPORT -> decodeTransport(b)
                MessageType.ACK -> decodeAck(b)
                else -> null
            }
        } catch (_: BufferUnderflowException) {
            null // truncated datagram
        } catch (_: MalformedMessage) {
            null // failed a validity/bounds check
        }
    }

    // --- encode helpers ---

    private fun encodeHello(m: Hello): ByteArray {
        val name = m.clientName.encodeToByteArray().let {
            if (it.size <= MAX_CLIENT_NAME_BYTES) it else it.copyOf(MAX_CLIENT_NAME_BYTES)
        }
        return buf(1 + 2 + 2 + 1 + name.size)
            .put(MessageType.HELLO)
            .putShort(m.protocolVersion.toShort())
            .putShort(m.capabilities.toShort())
            .put(name.size.toByte())
            .put(name)
            .array()
    }

    private fun encodeWelcome(m: Welcome): ByteArray =
        // type(1) accepted(1) reason(1) sessionId(4) sampleRate(4) channels(1) encoding(1) budget(8) clientId(4)
        buf(1 + 1 + 1 + 4 + 4 + 1 + 1 + 8 + 4)
            .put(MessageType.WELCOME)
            .put(if (m.accepted) 1 else 0)
            .put(m.rejectReason.toByte())
            .putInt(m.sessionId.toInt())
            .putInt(m.format.sampleRate)
            .put(m.format.channelCount.toByte())
            .put(m.format.pcmEncoding.wire.toByte())
            .putLong(m.latencyBudgetNanos)
            .putInt(m.clientId.value.toInt())
            .array()

    private fun encodeChunk(m: AudioChunk): ByteArray {
        require(m.payload.size <= MAX_AUDIO_PAYLOAD_BYTES) { "chunk payload too large" }
        return buf(1 + 4 + 8 + 1 + 2 + m.payload.size)
            .put(MessageType.AUDIO_CHUNK)
            .putInt(m.seq.toInt())
            .putLong(m.playAtNanos)
            .put(m.flags.toByte())
            .putShort(m.payload.size.toShort())
            .put(m.payload)
            .array()
    }

    // --- decode helpers ---

    private fun decodeHello(b: ByteBuffer): WireMessage {
        val version = b.uShort()
        val capabilities = b.uShort()
        val nameLen = b.uByte()
        if (nameLen > MAX_CLIENT_NAME_BYTES || nameLen > b.remaining()) throw MalformedMessage
        val name = ByteArray(nameLen).also { b.get(it) }
        return Hello(version, String(name, StandardCharsets.UTF_8), capabilities)
    }

    private fun decodeWelcome(b: ByteBuffer): WireMessage {
        val accepted = b.uByte() != 0
        val rejectReason = b.uByte()
        val sessionId = b.uInt()
        val sampleRate = b.int
        val channelCount = b.uByte()
        val encoding = PcmEncoding.fromWire(b.uByte()) ?: throw MalformedMessage
        val budget = b.long
        val clientId = b.uInt()
        if (sampleRate <= 0 || channelCount <= 0) throw MalformedMessage
        return Welcome(
            accepted = accepted,
            rejectReason = rejectReason,
            sessionId = sessionId,
            format = AudioFormat(sampleRate, channelCount, encoding),
            latencyBudgetNanos = budget,
            clientId = ClientId(clientId),
        )
    }

    private fun decodeChunk(b: ByteBuffer): WireMessage {
        val seq = b.uInt()
        val playAt = b.long
        val flags = b.uByte()
        val payloadLen = b.uShort()
        if (payloadLen > MAX_AUDIO_PAYLOAD_BYTES || payloadLen > b.remaining()) throw MalformedMessage
        val payload = ByteArray(payloadLen).also { b.get(it) }
        return AudioChunk(seq, playAt, flags, payload)
    }

    private fun decodeTransport(b: ByteBuffer): WireMessage {
        val command = PlaybackCommand.fromWire(b.uByte()) ?: throw MalformedMessage
        return TransportControl(command, b.long, b.long)
    }

    private fun decodeAck(b: ByteBuffer): WireMessage {
        val command = PlaybackCommand.fromWire(b.uByte()) ?: throw MalformedMessage
        return Ack(command, b.uInt())
    }

    private fun buf(size: Int): ByteBuffer = ByteBuffer.allocate(size) // big-endian by default

    // Unsigned reads. ByteBuffer.get/getShort/getInt throw BufferUnderflowException when short.
    private fun ByteBuffer.uByte(): Int = get().toInt() and 0xFF
    private fun ByteBuffer.uShort(): Int = short.toInt() and 0xFFFF
    private fun ByteBuffer.uInt(): Long = int.toLong() and 0xFFFF_FFFFL

    private object MalformedMessage : RuntimeException() {
        private fun readResolve(): Any = MalformedMessage
        override fun fillInStackTrace(): Throwable = this // cheap: this is control flow, not an error
    }
}
