package com.musicparty.sync

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Pins the clock-offset math and — critically — the sign convention. These tests
 * use a synthetic two-clock simulation where the true skew is known, so any
 * future sign flip in the offset or in host<->local conversion fails loudly.
 */
class ClockMathTest {

    /**
     * Build one NTP exchange. `skew` is (clientClock - hostClock): a positive skew
     * means the client clock reads ahead of the host. `upDelay`/`downDelay` are the
     * one-way network delays; `hostProc` is host receive->send processing.
     */
    private fun sample(
        skew: Long,
        upDelay: Long,
        downDelay: Long,
        hostProc: Long,
        t0: Long = 1_000_000L,
    ): ClockSample {
        val t1 = (t0 - skew) + upDelay          // host receive (host clock)
        val t2 = t1 + hostProc                  // host send (host clock)
        val t3 = (t2 + skew) + downDelay        // client receive (client clock)
        return ClockSample(t0, t1, t2, t3)
    }

    @Test
    fun `offset equals host minus client under symmetric delay`() {
        // Client is 1 ms ahead of host => host - client = -1ms.
        val s = sample(skew = 1_000_000L, upDelay = 50_000L, downDelay = 50_000L, hostProc = 10_000L)
        assertThat(s.offsetNanos).isEqualTo(-1_000_000L)
    }

    @Test
    fun `offset sign flips with skew direction`() {
        val clientAhead = sample(skew = 2_000_000L, upDelay = 30_000L, downDelay = 30_000L, hostProc = 5_000L)
        val clientBehind = sample(skew = -2_000_000L, upDelay = 30_000L, downDelay = 30_000L, hostProc = 5_000L)
        assertThat(clientAhead.offsetNanos).isEqualTo(-2_000_000L)
        assertThat(clientBehind.offsetNanos).isEqualTo(2_000_000L)
    }

    @Test
    fun `delay is round trip minus host processing`() {
        val s = sample(skew = 500_000L, upDelay = 40_000L, downDelay = 60_000L, hostProc = 12_000L)
        assertThat(s.delayNanos).isEqualTo(100_000L) // upDelay + downDelay
    }

    @Test
    fun `toLocalNanos maps a host instant onto the client clock`() {
        val skew = 1_000_000L // client 1ms ahead
        val s = sample(skew = skew, upDelay = 50_000L, downDelay = 50_000L, hostProc = 10_000L)
        val est = ClockEstimate(s.offsetNanos, s.delayNanos, updatedAtLocalNanos = 0L)

        // A host instant of t2 should map to the client reading at that same moment: t2 + skew.
        val hostInstant = s.t2
        assertThat(est.toLocalNanos(hostInstant)).isEqualTo(hostInstant + skew)
    }

    @Test
    fun `host and local conversions round-trip`() {
        val est = ClockEstimate(offsetNanos = -1_234_567L, confidenceNanos = 100L, updatedAtLocalNanos = 0L)
        val host = 9_999_000_000L
        assertThat(est.toHostNanos(est.toLocalNanos(host))).isEqualTo(host)

        val local = 5_555_000_000L
        assertThat(est.toLocalNanos(est.toHostNanos(local))).isEqualTo(local)
    }

    @Test
    fun `asymmetric delay biases the offset by half the asymmetry`() {
        // Known NTP limitation: error == (upDelay - downDelay)/2. Documenting it keeps the filter honest.
        val s = sample(skew = 0L, upDelay = 80_000L, downDelay = 20_000L, hostProc = 5_000L)
        assertThat(s.offsetNanos).isEqualTo(30_000L) // (80k - 20k)/2
    }
}
