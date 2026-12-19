package app.noveltts.audio

import app.noveltts.domain.sha256Hex
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterSfxTest {

    @Test
    fun builtInPresetsGenerateValidPcmAndRespectZeroVolume() {
        for (preset in ChapterSfxPreset.entries.filterNot { it == ChapterSfxPreset.CUSTOM }) {
            val pcm = ChapterSfx.loadPcm(preset, volumePercent = 80)
            assertTrue("Expected non-empty PCM for $preset", pcm.size > ChapterSfx.TRAILING_SILENCE_BYTES)
            assertEquals(0, pcm.size % 2)
            assertEquals(0, ChapterSfx.loadPcm(preset, volumePercent = 0).size)
        }
    }

    @Test
    fun recordingsMatchSelectedPcmBeforeTrailingSilence() {
        // 试听原件的 PCM 摘要，避免资源缺失后回退到翻页声也能通过测试。
        val recordings = mapOf(
            ChapterSfxPreset.PIANO_FINALE to "a717e670f46ec619739fb7cd1f9a992d27637042c0272bbb32b8e5c982f3c534",
            ChapterSfxPreset.OLD_BOOKSHOP to "76729cf186f987af2ab44f6a9f907df592aa8d960046206ee174a0fd1fbc9006",
            ChapterSfxPreset.STAGE_CURTAIN to "68267fdf41f9ce057f0bb00699888b462613697777e414dfecb30868fa135d95",
            ChapterSfxPreset.STORYTELLER_BLOCK to "303cf55ba9f6685e426c825ff6f529dae0ea91a6d083924e078f6bb3122babec",
        )
        for ((preset, digest) in recordings) {
            val pcm = ChapterSfx.loadPcm(preset, volumePercent = 100)
            val end = pcm.size - ChapterSfx.TRAILING_SILENCE_BYTES
            assertTrue(preset.name, end in 2..ChapterSfx.MAX_CUSTOM_BYTES)
            assertEquals(preset.name, digest, pcm.copyOf(end).sha256Hex())
            assertTrue(preset.name, (end until pcm.size).all { pcm[it] == 0.toByte() })
            assertEquals(peak(pcm) * 2, peak(ChapterSfx.loadPcm(preset, volumePercent = 200)))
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

    private fun peak(pcm: ByteArray): Int {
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
}
