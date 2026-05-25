package com.musicparty.sync

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ClockOffsetEstimatorTest {

    private class FakeClock(var now: Long = 0L) : MonotonicClock {
        override fun nowNanos(): Long = now
    }

    /** A sample carrying a chosen offset and delay directly (bypassing the 4-timestamp build). */
    private fun sampleWith(offset: Long, delay: Long): ClockSample {
        // Choose t-values that yield exactly the requested offset and delay.
        // With t0=0 and host processing 0 (t2 == t1) and t3 = delay:
        //   offset = (2*t1 - delay)/2  =>  t1 = offset + delay/2
        //   delay  = t3 = delay
        // delay must be even for an exact integer offset (all callers pass even delays).
        require(delay % 2 == 0L) { "test helper needs an even delay" }
        val t1 = offset + delay / 2
        return ClockSample(t0 = 0, t1 = t1, t2 = t1, t3 = delay)
    }

    @Test
    fun `medianOffset handles odd and even counts`() {
        val odd = listOf(10L, 30L, 20L).map { sampleWith(it, delay = 2) }
        assertThat(ClockOffsetEstimator.medianOffset(odd)).isEqualTo(20L)

        val even = listOf(10L, 40L, 20L, 30L).map { sampleWith(it, delay = 2) }
        assertThat(ClockOffsetEstimator.medianOffset(even)).isEqualTo(25L) // (20 + 30)/2
    }

    @Test
    fun `keeps lowest-delay samples and ignores high-jitter outliers`() {
        val est = ClockOffsetEstimator(SyncConfig(pingsPerBurst = 8, keepLowestDelay = 4))
        // Four trustworthy low-delay samples near -1ms, four high-delay garbage offsets.
        val good = listOf(
            sampleWith(offset = -1_000_000L, delay = 100L),
            sampleWith(offset = -1_010_000L, delay = 120L),
            sampleWith(offset = -990_000L, delay = 90L),
            sampleWith(offset = -1_005_000L, delay = 110L),
        )
        val garbage = listOf(
            sampleWith(offset = 5_000_000L, delay = 9_000L),
            sampleWith(offset = -8_000_000L, delay = 8_000L),
            sampleWith(offset = 3_000_000L, delay = 7_500L),
            sampleWith(offset = 0L, delay = 12_000L),
        )
        val result = est.acceptBurst(good + garbage)
        // Estimate should sit among the good samples, nowhere near the garbage.
        assertThat(result.offsetNanos).isAtLeast(-1_010_000L)
        assertThat(result.offsetNanos).isAtMost(-990_000L)
        assertThat(result.confidenceNanos).isEqualTo(90L) // lowest delay among kept
    }

    @Test
    fun `result is independent of burst ordering`() {
        val samples = listOf(
            sampleWith(-1_000_000L, 100L),
            sampleWith(-1_010_000L, 300L),
            sampleWith(-990_000L, 200L),
            sampleWith(-1_005_000L, 50L),
        )
        val a = ClockOffsetEstimator(SyncConfig(pingsPerBurst = 4, keepLowestDelay = 3)).acceptBurst(samples)
        val b = ClockOffsetEstimator(SyncConfig(pingsPerBurst = 4, keepLowestDelay = 3)).acceptBurst(samples.shuffled())
        assertThat(a.offsetNanos).isEqualTo(b.offsetNanos)
        assertThat(a.confidenceNanos).isEqualTo(b.confidenceNanos)
    }

    @Test
    fun `first burst is adopted directly then later bursts blend gently`() {
        val clock = FakeClock(now = 1_000L)
        val est = ClockOffsetEstimator(SyncConfig(keepLowestDelay = 1), clock)

        val first = est.acceptBurst(listOf(sampleWith(offset = -1_000_000L, delay = 100L)))
        assertThat(first.offsetNanos).isEqualTo(-1_000_000L)
        assertThat(first.updatedAtLocalNanos).isEqualTo(1_000L)

        // A higher-delay (less confident) second burst blends with STEADY weight (1/5).
        clock.now = 2_000L
        val second = est.acceptBurst(listOf(sampleWith(offset = -1_040_000L, delay = 500L)))
        // -1_000_000 + (-1_040_000 - -1_000_000)/5 = -1_000_000 - 8_000
        assertThat(second.offsetNanos).isEqualTo(-1_008_000L)
        assertThat(second.updatedAtLocalNanos).isEqualTo(2_000L)
    }

    @Test
    fun `a more confident burst is weighted more responsively`() {
        val est = ClockOffsetEstimator(SyncConfig(keepLowestDelay = 1))
        est.acceptBurst(listOf(sampleWith(offset = -1_000_000L, delay = 500L)))
        // Lower delay than before => RESPONSIVE weight (1/2).
        val r = est.acceptBurst(listOf(sampleWith(offset = -1_040_000L, delay = 100L)))
        // -1_000_000 + (-1_040_000 - -1_000_000)/2 = -1_020_000
        assertThat(r.offsetNanos).isEqualTo(-1_020_000L)
    }

    @Test
    fun `shouldResync is true before sync and false immediately after`() {
        val clock = FakeClock(now = 0L)
        val est = ClockOffsetEstimator(SyncConfig(), clock)
        assertThat(est.shouldResync(clock.now)).isTrue()

        est.acceptBurst(listOf(sampleWith(offset = 0L, delay = 100L)))
        assertThat(est.shouldResync(clock.now)).isFalse()
    }

    @Test
    fun `shouldResync respects the stable backoff interval`() {
        val cfg = SyncConfig(
            resyncIntervalNanos = 3 * NANOS_PER_SECOND,
            stableResyncIntervalNanos = 10 * NANOS_PER_SECOND,
            stableConfidenceNanos = 2 * NANOS_PER_MILLI,
        )
        val clock = FakeClock(now = 0L)
        val est = ClockOffsetEstimator(cfg, clock)
        // Stable: confidence well below the stable threshold => long interval applies.
        est.acceptBurst(listOf(sampleWith(offset = 0L, delay = 1 * NANOS_PER_MILLI)))

        assertThat(est.shouldResync(4 * NANOS_PER_SECOND)).isFalse() // past short, before long
        assertThat(est.shouldResync(11 * NANOS_PER_SECOND)).isTrue() // past long
    }

    @Test
    fun `unsynced estimate reports not synced`() {
        val est = ClockOffsetEstimator()
        assertThat(est.isSynced()).isFalse()
        est.acceptBurst(listOf(sampleWith(offset = 0L, delay = 10L)))
        assertThat(est.isSynced()).isTrue()
    }
}
