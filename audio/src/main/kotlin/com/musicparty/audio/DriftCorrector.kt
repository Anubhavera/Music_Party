package com.musicparty.audio

/**
 * Holds a client's output aligned to the schedule against slow DAC drift (tens of
 * ppm). Sample-level only — never large jumps/seeks mid-playback (sync invariant 5).
 *
 * Pure proportional controller: from the measured render error (actual - scheduled
 * presentation time) it produces a tiny playback-rate trim, applied via
 * AudioTrack.setPlaybackParams(speed). Inside the deadband it returns rate 1.0 so
 * we don't hunt around zero. Output is clamped to [AudioConstants.MAX_DRIFT_PPM].
 *
 *   error > 0  → this device is AHEAD of schedule → slow down (rate < 1).
 *   error < 0  → BEHIND → speed up (rate > 1).
 */
class DriftCorrector(
    private val deadbandNanos: Long = 500_000L,            // 0.5 ms
    private val proportionalPpmPerMs: Double = 40.0,        // ppm of trim per ms of error
    private val maxPpm: Int = AudioConstants.MAX_DRIFT_PPM,
) {
    /** @return playback speed multiplier to apply (e.g. 0.9997..1.0003). */
    fun rateFor(errorNanos: Long): Float {
        if (kotlin.math.abs(errorNanos) <= deadbandNanos) return 1f
        val errorMs = errorNanos / 1_000_000.0
        val ppm = (-errorMs * proportionalPpmPerMs).coerceIn(-maxPpm.toDouble(), maxPpm.toDouble())
        return (1.0 + ppm / 1_000_000.0).toFloat()
    }

    /** ppm equivalent of [rateFor], for logging/telemetry. */
    fun ppmFor(errorNanos: Long): Int = ((rateFor(errorNanos) - 1f) * 1_000_000f).toInt()
}
