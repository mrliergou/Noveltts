package app.noveltts.audio

import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 背景音乐对数听感音量（global^2.5 × track）单元测试。 */
class BgmVolumeTest {

    private val delta = 1e-5f

    @Test
    fun perceptualCurveMapsGlobalAndTrackVolumesSmoothly() {
        assertEquals(0f, bgmEffectiveVolume(0, 100), delta)
        assertEquals(1f, bgmEffectiveVolume(100, 100), delta)
        assertEquals(0f, bgmEffectiveVolume(50, 0), delta)

        val at20 = bgmEffectiveVolume(20, 100)
        assertEquals(0.2.pow(2.5).toFloat(), at20, delta)
        assertTrue("20% global should land around comfortable ~0.018 linear (-35 dB)", at20 in 0.015f..0.022f)

        assertEquals((0.2.pow(2.5) * 0.5).toFloat(), bgmEffectiveVolume(20, 50), delta)
        assertEquals((0.2.pow(2.5) * 2.0).toFloat(), bgmEffectiveVolume(20, 200), delta)
        assertEquals(1f, bgmEffectiveVolume(90, 200), delta)
    }

    @Test
    fun outOfRangePercentIsClamped() {
        assertEquals(0f, bgmEffectiveVolume(-10, 100), delta)
        assertEquals(1f, bgmEffectiveVolume(250, 100), delta)
        assertEquals(0f, bgmEffectiveVolume(50, -20), delta)
        assertEquals((0.2.pow(2.5) * 2.0).toFloat(), bgmEffectiveVolume(20, 500), delta)
    }
}
