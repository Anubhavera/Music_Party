package com.musicparty.sync

/**
 * Time and clock primitives for Music Party. Pure Kotlin — no Android, no IO.
 *
 * Sign convention (the single most important rule in this module — a mismatched
 * sign is the classic multi-room sync bug, so it lives in exactly one place):
 *
 *   offsetNanos  = hostClock - clientClock   (as produced by the NTP formula below)
 *   localNanos   = hostNanos - offsetNanos   (host instant expressed on this device)
 *   hostNanos    = localNanos + offsetNanos
 *
 * This matches `.claude/rules/architecture.md` rule 2 (`localTime = hostTime - offset`)
 * and `.claude/rules/conventions.md`. It is enforced by ClockMathTest with concrete
 * synthetic clocks so it can never silently flip.
 *
 * NOTE on the spec docs: api-contracts.md and data-models.md verbally label the offset
 * as (clientClock - hostClock). That label is inconsistent with the standard NTP
 * estimator they also specify — ((t1-t0)+(t2-t3))/2 evaluates to (hostClock - clientClock)
 * under symmetric delay (proven in ClockMathTest). This code follows the FORMULA plus the
 * must-follow conversion above; do not "correct" the sign to match the docs' prose without
 * flipping the conversion too, or you reintroduce the classic sync bug.
 */

/** Shared latency budget. Every chunk's play-at = hostNow + this, applied identically on host and clients. */
const val LATENCY_BUDGET_NANOS: Long = 300_000_000L // 300 ms

/** Tunable bounds for the budget. Must exceed worst-case (jitter + decode + output latency) of any device. */
const val MIN_LATENCY_BUDGET_NANOS: Long = 150_000_000L // 150 ms
const val MAX_LATENCY_BUDGET_NANOS: Long = 400_000_000L // 400 ms

const val NANOS_PER_MILLI: Long = 1_000_000L
const val NANOS_PER_SECOND: Long = 1_000_000_000L

/** An instant on the host's CLOCK_MONOTONIC. */
@JvmInline
value class HostTimeNanos(val value: Long)

/** An instant on this device's CLOCK_MONOTONIC. */
@JvmInline
value class LocalTimeNanos(val value: Long)

/**
 * Monotonic time source. The only authority is CLOCK_MONOTONIC; wall-clock time
 * must never be used for scheduling (architecture.md sync invariant 1).
 *
 * Kept as an interface so :sync stays free of platform calls and tests can inject
 * a deterministic clock. The default reads System.nanoTime() (CLOCK_MONOTONIC on the JVM/ART).
 */
fun interface MonotonicClock {
    fun nowNanos(): Long

    companion object {
        val SYSTEM: MonotonicClock = MonotonicClock { System.nanoTime() }
    }
}

fun Long.nanosToMillis(): Long = this / NANOS_PER_MILLI
fun Long.millisToNanos(): Long = this * NANOS_PER_MILLI

fun Long.coerceLatencyBudget(): Long =
    coerceIn(MIN_LATENCY_BUDGET_NANOS, MAX_LATENCY_BUDGET_NANOS)
