package com.musicparty.audio

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DriftCorrectorTest {

    private val dc = DriftCorrector()

    @Test
    fun `no correction inside the deadband`() {
        assertThat(dc.rateFor(0)).isEqualTo(1f)
        assertThat(dc.rateFor(500_000)).isEqualTo(1f)   // == deadband
        assertThat(dc.rateFor(-500_000)).isEqualTo(1f)
    }

    @Test
    fun `slows down when ahead of schedule`() {
        // error > 0 (ahead) => rate < 1.
        assertThat(dc.rateFor(2_000_000)).isLessThan(1f)
    }

    @Test
    fun `speeds up when behind schedule`() {
        assertThat(dc.rateFor(-2_000_000)).isGreaterThan(1f)
    }

    @Test
    fun `clamps to max ppm for large errors`() {
        // 1 s of error would demand a huge trim; it must clamp to MAX_DRIFT_PPM (500).
        val rate = dc.rateFor(1_000_000_000)
        assertThat(rate).isWithin(1e-7f).of(1f - AudioConstants.MAX_DRIFT_PPM / 1_000_000f)
        assertThat(dc.ppmFor(1_000_000_000)).isEqualTo(-AudioConstants.MAX_DRIFT_PPM)
    }

    @Test
    fun `ppm sign matches rate direction`() {
        assertThat(dc.ppmFor(2_000_000)).isLessThan(0)   // ahead -> negative trim
        assertThat(dc.ppmFor(-2_000_000)).isGreaterThan(0)
    }
}
