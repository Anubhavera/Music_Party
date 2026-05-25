package com.musicparty.transport

/**
 * Decoded protocol messages. One sealed hierarchy used in both directions; the
 * codec turns these to/from datagrams. Pure Kotlin — no Android, no IO.
 */
sealed interface WireMessage

/** client → host: join request. */
data class Hello(
    val protocolVersion: Int,
    val clientName: String,
    val capabilities: Int,
) : WireMessage

/** host → client: join response. On reject, accepted=false carries a [rejectReason]. */
data class Welcome(
    val accepted: Boolean,
    val rejectReason: Int,
    val sessionId: Long,
    val format: AudioFormat,
    val latencyBudgetNanos: Long,
    val clientId: ClientId,
) : WireMessage

/** client → host: t0 = client send time (client clock). */
data class SyncPing(val t0: Long) : WireMessage

/** host → client: echoes t0 plus host receive (t1) and host send (t2). */
data class SyncPong(val t0: Long, val t1: Long, val t2: Long) : WireMessage

/**
 * host → client (unicast): one scheduled audio chunk.
 * playAtNanos is on the HOST clock; the client converts via its offset and renders then.
 */
class AudioChunk(
    val seq: Long,
    val playAtNanos: Long,
    val flags: Int,
    val payload: ByteArray,
) : WireMessage {
    val isOpus: Boolean get() = flags and ChunkFlags.OPUS != 0

    // Value semantics over the payload — handy for tests and dedup.
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioChunk) return false
        return seq == other.seq &&
            playAtNanos == other.playAtNanos &&
            flags == other.flags &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = seq.hashCode()
        result = 31 * result + playAtNanos.hashCode()
        result = 31 * result + flags
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

/** host → client: a playback control to take effect at a scheduled host instant. */
data class TransportControl(
    val command: PlaybackCommand,
    val atNanos: Long,
    val arg: Long,
) : WireMessage

/** client → host: acknowledges a reliable control message. */
data class Ack(
    val command: PlaybackCommand,
    val seq: Long,
) : WireMessage

/** A validated inbound message together with who sent it (host sees the client; clients see [ClientId.HOST]). */
data class InboundMessage(
    val from: ClientId,
    val message: WireMessage,
)

/** Anything the orchestration layer hands to the transport to send. */
typealias OutboundMessage = WireMessage
