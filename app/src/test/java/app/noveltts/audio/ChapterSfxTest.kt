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

    @Test
    fun volumeGainSupportsUpTo200PercentWithSafeSaturation() {
        fun peak(pcm: ByteArray): Int {
            var maxAbs = 0
            var i = 0
            while (i + 1 < pcm.size) {
                val lo = pcm[i].toInt() and 0xFF
                val hi = pcm[i + 1].toInt() shl 8
                val sample = kotlin.math.abs((hi or lo).toShort().toInt())
                if (sample > maxAbs) maxAbs = sample
                i += 2
            }
            return maxAbs
        }
        val peak100 = peak(ChapterSfx.loadPcm(ChapterSfxPreset.WOOD_BLOCK, volumePercent = 100))
        val peak200 = peak(ChapterSfx.loadPcm(ChapterSfxPreset.WOOD_BLOCK, volumePercent = 200))
        assertTrue("200% peak ($peak200) should exceed 100% peak ($peak100)", peak200 > peak100)
        assertTrue(peak200 <= Short.MAX_VALUE)

        // Custom full-scale PCM saturates safely without integer wrap-around at 200%.
        val file = Files.createTempFile("chapter-sfx-hot", ".pcm").toFile()
        try {
            val hot = ByteArray(4)
            hot[0] = (24000 and 0xFF).toByte()
            hot[1] = ((24000 shr 8) and 0xFF).toByte()
            hot[2] = ((-24000) and 0xFF).toByte()
            hot[3] = (((-24000) shr 8) and 0xFF).toByte()
            file.writeBytes(hot)
            val amplified = ChapterSfx.loadPcm(ChapterSfxPreset.CUSTOM, volumePercent = 200, customFile = file)
            val s0 = (((amplified[1].toInt() shl 8) or (amplified[0].toInt() and 0xFF))).toShort().toInt()
            val s1 = (((amplified[3].toInt() shl 8) or (amplified[2].toInt() and 0xFF))).toShort().toInt()
            assertEquals(Short.MAX_VALUE.toInt(), s0)
            assertEquals(Short.MIN_VALUE.toInt(), s1)
        } finally {
            file.delete()
        }
    }
}
