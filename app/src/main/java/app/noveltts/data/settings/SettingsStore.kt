package app.noveltts.data.settings

import android.content.Context
import app.noveltts.data.config.CONFIGURATION_LOCK
import app.noveltts.domain.BuiltInRole
import app.noveltts.domain.BuiltInRoleSettings
import app.noveltts.domain.RolePlaybackSettings
import app.noveltts.domain.UnattributedPolicy
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.api.EngineRequestOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class SynthesisSettings(
    val narratorVoice: String, val dialogueVoice: String, val systemVoice: String,
    val punctuationFilter: Boolean, val maxSegmentChars: Int, val maxRetryCount: Int,
    val silenceBetweenSegmentsMs: Int, val cacheEnabled: Boolean, val cacheMaxMb: Int,
    val licenseConfigured: Boolean, val options: EngineRequestOptions,
    val builtInRoles: BuiltInRoleSettings,
    val unattributedPolicy: UnattributedPolicy,
)

class SettingsStore(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = AppPreferences.open(appContext)
    private val secrets = SecretStore(appContext)

    fun claimNotificationPermissionPrompt(): Boolean = synchronized(CONFIGURATION_LOCK) {
        if (preferences.getBoolean("notificationPermissionRequested", false)) false
        else { preferences.edit().putBoolean("notificationPermissionRequested", true).apply(); true }
    }

    var keepAwake: Boolean
        get() = synchronized(CONFIGURATION_LOCK) { preferences.getBoolean("keepAwake", false) }
        set(value) = commitValues(mapOf("keepAwake" to value))

    var punctuationFilter: Boolean
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getBoolean(KEY_PUNCTUATION_FILTER, true)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putBoolean(KEY_PUNCTUATION_FILTER, value).apply()
        }

    var narratorVoice: String
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getString(KEY_NARRATOR, "").orEmpty()
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putString(KEY_NARRATOR, value).apply()
        }

    var dialogueVoice: String
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getString(KEY_DIALOGUE, "").orEmpty()
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putString(KEY_DIALOGUE, value).apply()
        }

    /** 旁白/对话的音色沿用旧键，倍率是新增键；缺失或类型不符时按 1 倍处理。 */
    fun builtInRoles(): BuiltInRoleSettings = synchronized(CONFIGURATION_LOCK) {
        BuiltInRoleSettings(readBuiltInRole(BuiltInRole.NARRATOR), readBuiltInRole(BuiltInRole.DIALOGUE))
    }

    fun commitBuiltInRole(role: BuiltInRole, value: RolePlaybackSettings) =
        commitValues(builtInRoleValues(role, value))

    private fun readBuiltInRole(role: BuiltInRole): RolePlaybackSettings {
        val keys = builtInRoleKeys(role)
        fun multiplier(key: String) = runCatching { preferences.getFloat(key, 1f) }.getOrDefault(1f)
        return RolePlaybackSettings(
            voiceId = preferences.getString(keys.voice, "").orEmpty(),
            rate = multiplier(keys.rate), pitch = multiplier(keys.pitch), volume = multiplier(keys.volume),
        ).normalized()
    }

    var systemVoice: String
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getString(KEY_SYSTEM_VOICE, "").orEmpty()
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putString(KEY_SYSTEM_VOICE, value).apply()
        }

    var edgeEndpoint: String
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getString(KEY_EDGE_ENDPOINT, DEFAULT_EDGE_ENDPOINT)
                ?.takeIf { it.isNotBlank() }
                ?: DEFAULT_EDGE_ENDPOINT
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            val endpoint = value.trim().ifBlank { DEFAULT_EDGE_ENDPOINT }
            require(isSecureEdgeEndpoint(endpoint)) { "Edge 端点必须使用有效的 WSS 地址" }
            preferences.edit().putString(KEY_EDGE_ENDPOINT, endpoint).apply()
        }

    // ---- 外观 ---------------------------------------------------------------

    /** 主题模式：LIGHT 固定浅色、DARK 固定深色、SYSTEM 跟随系统；未知值回落到默认。 */
    var themeMode: String
        get() = synchronized(CONFIGURATION_LOCK) {
            normalizeThemeMode(preferences.getString(KEY_THEME_MODE, DEFAULT_THEME_MODE))
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putString(KEY_THEME_MODE, normalizeThemeMode(value)).apply()
        }

    var themeColor: String
        get() = synchronized(CONFIGURATION_LOCK) {
            ThemeColor.fromStorage(preferences.getString(KEY_THEME_COLOR, null)).name
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putString(KEY_THEME_COLOR, ThemeColor.fromStorage(value).name).apply()
        }

    /** 深色生效时将画布压至纯黑（OLED 暗光护眼），默认关闭。 */
    var pureBlackDark: Boolean
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getBoolean(KEY_PURE_BLACK_DARK, DEFAULT_PURE_BLACK_DARK)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putBoolean(KEY_PURE_BLACK_DARK, value).apply()
        }

    fun resetAppearance() = synchronized(CONFIGURATION_LOCK) {
        preferences.edit()
            .putString(KEY_THEME_MODE, DEFAULT_THEME_MODE)
            .putString(KEY_THEME_COLOR, ThemeColor.DEFAULT.name)
            .putBoolean(KEY_PURE_BLACK_DARK, DEFAULT_PURE_BLACK_DARK)
            .apply()
    }

    /** 没写是谁说的对话怎么读，取值见 [UnattributedPolicy]；未知值回落到默认。 */
    var unattributedDialogue: String
        get() = synchronized(CONFIGURATION_LOCK) {
            UnattributedPolicy.fromStorage(preferences.getString(KEY_UNATTRIBUTED_DIALOGUE, null)).name
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putString(KEY_UNATTRIBUTED_DIALOGUE, UnattributedPolicy.fromStorage(value).name).apply()
        }

    // ---- 阶段 7：合成参数 ----------------------------------------------------

    /** 在线合成失败后的重试次数（0-5），默认 1。 */
    var maxRetryCount: Int
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getInt(KEY_MAX_RETRY_COUNT, DEFAULT_MAX_RETRY_COUNT)
            .coerceIn(RETRY_COUNT_RANGE)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putInt(KEY_MAX_RETRY_COUNT, value.coerceIn(RETRY_COUNT_RANGE)).apply()
        }

    /** 单次请求超时（秒，10-180），默认 60。 */
    var requestTimeoutSec: Int
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getInt(KEY_REQUEST_TIMEOUT_SEC, DEFAULT_REQUEST_TIMEOUT_SEC)
            .coerceIn(REQUEST_TIMEOUT_RANGE)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            val seconds = value.coerceIn(REQUEST_TIMEOUT_RANGE)
            preferences.edit().putInt(KEY_REQUEST_TIMEOUT_SEC, seconds).apply()
            forwardTimeout?.value = seconds
        }

    // 界面、备份和转发各持有不同的 SettingsStore。只在首次创建监听前读偏好，接入线程只读当前值。
    internal fun forwardTimeoutSeconds(): StateFlow<Int> = withConfigurationLock {
        forwardTimeout ?: MutableStateFlow(requestTimeoutSec).also { forwardTimeout = it }
    }

    /** 单段最大字符数（100-1000），默认 500。 */
    var maxSegmentChars: Int
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getInt(KEY_MAX_SEGMENT_CHARS, DEFAULT_MAX_SEGMENT_CHARS)
            .coerceIn(SEGMENT_CHARS_RANGE)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putInt(KEY_MAX_SEGMENT_CHARS, value.coerceIn(SEGMENT_CHARS_RANGE)).apply()
        }

    /** 相邻片段之间的静音时长（毫秒），默认 80。 */
    var silenceBetweenSegmentsMs: Int
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getInt(KEY_SILENCE_MS, DEFAULT_SILENCE_MS).coerceIn(SILENCE_RANGE)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putInt(KEY_SILENCE_MS, value.coerceIn(SILENCE_RANGE)).apply()
        }

    // ---- 阶段 7：缓存 --------------------------------------------------------

    var cacheEnabled: Boolean
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getBoolean(KEY_CACHE_ENABLED, DEFAULT_CACHE_ENABLED)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putBoolean(KEY_CACHE_ENABLED, value).apply()
        }

    /** 缓存上限（MB，10-1024），默认 100。 */
    var cacheMaxMb: Int
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getInt(KEY_CACHE_MAX_MB, DEFAULT_CACHE_MAX_MB).coerceIn(CACHE_MAX_MB_RANGE)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putInt(KEY_CACHE_MAX_MB, value.coerceIn(CACHE_MAX_MB_RANGE)).apply()
        }

    var logVerbosity: String
        get() = synchronized(CONFIGURATION_LOCK) {
            app.noveltts.engine.LogVerbosity.fromStorage(
                preferences.getString(KEY_LOG_VERBOSITY, DEFAULT_LOG_VERBOSITY),
            ).name
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            val normalized = app.noveltts.engine.LogVerbosity.fromStorage(value).name
            preferences.edit().putString(KEY_LOG_VERBOSITY, normalized).apply()
        }

    var logDiskMiB: Int
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getInt(KEY_LOG_DISK_MIB, DiagnosticsLog.DEFAULT_DISK_MIB)
                .takeIf { it in DiagnosticsLog.diskOptionsMiB } ?: DiagnosticsLog.DEFAULT_DISK_MIB
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            require(value in DiagnosticsLog.diskOptionsMiB)
            preferences.edit().putInt(KEY_LOG_DISK_MIB, value).apply()
        }

    fun attachDiagnostics() {
        DiagnosticsLog.setVerbosity(app.noveltts.engine.LogVerbosity.fromStorage(logVerbosity))
        DiagnosticsLog.setDiskLimitMiB(logDiskMiB)
        DiagnosticsLog.attachStore(appContext.filesDir)
        DiagnosticsLog.restoreRecent()
    }

    var chapterSfxEnabled: Boolean
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getBoolean(KEY_CHAPTER_SFX_ENABLED, DEFAULT_CHAPTER_SFX_ENABLED)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putBoolean(KEY_CHAPTER_SFX_ENABLED, value).apply()
        }

    var chapterSfxPreset: String
        get() = synchronized(CONFIGURATION_LOCK) {
            app.noveltts.audio.ChapterSfxPreset.fromStorage(
                preferences.getString(KEY_CHAPTER_SFX_PRESET, DEFAULT_CHAPTER_SFX_PRESET),
            ).name
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            val normalized = app.noveltts.audio.ChapterSfxPreset.fromStorage(value).name
            preferences.edit().putString(KEY_CHAPTER_SFX_PRESET, normalized).apply()
        }

    var chapterSfxVolume: Int
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getInt(KEY_CHAPTER_SFX_VOLUME, DEFAULT_CHAPTER_SFX_VOLUME).coerceIn(CHAPTER_SFX_VOLUME_RANGE)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putInt(KEY_CHAPTER_SFX_VOLUME, value.coerceIn(CHAPTER_SFX_VOLUME_RANGE)).apply()
        }

    // ---- 阶段 7：背景音乐 ----------------------------------------------------

    var bgmRememberPosition: Boolean
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getBoolean(KEY_BGM_REMEMBER_POSITION, DEFAULT_BGM_REMEMBER_POSITION)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putBoolean(KEY_BGM_REMEMBER_POSITION, value).apply()
        }

    var bgmStopWithForward: Boolean
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getBoolean(KEY_BGM_STOP_WITH_FORWARD, DEFAULT_BGM_STOP_WITH_FORWARD)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putBoolean(KEY_BGM_STOP_WITH_FORWARD, value).apply()
        }

    var bgmEnabled: Boolean
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getBoolean(KEY_BGM_ENABLED, DEFAULT_BGM_ENABLED)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putBoolean(KEY_BGM_ENABLED, value).apply()
        }

    /** 背景音乐全局音量（0-100），默认 20。 */
    var bgmVolume: Int
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getInt(KEY_BGM_VOLUME, DEFAULT_BGM_VOLUME).coerceIn(BGM_VOLUME_RANGE)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putInt(KEY_BGM_VOLUME, value.coerceIn(BGM_VOLUME_RANGE)).apply()
        }

    /** 背景音乐播放模式（SEQUENTIAL / SHUFFLE / SINGLE_LOOP）。 */
    var bgmPlayMode: String
        get() = synchronized(CONFIGURATION_LOCK) {
            app.noveltts.data.config.BgmPlayMode.fromStorage(
                preferences.getString(KEY_BGM_PLAY_MODE, DEFAULT_BGM_PLAY_MODE),
            ).name
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            val normalized = app.noveltts.data.config.BgmPlayMode.fromStorage(value).name
            preferences.edit().putString(KEY_BGM_PLAY_MODE, normalized).apply()
        }

    /** 仅用于首次迁移旧版单曲设置到 `bgm-playlist.json`。 */
    internal fun legacyBgmUri(): String = synchronized(CONFIGURATION_LOCK) {
        preferences.getString(KEY_BGM_URI, "").orEmpty()
    }

    // ---- 阶段 7：外部调用（Legado HTTP 转发骨架） -----------------------------

    var forwardEnabled: Boolean
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getBoolean(KEY_FORWARD_ENABLED, DEFAULT_FORWARD_ENABLED)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putBoolean(KEY_FORWARD_ENABLED, value).apply()
        }

    /** 转发活跃期是否使用静音媒体通道防止 OEM 后台进程冻结（默认关闭）。 */
    var forwardFreezeGuard: Boolean
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getBoolean(KEY_FORWARD_FREEZE_GUARD, DEFAULT_FORWARD_FREEZE_GUARD)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putBoolean(KEY_FORWARD_FREEZE_GUARD, value).apply()
            app.noveltts.forward.ForwardController.notifyFreezeGuardChanged()
        }

    /** 转发端口（1024-65535），默认 8080。 */
    var forwardPort: Int
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getInt(KEY_FORWARD_PORT, DEFAULT_FORWARD_PORT)
            .coerceIn(FORWARD_PORT_RANGE)
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            preferences.edit().putInt(KEY_FORWARD_PORT, value.coerceIn(FORWARD_PORT_RANGE)).apply()
        }

    /** 绑定地址：127.0.0.1 只监听本机，0.0.0.0 会监听所有网卡。 */
    var forwardBind: String
        get() = synchronized(CONFIGURATION_LOCK) {
            preferences.getString(KEY_FORWARD_BIND, DEFAULT_FORWARD_BIND)
            .orEmpty()
            .takeIf { it == FORWARD_BIND_LOOPBACK || it == FORWARD_BIND_ALL }
            ?: DEFAULT_FORWARD_BIND
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            val normalized = if (value == FORWARD_BIND_ALL) FORWARD_BIND_ALL else FORWARD_BIND_LOOPBACK
            preferences.edit().putString(KEY_FORWARD_BIND, normalized).apply()
        }

    /** 外部调用访问令牌；空串表示尚未生成。 */
    var forwardToken: String
        get() = synchronized(CONFIGURATION_LOCK) {
            val encrypted = secrets.encryptedValue(KEY_FORWARD_TOKEN)
            if (encrypted == null) "" else secrets.get(KEY_FORWARD_TOKEN)
                ?: throw IllegalStateException("访问令牌无法解密，请重新设置")
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            secrets.put(KEY_FORWARD_TOKEN, value.trim())
        }

    /** 语音包整体语速倍率（0.5–2.0），与在线服务独立调节，三入口生效。 */
    var packSpeedMultiplier: Float
        get() = synchronized(CONFIGURATION_LOCK) {
            runCatching { preferences.getFloat(KEY_PACK_SPEED_MULTIPLIER, 1f) }.getOrDefault(1f)
                .takeIf { it.isFinite() }?.coerceIn(SOURCE_SPEED_RANGE) ?: 1f
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            val safe = if (value.isFinite()) value.coerceIn(SOURCE_SPEED_RANGE) else 1f
            preferences.edit().putFloat(KEY_PACK_SPEED_MULTIPLIER, safe).apply()
            app.noveltts.data.voicepack.VoicePackEvents.invalidate()
        }

    /** 在线服务整体语速倍率（0.5–2.0），与语音包独立调节，三入口生效。 */
    var onlineServiceSpeedMultiplier: Float
        get() = synchronized(CONFIGURATION_LOCK) {
            runCatching { preferences.getFloat(KEY_ONLINE_SERVICE_SPEED_MULTIPLIER, 1f) }.getOrDefault(1f)
                .takeIf { it.isFinite() }?.coerceIn(SOURCE_SPEED_RANGE) ?: 1f
        }
        set(value) = synchronized(CONFIGURATION_LOCK) {
            val safe = if (value.isFinite()) value.coerceIn(SOURCE_SPEED_RANGE) else 1f
            preferences.edit().putFloat(KEY_ONLINE_SERVICE_SPEED_MULTIPLIER, safe).apply()
            app.noveltts.data.voicepack.VoicePackEvents.invalidate()
        }

    fun setLicense(value: String?) = synchronized(CONFIGURATION_LOCK) {
        secrets.put(KEY_LICENSE, value)
        app.noveltts.data.voicepack.VoicePackEvents.invalidate()
    }

    fun license(): String? = synchronized(CONFIGURATION_LOCK) { secrets.get(KEY_LICENSE) }

    fun hasLicense(): Boolean = synchronized(CONFIGURATION_LOCK) {
        val encrypted = secrets.encryptedValue(KEY_LICENSE)
        if (!licenseStatusLoaded || encrypted != licenseStatusKey) {
            licenseStatusConfigured = !license().isNullOrBlank()
            licenseStatusKey = encrypted
            licenseStatusLoaded = true
        }
        licenseStatusConfigured
    }

    fun licenseMask(): String {
        val license = license() ?: return ""
        if (license.length <= 8) return "••••••••"
        return license.take(4) + "••••••••" + license.takeLast(4)
    }

    fun <T> withConfigurationLock(block: () -> T): T = synchronized(CONFIGURATION_LOCK, block)
    fun snapshot(): Map<String, Any?> = withConfigurationLock { preferences.all.toMap() }
    fun credentialSnapshot(): Map<String, String> = withConfigurationLock { secrets.encryptedSnapshot() }
    fun restoreCredentialSnapshot(snapshot: Map<String, String>) = withConfigurationLock {
        secrets.restoreEncryptedSnapshot(snapshot)
        app.noveltts.data.voicepack.VoicePackEvents.invalidate()
    }
    fun flush() = withConfigurationLock { check(preferences.edit().commit()) { "设置同步失败" }; secrets.flush() }

    fun synthesisSnapshot(): SynthesisSettings = withConfigurationLock {
        SynthesisSettings(narratorVoice, dialogueVoice, systemVoice, punctuationFilter, maxSegmentChars,
            maxRetryCount, silenceBetweenSegmentsMs, cacheEnabled, cacheMaxMb, hasLicense(),
            EngineRequestOptions(edgeEndpoint, requestTimeoutSec), builtInRoles(),
            UnattributedPolicy.fromStorage(unattributedDialogue))
    }

    /** A checked, single SharedPreferences commit is used for configuration and restore transactions. */
    fun commitValues(values: Map<String, Any?>, replace: Boolean = false) = withConfigurationLock {
        val editor = preferences.edit()
        if (replace) editor.clear()
        // Validate and stage all preference values BEFORE mutating encrypted credentials so an invalid value never leaks forwardToken.
        values.filterKeys { it != KEY_FORWARD_TOKEN }.forEach { (key, value) -> when (value) {
            null -> editor.remove(key)
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is String -> editor.putString(key, value)
            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            else -> throw IllegalArgumentException("不支持的设置项类型：$key")
        } }
        val previousCredentials = if (KEY_FORWARD_TOKEN in values) secrets.encryptedSnapshot() else null
        if (KEY_FORWARD_TOKEN in values) {
            secrets.put(KEY_FORWARD_TOKEN, values[KEY_FORWARD_TOKEN] as? String)
            editor.remove(KEY_FORWARD_TOKEN)
        }
        if (!editor.commit()) {
            previousCredentials?.let(secrets::restoreEncryptedSnapshot)
            error("设置写入失败")
        }
        if (replace || KEY_REQUEST_TIMEOUT_SEC in values) {
            val seconds = values[KEY_REQUEST_TIMEOUT_SEC] as? Int ?: DEFAULT_REQUEST_TIMEOUT_SEC
            forwardTimeout?.value = seconds.coerceIn(REQUEST_TIMEOUT_RANGE)
        }
        if (replace || KEY_PACK_SPEED_MULTIPLIER in values || KEY_ONLINE_SERVICE_SPEED_MULTIPLIER in values) {
            app.noveltts.data.voicepack.VoicePackEvents.invalidate()
        }
        if (replace || KEY_FORWARD_FREEZE_GUARD in values) {
            app.noveltts.forward.ForwardController.notifyFreezeGuardChanged()
        }
        if ("keepAwake" in values && app.noveltts.service.PlaybackSession.activeCount() > 0)
            runCatching { appContext.startForegroundService(android.content.Intent(appContext, app.noveltts.service.PlaybackForegroundService::class.java)) }
    }

    fun commitForward(config: app.noveltts.forward.ForwardConfig) {
        config.validationError()?.let { throw IllegalArgumentException(it) }
        commitValues(mapOf(KEY_FORWARD_ENABLED to config.enabled, KEY_FORWARD_BIND to config.host,
            KEY_FORWARD_PORT to config.port, KEY_FORWARD_TOKEN to config.token.trim()))
    }

    private fun normalizeThemeMode(value: String?): String =
        value?.trim()?.uppercase()?.takeIf { it in THEME_MODES } ?: DEFAULT_THEME_MODE

    companion object {
        fun isSecureEdgeEndpoint(value: String): Boolean = runCatching {
            val uri = java.net.URI(value)
            uri.scheme == "wss" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null
        }.getOrDefault(false)
        private var licenseStatusLoaded = false
        private var licenseStatusKey: String? = null
        private var licenseStatusConfigured = false
        private var forwardTimeout: MutableStateFlow<Int>? = null
        /**
         * Edge 朗读端点。必须与 edge-tts 参考实现保持一致：
         * 旧版 `api.msedgeservices.com/tts/cognitiveservices/websocket/v1` 会直接返回 403。
         */
        const val DEFAULT_EDGE_ENDPOINT =
            "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"

        /** 主题模式的三个取值；写入前会归一，读到未知值时按 [DEFAULT_THEME_MODE] 处理。 */
        const val THEME_MODE_LIGHT = "LIGHT"
        const val THEME_MODE_DARK = "DARK"
        const val THEME_MODE_SYSTEM = "SYSTEM"
        val THEME_MODES = setOf(THEME_MODE_LIGHT, THEME_MODE_DARK, THEME_MODE_SYSTEM)
        const val DEFAULT_THEME_MODE = THEME_MODE_SYSTEM
        const val DEFAULT_PURE_BLACK_DARK = false

        const val DEFAULT_MAX_RETRY_COUNT = 1
        const val DEFAULT_REQUEST_TIMEOUT_SEC = 60
        const val DEFAULT_MAX_SEGMENT_CHARS = 500
        const val DEFAULT_SILENCE_MS = 80
        const val DEFAULT_CACHE_ENABLED = true
        const val DEFAULT_CACHE_MAX_MB = 100
        const val DEFAULT_BGM_ENABLED = false
        const val DEFAULT_BGM_STOP_WITH_FORWARD = true
        const val DEFAULT_BGM_REMEMBER_POSITION = false
        const val DEFAULT_BGM_VOLUME = 20
        const val DEFAULT_BGM_PLAY_MODE = "SEQUENTIAL"
        const val DEFAULT_CHAPTER_SFX_ENABLED = false
        const val DEFAULT_CHAPTER_SFX_PRESET = "PAGE_TURN"
        const val DEFAULT_CHAPTER_SFX_VOLUME = 60
        const val DEFAULT_LOG_VERBOSITY = "BASIC"
        const val DEFAULT_FORWARD_ENABLED = false
        const val DEFAULT_FORWARD_FREEZE_GUARD = false
        const val DEFAULT_FORWARD_PORT = 8080
        const val FORWARD_BIND_LOOPBACK = "127.0.0.1"
        const val FORWARD_BIND_ALL = "0.0.0.0"
        const val DEFAULT_FORWARD_BIND = FORWARD_BIND_LOOPBACK

        val RETRY_COUNT_RANGE = 0..5
        val REQUEST_TIMEOUT_RANGE = 10..180
        val SEGMENT_CHARS_RANGE = 100..1000
        val SILENCE_RANGE = 0..2000
        val CACHE_MAX_MB_RANGE = 10..1024
        val BGM_VOLUME_RANGE = 0..100
        val CHAPTER_SFX_VOLUME_RANGE = 0..200
        val FORWARD_PORT_RANGE = 1024..65535

        class BuiltInRoleKeys(val voice: String, val rate: String, val pitch: String, val volume: String)

        fun builtInRoleKeys(role: BuiltInRole): BuiltInRoleKeys = when (role) {
            BuiltInRole.NARRATOR -> BuiltInRoleKeys(KEY_NARRATOR, "narratorRate", "narratorPitch", "narratorVolume")
            BuiltInRole.DIALOGUE -> BuiltInRoleKeys(KEY_DIALOGUE, "dialogueRate", "dialoguePitch", "dialogueVolume")
        }

        /** 倍率设置键 → 允许范围；备份白名单与还原校验共用。 */
        val BUILT_IN_MULTIPLIER_RANGES: Map<String, ClosedFloatingPointRange<Float>> =
            BuiltInRole.entries.map(::builtInRoleKeys).flatMap { keys ->
                listOf(keys.rate to RolePlaybackSettings.RATE_RANGE, keys.pitch to RolePlaybackSettings.RATE_RANGE,
                    keys.volume to RolePlaybackSettings.VOLUME_RANGE)
            }.toMap()

        fun builtInRoleValues(role: BuiltInRole, value: RolePlaybackSettings): Map<String, Any?> {
            val keys = builtInRoleKeys(role)
            val saved = value.normalized()
            return mapOf(keys.voice to saved.voiceId, keys.rate to saved.rate, keys.pitch to saved.pitch,
                keys.volume to saved.volume)
        }

        fun builtInMultiplierValues(roles: BuiltInRoleSettings): Map<String, Any?> =
            BuiltInRole.entries.flatMap { role ->
                val keys = builtInRoleKeys(role)
                builtInRoleValues(role, roles[role]).filterKeys { it != keys.voice }.toList()
            }.toMap()

        val SOURCE_SPEED_RANGE = 0.5f..2f

        private const val KEY_PUNCTUATION_FILTER = "punctuationFilter"
        private const val KEY_PACK_SPEED_MULTIPLIER = "packSpeedMultiplier"
        private const val KEY_ONLINE_SERVICE_SPEED_MULTIPLIER = "onlineServiceSpeedMultiplier"
        private const val KEY_THEME_MODE = "themeMode"
        private const val KEY_THEME_COLOR = "themeColor"
        private const val KEY_PURE_BLACK_DARK = "pureBlackDark"
        private const val KEY_UNATTRIBUTED_DIALOGUE = "unattributedDialogue"
        private const val KEY_NARRATOR = "narratorVoice"
        private const val KEY_DIALOGUE = "dialogueVoice"
        private const val KEY_SYSTEM_VOICE = "systemVoice"
        private const val KEY_EDGE_ENDPOINT = "edgeEndpoint"
        private const val KEY_LICENSE = "embeddedSpeechLicense"
        private const val KEY_MAX_RETRY_COUNT = "maxRetryCount"
        private const val KEY_REQUEST_TIMEOUT_SEC = "requestTimeoutSec"
        private const val KEY_MAX_SEGMENT_CHARS = "maxSegmentChars"
        private const val KEY_SILENCE_MS = "silenceBetweenSegmentsMs"
        private const val KEY_CACHE_ENABLED = "cacheEnabled"
        private const val KEY_CACHE_MAX_MB = "cacheMaxMb"
        private const val KEY_BGM_ENABLED = "bgmEnabled"
        private const val KEY_BGM_STOP_WITH_FORWARD = "bgmStopWithForward"
        private const val KEY_BGM_REMEMBER_POSITION = "bgmRememberPosition"
        private const val KEY_BGM_VOLUME = "bgmVolume"
        private const val KEY_BGM_PLAY_MODE = "bgmPlayMode"
        private const val KEY_BGM_URI = "bgmUri"
        private const val KEY_CHAPTER_SFX_ENABLED = "chapterSfxEnabled"
        private const val KEY_CHAPTER_SFX_PRESET = "chapterSfxPreset"
        private const val KEY_CHAPTER_SFX_VOLUME = "chapterSfxVolume"
        private const val KEY_LOG_VERBOSITY = "logVerbosity"
        private const val KEY_LOG_DISK_MIB = "logDiskMiB"
        private const val KEY_FORWARD_ENABLED = "forwardEnabled"
        private const val KEY_FORWARD_FREEZE_GUARD = "forwardFreezeGuard"
        private const val KEY_FORWARD_PORT = "forwardPort"
        private const val KEY_FORWARD_BIND = "forwardBind"
        private const val KEY_FORWARD_TOKEN = "forwardToken"
    }
}
