package app.noveltts.audio

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterSfxTest {

    @Test
    fun builtInPresetsGenerateValidPcmAndRespectZeroVolume() {
        for (preset in listOf(ChapterSfxPreset.PAGE_TURN, ChapterSfxPreset.WIND_CHIME, ChapterSfxPreset.WOOD_BLOCK)) {
            val pcm = ChapterSfx.loadPcm(preset, volumePercent = 80)
            assertTrue("Expected non-empty PCM for $preset", pcm.size > ChapterSfx.TRAILING_SILENCE_BYTES)
            assertEquals(0, pcm.size % 2)
            assertEquals(0, ChapterSfx.loadPcm(preset, volumePercent = 0).size)
        }
    }

    @Test
    fun customPresetLoadsCachedPcmAndCooldownPreventsDoubleFire() {
        val file = Files.createTempFile("chapter-sfx", ".pcm").toFile()
        try {
            file.writeBytes(ByteArray(2000) { 0x10 })
            val pcm = ChapterSfx.loadPcm(ChapterSfxPreset.CUSTOM, volumePercent = 100, customFile = file)
            assertEquals(2000 + ChapterSfx.TRAILING_SILENCE_BYTES, pcm.size)
        } finally {
            file.delete()
        }
        val base = System.currentTimeMillis() + 60_000L
        assertTrue(ChapterSfx.tryAcquireCooldown(base))
        assertFalse(ChapterSfx.tryAcquireCooldown(base + 5_000L))
        assertTrue(ChapterSfx.tryAcquireCooldown(base + 11_000L))
    }
}
