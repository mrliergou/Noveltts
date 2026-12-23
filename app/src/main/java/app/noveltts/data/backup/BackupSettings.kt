package app.noveltts.data.backup

import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.settings.ThemeColor
import app.noveltts.domain.RolePlaybackSettings
import app.noveltts.domain.UnattributedPolicy

/** Backup projection and restore conversion; persistence and export eligibility stay with their owners. */
internal object BackupSettings {
    fun snapshot(settings: SettingsStore): Map<String, Any?> = mapOf(
        "punctuationFilter" to settings.punctuationFilter,
        "keepAwake" to settings.keepAwake,
        "narratorVoice" to settings.narratorVoice,
        "dialogueVoice" to settings.dialogueVoice,
        "systemVoice" to settings.systemVoice,
        "themeMode" to settings.themeMode,
        "themeColor" to settings.themeColor,
        "pureBlackDark" to settings.pureBlackDark,
        "unattributedDialogue" to settings.unattributedDialogue,
        "maxRetryCount" to settings.maxRetryCount,
        "requestTimeoutSec" to settings.requestTimeoutSec,
        "maxSegmentChars" to settings.maxSegmentChars,
        "silenceBetweenSegmentsMs" to settings.silenceBetweenSegmentsMs,
        "cacheEnabled" to settings.cacheEnabled,
        "cacheMaxMb" to settings.cacheMaxMb,
        "bgmEnabled" to settings.bgmEnabled,
        "bgmStopWithForward" to settings.bgmStopWithForward,
        "bgmRememberPosition" to settings.bgmRememberPosition,
        "forwardFreezeGuard" to settings.forwardFreezeGuard,
        "bgmVolume" to settings.bgmVolume,
        "bgmPlayMode" to settings.bgmPlayMode,
        "chapterSfxEnabled" to settings.chapterSfxEnabled,
        "chapterSfxPreset" to settings.chapterSfxPreset,
        "chapterSfxVolume" to settings.chapterSfxVolume,
        "packSpeedMultiplier" to settings.packSpeedMultiplier,
        "onlineServiceSpeedMultiplier" to settings.onlineServiceSpeedMultiplier,
    ) + SettingsStore.builtInMultiplierValues(settings.builtInRoles())

    fun normalize(values: Map<String, Any>): Map<String, Any> {
        val ranges = mapOf(
            "maxRetryCount" to SettingsStore.RETRY_COUNT_RANGE,
            "requestTimeoutSec" to SettingsStore.REQUEST_TIMEOUT_RANGE,
            "maxSegmentChars" to SettingsStore.SEGMENT_CHARS_RANGE,
            "silenceBetweenSegmentsMs" to SettingsStore.SILENCE_RANGE,
            "cacheMaxMb" to SettingsStore.CACHE_MAX_MB_RANGE,
            "bgmVolume" to SettingsStore.BGM_VOLUME_RANGE,
            "chapterSfxVolume" to SettingsStore.CHAPTER_SFX_VOLUME_RANGE,
        )
        return values.mapValues { (key, value) ->
            val range = ranges[key]
            val multiplierRange = SettingsStore.BUILT_IN_MULTIPLIER_RANGES[key]
                ?: if (key == "packSpeedMultiplier" || key == "onlineServiceSpeedMultiplier") SettingsStore.SOURCE_SPEED_RANGE else null
            when {
                multiplierRange != null && value is Number -> RolePlaybackSettings.multiplier(value.toFloat(), multiplierRange)
                range != null && value is Number -> value.toInt().coerceIn(range)
                key == "themeMode" && value !is String -> SettingsStore.DEFAULT_THEME_MODE
                key == "themeMode" ->
                    (value as String).uppercase().takeIf { it in SettingsStore.THEME_MODES }
                        ?: SettingsStore.DEFAULT_THEME_MODE
                key == "themeColor" -> ThemeColor.fromStorage(value as? String).name
                key == "unattributedDialogue" -> UnattributedPolicy.fromStorage(value as? String).name
                key == "bgmPlayMode" -> app.noveltts.data.config.BgmPlayMode.fromStorage(value as? String).name
                key == "chapterSfxPreset" -> app.noveltts.audio.ChapterSfxPreset.fromStorage(value as? String).name
                else -> value
            }
        }
    }
}
