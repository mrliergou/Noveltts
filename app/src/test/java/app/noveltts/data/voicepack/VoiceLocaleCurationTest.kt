package app.noveltts.data.voicepack

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLocaleCurationTest {

    private fun voice(id: String, locale: String, userEnabled: Boolean = true) = VoiceDescriptor(
        systemName = id,
        packId = "p1",
        packName = "Edge",
        engineCode = "edge",
        voiceCode = id,
        param = id,
        displayName = id,
        localeTag = locale,
        gender = 1,
        isOnline = true,
        sampleRate = 24000,
        defaultSpeed = 1f,
        defaultPitch = 1f,
        defaultVolume = 1f,
        description = "",
        licenseRequired = false,
        usable = userEnabled,
        modelDirectory = null,
        userEnabled = userEnabled,
    )

    @Test
    fun classifyLocaleTreatsBlankAndUnmarkedAsUnknown() {
        assertEquals(VoiceLocaleBucket.UNKNOWN, VoiceLocaleCuration.classifyLocale(""))
        assertEquals(VoiceLocaleBucket.UNKNOWN, VoiceLocaleCuration.classifyLocale("   "))
        assertEquals(VoiceLocaleBucket.UNKNOWN, VoiceLocaleCuration.classifyLocale("und"))
        assertEquals(VoiceLocaleBucket.UNKNOWN, VoiceLocaleCuration.classifyLocale("unknown"))
        assertEquals(VoiceLocaleBucket.UNKNOWN, VoiceLocaleCuration.classifyLocale("default"))
        assertEquals(VoiceLocaleBucket.UNKNOWN, VoiceLocaleCuration.classifyLocale("中文"))
        assertEquals(VoiceLocaleBucket.ZH_CN, VoiceLocaleCuration.classifyLocale("zh-CN"))
        assertEquals(VoiceLocaleBucket.ZH_CN, VoiceLocaleCuration.classifyLocale("zh_CN"))
        assertEquals(VoiceLocaleBucket.ZH_CN, VoiceLocaleCuration.classifyLocale("zh-CN-liaoning"))
        assertEquals(VoiceLocaleBucket.ZH_CN, VoiceLocaleCuration.classifyLocale("zh"))
        assertEquals(VoiceLocaleBucket.ZH_HK_TW_YUE, VoiceLocaleCuration.classifyLocale("zh-HK"))
        assertEquals(VoiceLocaleBucket.ZH_HK_TW_YUE, VoiceLocaleCuration.classifyLocale("zh-TW"))
        assertEquals(VoiceLocaleBucket.ZH_HK_TW_YUE, VoiceLocaleCuration.classifyLocale("yue-HK"))
        assertEquals(VoiceLocaleBucket.NON_ZH, VoiceLocaleCuration.classifyLocale("en-US"))
        assertEquals(VoiceLocaleBucket.NON_ZH, VoiceLocaleCuration.classifyLocale("ja-JP"))
    }

    @Test
    fun presetsNeverHideUnknownLocaleVoices() {
        val voices = listOf(
            voice("v-cn", "zh-CN"),
            voice("v-hk", "zh-HK"),
            voice("v-en", "en-US"),
            voice("v-blank", ""),
            voice("v-und", "und"),
        )
        assertEquals(listOf("v-en"), VoiceLocaleCuration.targetsForPreset(voices, VoiceHidePreset.HIDE_NON_ZH))
        assertEquals(listOf("v-hk"), VoiceLocaleCuration.targetsForPreset(voices, VoiceHidePreset.HIDE_CANTONESE_HK_TW))
        assertEquals(listOf("v-hk", "v-en"), VoiceLocaleCuration.targetsForPreset(voices, VoiceHidePreset.ONLY_ZH_CN))
    }

    @Test
    fun onlyZhCnDoesNothingWhenPackHasNoZhCnVoices() {
        val unmarkedOrForeignPack = listOf(
            voice("v-blank", ""),
            voice("v-en", "en-US"),
            voice("v-hk", "zh-HK"),
        )
        assertTrue(VoiceLocaleCuration.targetsForPreset(unmarkedOrForeignPack, VoiceHidePreset.ONLY_ZH_CN).isEmpty())
    }

    @Test
    fun saveBatchPreservesOtherFieldsAndPrunesDefaultEntries() {
        val dir = Files.createTempDirectory("voice-overrides-batch").toFile()
        try {
            val store = VoiceOverrides(dir)
            store.save("v1", VoiceOverride(alias = "晓晓", favorite = true, enabled = true), expected = null)
            val afterHide = store.saveBatch(mapOf("v1" to false, "v2" to false))
            assertEquals("晓晓", afterHide["v1"]?.alias)
            assertTrue(afterHide["v1"]?.favorite == true)
            assertFalse(afterHide["v1"]?.enabled == true)
            assertFalse(afterHide["v2"]?.enabled == true)

            val afterRestore = store.saveBatch(mapOf("v1" to true, "v2" to true))
            assertTrue(afterRestore["v1"]?.enabled == true)
            assertEquals("晓晓", afterRestore["v1"]?.alias)
            assertFalse("v2" in afterRestore)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun displayLabelMarksHiddenVoicesExplicitly() {
        assertEquals("v1", VoiceLocaleCuration.displayLabel(voice("v1", "zh-CN", userEnabled = true)))
        assertEquals("v2（已隐藏）", VoiceLocaleCuration.displayLabel(voice("v2", "zh-CN", userEnabled = false)))
    }
}
