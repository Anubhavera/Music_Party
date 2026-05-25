package com.musicparty.sync

/**
 * The synchronized time view shared between the sync loop (writer) and the audio
 * render path (reader). Holds the latest ClockEstimate and converts between this
 * device's local clock and the host clock.
 *
 * On the host the estimate stays UNSYNCED/identity (offset 0) — the host *is* the
 * authority, so hostNow == localNow. On a client the sync loop publishes new
 * estimates via [update]; the audio thread reads conversions without locking.
 */
class SharedClock(
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
) {
    @Volatile
    private var estimate: ClockEstimate = ClockEstimate.UNSYNCED

    fun update(newEstimate: ClockEstimate) {
        estimate = newEstimate
    }

    fun estimate(): ClockEstimate = estimate
    fun isSynced(): Boolean = estimate.confidenceNanos != Long.MAX_VALUE

    /** This device's monotonic clock. */
    fun localNowNanos(): Long = clock.nowNanos()

    /** Current time on the host clock, as seen from here. */
    fun hostNowNanos(): Long = estimate.toHostNanos(clock.nowNanos())

    fun toLocalNanos(hostTimeNanos: Long): Long = estimate.toLocalNanos(hostTimeNanos)
    fun toHostNanos(localTimeNanos: Long): Long = estimate.toHostNanos(localTimeNanos)

    /** Local-clock nanoseconds remaining until a host-scheduled instant; negative if already past. */
    fun nanosUntilHostInstant(hostTimeNanos: Long): Long =
        estimate.toLocalNanos(hostTimeNanos) - clock.nowNanos()

    /** Host-clock play-at for audio emitted now, given the shared budget. Used identically on host and clients. */
    fun playAtFromNow(latencyBudgetNanos: Long = LATENCY_BUDGET_NANOS): Long =
        hostNowNanos() + latencyBudgetNanos
}
