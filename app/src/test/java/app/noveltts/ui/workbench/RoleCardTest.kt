package app.noveltts.ui.workbench

import app.noveltts.domain.RolePlaybackSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class RoleCardTest {
    @Test
    fun omitDefaultParametersAndKeepFractionalAdjustments() {
        assertEquals("", RolePlaybackSettings().adjustmentLabel())
        assertEquals("语速 1.25× · 音量 85%", RolePlaybackSettings(rate = 1.25f, volume = 0.85f).adjustmentLabel())
    }

    @Test
    fun muteComesFirstWithoutRepeatingVolume() {
        val muted = RolePlaybackSettings(rate = 1.1f, pitch = 0.95f, volume = 0f)
        assertEquals("静音 · 语速 1.1× · 音调 0.95×", muted.adjustmentLabel())
    }
}
