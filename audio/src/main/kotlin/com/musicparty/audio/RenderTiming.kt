package com.musicparty.audio

/**
 * Instrumented per-chunk timing for the verification harness (data-models.md).
 * Inter-device drift = difference of per-seq actualRenderNanos across devices,
 * compared on the host clock. Target < 20 ms, aim < 5 ms.
 */
data class RenderTiming(
    val seq: Long,
    val scheduledLocalNanos: Long, // play-at translated to this device's clock
    val actualRenderNanos: Long,   // from AudioTrack.getTimestamp()
) {
    val errorNanos: Long get() = actualRenderNanos - scheduledLocalNanos
}
