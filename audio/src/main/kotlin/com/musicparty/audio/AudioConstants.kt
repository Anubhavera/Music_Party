package com.musicparty.audio

/** Buffer/timing constants for the audio path. See data-models.md (chunk sizing). */
object AudioConstants {
    /** Target audio per AUDIO_CHUNK: small enough for fine scheduling, large enough to amortize packet overhead. */
    const val CHUNK_DURATION_MS: Int = 20

    /** Jitter buffer depth in chunks. Must absorb network jitter; longer = more latency headroom. */
    const val JITTER_CAPACITY_CHUNKS: Int = 64

    /**
     * How early (local nanos) the renderer may pull a chunk before its play-at and
     * hand it to AudioTrack, accounting for the device output buffer. Coarse here;
     * the getTimestamp()-based correction loop refines actual presentation timing.
     */
    const val RENDER_LEAD_NANOS: Long = 5_000_000L // 5 ms

    /** A chunk whose local play-at is more than this in the past is dropped, not rushed. */
    const val LATE_DROP_TOLERANCE_NANOS: Long = 2_000_000L // 2 ms

    /** Drift correction ceiling. Tens of ppm is real DAC drift; cap well above that, far below audible pitch shift. */
    const val MAX_DRIFT_PPM: Int = 500
}
