package com.musicparty.sync

/**
 * One NTP-style 4-timestamp exchange (see .claude/docs/api-contracts.md).
 *
 *   t0 — client send time   (client clock)
 *   t1 — host receive time  (host clock)
 *   t2 — host reply send     (host clock)
 *   t3 — client receive time (client clock)
 *
 * offsetNanos is the standard NTP estimator. Under symmetric one-way delay it
 * equals (hostClock - clientClock); see Time.kt for the project-wide sign rule.
 * delayNanos is the round-trip time minus host processing — lower delay means a
 * more trustworthy offset, so the estimator keeps the lowest-delay samples.
 */
data class ClockSample(
    val t0: Long,
    val t1: Long,
    val t2: Long,
    val t3: Long,
) {
    val offsetNanos: Long get() = ((t1 - t0) + (t2 - t3)) / 2
    val delayNanos: Long get() = (t3 - t0) - (t2 - t1)
}

/**
 * Current best clock-offset estimate for this client relative to the host.
 *
 * confidenceNanos tracks the minimum observed delay behind this estimate — lower
 * is better. updatedAtLocalNanos lets callers decide when to re-sync.
 */
data class ClockEstimate(
    val offsetNanos: Long,
    val confidenceNanos: Long,
    val updatedAtLocalNanos: Long,
) {
    /** Convert a host-clock instant to this device's local clock. */
    fun toLocalNanos(hostTimeNanos: Long): Long = hostTimeNanos - offsetNanos

    /** Convert a local-clock instant to the host clock. */
    fun toHostNanos(localTimeNanos: Long): Long = localTimeNanos + offsetNanos

    companion object {
        /** Before any successful sync: identity offset, effectively no confidence. */
        val UNSYNCED = ClockEstimate(
            offsetNanos = 0L,
            confidenceNanos = Long.MAX_VALUE,
            updatedAtLocalNanos = 0L,
        )
    }
}
