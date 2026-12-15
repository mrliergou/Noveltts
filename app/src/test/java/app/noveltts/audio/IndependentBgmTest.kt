package app.noveltts.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IndependentBgmTest {
    @Test
    fun onlyOptedInSameTrackPauseKeepsPosition() {
        assertFalse(IndependentBgm.PAUSED.keepPosition(remember = false, sameTrack = true))
        assertTrue(IndependentBgm.PAUSED.keepPosition(remember = true, sameTrack = true))
        assertFalse(IndependentBgm.PAUSED.keepPosition(remember = true, sameTrack = false))
        assertFalse(IndependentBgm.OFF.keepPosition(remember = true, sameTrack = true))
    }

    @Test
    fun manualPlaybackIgnoresFollowAndPreviewTriggersEvenWhilePaused() {
        for (follow in listOf(true, false)) {
            for (preview in listOf(true, false)) {
                assertTrue(IndependentBgm.PLAYING.wantsAudio(preview, follow))
                assertFalse(IndependentBgm.PAUSED.wantsAudio(preview, follow))
                assertEquals(preview || follow, IndependentBgm.OFF.wantsAudio(preview, follow))
            }
        }
        assertTrue(IndependentBgm.PAUSED.active)
        assertFalse(IndependentBgm.OFF.active)
    }

    @Test
    fun fadeCanReverseAndClampsAtBothEndpoints() {
        val fade = BgmFade()
        assertEquals(0f, fade.gain, 0f)
        repeat(10) { assertFalse(fade.step(up = true)) }
        assertEquals(0.5f, fade.gain, 0.001f)
        assertFalse(fade.step(up = false))
        assertEquals(0.4f, fade.gain, 0.001f)
        assertFalse(fade.step(up = true))
        assertEquals(0.45f, fade.gain, 0.001f)
        repeat(20) { fade.step(up = true) }
        assertTrue(fade.step(up = true))
        assertEquals(1f, fade.gain, 0f)
        repeat(10) { fade.step(up = false) }
        assertTrue(fade.step(up = false))
        assertEquals(0f, fade.gain, 0f)
    }
}
