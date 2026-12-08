package app.noveltts.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 背景音乐音量换算的单元测试（纯逻辑，不碰 Android）。 */
class BgmVolumeTest {

    private val delta = 1e-6f

    @Test
    fun volumePercentMapsToZeroToOne() {
        assertEquals(0f, bgmTargetVolume(0, false), delta)
        assertEquals(0.3f, bgmTargetVolume(30, false), delta)
        assertEquals(1f, bgmTargetVolume(100, false), delta)
    }

    @Test
    fun duckingMultipliesByDuckFactor() {
        assertEquals(0.3f * BGM_DUCK_FACTOR, bgmTargetVolume(30, true), delta)
        assertEquals(1f * BGM_DUCK_FACTOR, bgmTargetVolume(100, true), delta)
        // 静音时压低仍是静音。
        assertEquals(0f, bgmTargetVolume(0, true), delta)
    }

    @Test
    fun duckedVolumeIsNeverLouderThanPlainVolume() {
        for (percent in 0..100) {
            assertTrue(bgmTargetVolume(percent, true) <= bgmTargetVolume(percent, false) + delta)
        }
    }

    @Test
    fun outOfRangePercentIsClamped() {
        assertEquals(0f, bgmTargetVolume(-10, false), delta)
        assertEquals(1f, bgmTargetVolume(250, false), delta)
        assertEquals(BGM_DUCK_FACTOR, bgmTargetVolume(250, true), delta)
    }
}
