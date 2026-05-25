package com.musicparty.sync

/** Tuning for the clock-sync loop. Defaults follow api-contracts.md (~8 pings, keep lowest-delay, re-sync 2–5 s). */
data class SyncConfig(
    val pingsPerBurst: Int = 8,
    val keepLowestDelay: Int = 4,
    val resyncIntervalNanos: Long = 3 * NANOS_PER_SECOND,
    val stableResyncIntervalNanos: Long = 10 * NANOS_PER_SECOND,
    val stableConfidenceNanos: Long = 2 * NANOS_PER_MILLI,
) {
    init {
        require(pingsPerBurst > 0) { "pingsPerBurst must be > 0" }
        require(keepLowestDelay in 1..pingsPerBurst) { "keepLowestDelay must be in 1..pingsPerBurst" }
    }
}

/**
 * Maintains this client's clock offset to the host from NTP-style samples.
 *
 * Filtering (api-contracts.md): from a burst, keep the lowest-`delay` samples
 * (least network jitter ⇒ most trustworthy offset), take their median offset.
 * A light confidence-weighted blend smooths burst-to-burst noise without chasing
 * jitter; the initial sync is adopted directly so playback can start promptly.
 *
 * Not thread-safe: drive it from a single sync coroutine. Conversions read the
 * latest estimate, which is fine to publish elsewhere via an immutable ClockEstimate.
 */
class ClockOffsetEstimator(
    private val config: SyncConfig = SyncConfig(),
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
) {
    private var estimate: ClockEstimate = ClockEstimate.UNSYNCED

    fun current(): ClockEstimate = estimate
    fun isSynced(): Boolean = estimate.confidenceNanos != Long.MAX_VALUE

    fun toLocalNanos(hostTimeNanos: Long): Long = estimate.toLocalNanos(hostTimeNanos)
    fun toHostNanos(localTimeNanos: Long): Long = estimate.toHostNanos(localTimeNanos)

    /**
     * Fold a burst of samples into the estimate and return the updated value.
     * Bursts smaller than the burst size are still usable (e.g. partial under loss).
     */
    fun acceptBurst(samples: List<ClockSample>): ClockEstimate {
        require(samples.isNotEmpty()) { "cannot accept an empty burst" }
        val kept = samples
            .sortedBy { it.delayNanos }
            .take(config.keepLowestDelay.coerceAtMost(samples.size))
        val measuredOffset = medianOffset(kept)
        val measuredConfidence = kept.minOf { it.delayNanos }
        val now = clock.nowNanos()

        estimate = if (!isSynced()) {
            ClockEstimate(measuredOffset, measuredConfidence, now)
        } else {
            // Weight a low-jitter burst more heavily; never let one noisy burst yank the clock.
            val alpha = if (measuredConfidence <= estimate.confidenceNanos) Alpha.RESPONSIVE else Alpha.STEADY
            val blendedOffset = blend(estimate.offsetNanos, measuredOffset, alpha)
            ClockEstimate(blendedOffset, measuredConfidence, now)
        }
        return estimate
    }

    /** Whether enough time has passed to re-sync; backs off once the estimate is stable (low jitter). */
    fun shouldResync(nowLocalNanos: Long): Boolean {
        if (!isSynced()) return true
        val interval = if (estimate.confidenceNanos <= config.stableConfidenceNanos) {
            config.stableResyncIntervalNanos
        } else {
            config.resyncIntervalNanos
        }
        return nowLocalNanos - estimate.updatedAtLocalNanos >= interval
    }

    private enum class Alpha(val num: Long, val den: Long) {
        RESPONSIVE(1, 2),
        STEADY(1, 5),
    }

    private fun blend(old: Long, new: Long, alpha: Alpha): Long =
        old + (new - old) * alpha.num / alpha.den

    companion object {
        /** Median of the kept samples' offsets. Even counts average the two middle values. */
        fun medianOffset(samples: List<ClockSample>): Long {
            require(samples.isNotEmpty())
            val sorted = samples.map { it.offsetNanos }.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) {
                sorted[mid]
            } else {
                // Average without overflow.
                sorted[mid - 1] + (sorted[mid] - sorted[mid - 1]) / 2
            }
        }
    }
}
