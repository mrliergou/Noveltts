package app.noveltts.data.backup

import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.settings.ThemeColor
import app.noveltts.domain.RolePlaybackSettings
import app.noveltts.domain.UnattributedPolicy

/** Backup projection and restore conversion; persistence and export eligibility stay with their owners. */
internal object BackupSettings {
    // Keep the original projection (including diagnostic count); BackupManager filters portable keys.
    fun snapshot(settings: SettingsStore): Map<String, Any?> = mapOf(
        "punctuationFilter" to settings.punctuationFilter,
        "keepAwake" to settings.keepAwake,
        "narratorVoice" to settings.narratorVoice,
        "dialogueVoice" to settings.dialogueVoice,
        "systemVoice" to settings.systemVoice,
        "edgeEndpoint" to settings.edgeEndpoint,
        "compatibilityProxy" to settings.compatibilityProxy,
        "themeMode" to settings.themeMode,
        "themeColor" to settings.themeColor,
        "unattributedDialogue" to settings.unattributedDialogue,
        "maxRetryCount" to settings.maxRetryCount,
        "requestTimeoutSec" to settings.requestTimeoutSec,
        "maxSegmentChars" to settings.maxSegmentChars,
        "silenceBetweenSegmentsMs" to settings.silenceBetweenSegmentsMs,
        "cacheEnabled" to settings.cacheEnabled,
        "cacheMaxMb" to settings.cacheMaxMb,
        "bgmEnabled" to settings.bgmEnabled,
        "bgmVolume" to settings.bgmVolume,
        "bgmLoop" to settings.bgmLoop,
        "bgmDuck" to settings.bgmDuck,
        "forwardEnabled" to settings.forwardEnabled,
        "forwardPort" to settings.forwardPort,
        "forwardBind" to settings.forwardBind,
    ) + SettingsStore.builtInMultiplierValues(settings.builtInRoles())

    fun normalize(values: Map<String, Any>): Map<String, Any> {
        val ranges = mapOf("maxRetryCount" to SettingsStore.RETRY_COUNT_RANGE, "requestTimeoutSec" to SettingsStore.REQUEST_TIMEOUT_RANGE,
            "maxSegmentChars" to SettingsStore.SEGMENT_CHARS_RANGE, "silenceBetweenSegmentsMs" to SettingsStore.SILENCE_RANGE,
            "cacheMaxMb" to SettingsStore.CACHE_MAX_MB_RANGE, "bgmVolume" to SettingsStore.BGM_VOLUME_RANGE,
            "forwardPort" to SettingsStore.FORWARD_PORT_RANGE)
        return values.mapValues { (key, value) ->
            val range = ranges[key]
            val multiplierRange = SettingsStore.BUILT_IN_MULTIPLIER_RANGES[key]
            when {
                multiplierRange != null && value is Number -> RolePlaybackSettings.multiplier(value.toFloat(), multiplierRange)
                range != null && value is Number -> value.toInt().coerceIn(range)
                key == "forwardBind" -> if (value == SettingsStore.FORWARD_BIND_ALL) value else SettingsStore.FORWARD_BIND_LOOPBACK
                key == "edgeEndpoint" && (value as? String).isNullOrBlank() -> SettingsStore.DEFAULT_EDGE_ENDPOINT
                key == "themeMode" && value !is String ->
                    SettingsStore.DEFAULT_THEME_MODE
                key == "themeMode" ->
                    (value as String).uppercase().takeIf { it in SettingsStore.THEME_MODES }
                        ?: SettingsStore.DEFAULT_THEME_MODE
                key == "themeColor" -> ThemeColor.fromStorage(value as? String).name
                key == "unattributedDialogue" -> UnattributedPolicy.fromStorage(value as? String).name
                else -> value
            }
        }
    }
}
