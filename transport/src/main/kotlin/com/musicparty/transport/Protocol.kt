package com.musicparty.transport

/**
 * Wire-protocol constants and shared domain types. Pure Kotlin — no Android — so
 * the codec stays unit-testable. See .claude/docs/api-contracts.md for the spec.
 *
 * All multi-byte integers on the wire are big-endian; timestamps are int64
 * nanoseconds on the sender's CLOCK_MONOTONIC.
 */

const val PROTOCOL_VERSION: Int = 1

/** mDNS/NSD service type advertised by the host on the local subnet. */
const val NSD_SERVICE_TYPE: String = "_musicparty._udp."
const val DEFAULT_AUDIO_PORT: Int = 47_000

/** 1-byte message discriminator (api-contracts.md framing table). */
object MessageType {
    const val HELLO: Byte = 0x01
    const val WELCOME: Byte = 0x02
    const val SYNC_PING: Byte = 0x10
    const val SYNC_PONG: Byte = 0x11
    const val AUDIO_CHUNK: Byte = 0x20
    const val TRANSPORT: Byte = 0x30
    const val ACK: Byte = 0x31
}

enum class Role { HOST, CLIENT }

/** Stable identifier the host assigns each client in WELCOME. The host itself is [HOST]. */
@JvmInline
value class ClientId(val value: Long) {
    companion object {
        val HOST = ClientId(0L)
        val UNASSIGNED = ClientId(-1L)
    }
}

enum class PcmEncoding(val wire: Int, val bytesPerSample: Int) {
    PCM_16BIT(1, 2),
    PCM_FLOAT(2, 4);

    companion object {
        fun fromWire(value: Int): PcmEncoding? = entries.firstOrNull { it.wire == value }
    }
}

/**
 * Host-authoritative audio format; clients adopt it verbatim from WELCOME
 * (data-models.md). 48 kHz stereo 16-bit is the Android/Opus native baseline.
 */
data class AudioFormat(
    val sampleRate: Int = 48_000,
    val channelCount: Int = 2,
    val pcmEncoding: PcmEncoding = PcmEncoding.PCM_16BIT,
) {
    /** Bytes for one sample frame across all channels. */
    val frameBytes: Int get() = channelCount * pcmEncoding.bytesPerSample

    fun bytesForDurationMs(ms: Int): Int = (sampleRate.toLong() * ms / 1000).toInt() * frameBytes

    /** Playback duration (nanos) of a raw-PCM buffer of [bytes] in this format. */
    fun durationNanosForBytes(bytes: Int): Long {
        val frames = bytes.toLong() / frameBytes
        return frames * 1_000_000_000L / sampleRate
    }
}

object Capabilities {
    const val NONE: Int = 0
    const val OPUS: Int = 1 shl 0
}

object RejectReason {
    const val NONE: Int = 0
    const val PROTOCOL_MISMATCH: Int = 1
    const val SESSION_FULL: Int = 2
}

object ChunkFlags {
    const val NONE: Int = 0
    const val OPUS: Int = 1 shl 0 // payload is an Opus packet rather than raw PCM (M6)
}

enum class PlaybackCommand(val wire: Int) {
    PLAY(1),
    PAUSE(2),
    SEEK(3),
    STOP(4);

    companion object {
        fun fromWire(value: Int): PlaybackCommand? = entries.firstOrNull { it.wire == value }
    }
}

/** Upper bounds for untrusted, wire-derived lengths. Anything larger is dropped. */
const val MAX_CLIENT_NAME_BYTES: Int = 32
const val MAX_AUDIO_PAYLOAD_BYTES: Int = 8_192
