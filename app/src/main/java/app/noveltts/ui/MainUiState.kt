package app.noveltts.ui

import app.noveltts.data.config.ReadingProfile
import app.noveltts.domain.BookLibrary
import app.noveltts.data.config.RuleRecoveryCandidate
import app.noveltts.data.settings.SettingsStore
import app.noveltts.ui.theme.ThemeMode
import app.noveltts.data.voicepack.CatalogEntry
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoicePack
import app.noveltts.domain.BuiltInRoleSettings
import app.noveltts.domain.PipelineIssue
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleGroup
import app.noveltts.domain.RuleSet
import app.noveltts.domain.UnattributedPolicy

enum class AppSection(val label: String) {
    WORKBENCH("工作台"),
    PACKS("语音包"),
    ONLINE_SERVICES("在线服务"),
    BOOKS("角色"),
    REPLACEMENTS("替换"),
    SETTINGS("设置"),
}

internal const val PACK_BUSY_IMPORT = "import"
data class PackUpdatePreview(
    val name: String,
    val previousVersion: String,
    val nextVersion: String,
    val linkedRoles: Int?,
    val linkedCharacters: Int?,
    val linkedPools: Int?,
    val linkedProfiles: Int?,
    val linkedDefaults: Int,
) {
    companion object {
        fun from(
            candidate: VoicePack,
            previous: VoicePack,
            roles: List<RoleRule>?,
            books: BookLibrary?,
            profiles: List<ReadingProfile>?,
            defaults: List<String>,
        ): PackUpdatePreview {
            fun belongsToPack(voiceId: String) = app.noveltts.domain.VoiceId.belongsToPack(voiceId, previous.id)
            return PackUpdatePreview(
                name = candidate.name,
                previousVersion = previous.version,
                nextVersion = candidate.version,
                linkedRoles = roles?.count { it.voiceIds.any(::belongsToPack) },
                linkedCharacters = books?.books?.sumOf { book -> book.characters.count { belongsToPack(it.voiceId) } },
                linkedPools = books?.books?.count { book -> book.voicePool.any(::belongsToPack) },
                linkedProfiles = profiles?.count { profile ->
                    listOf(profile.narratorVoice, profile.dialogueVoice, profile.systemVoice).any(::belongsToPack)
                },
                linkedDefaults = defaults.count(::belongsToPack),
            )
        }
    }
}

data class PreviewSegment(
    val text: String,
    val isDialogue: Boolean,
    val voiceId: String?,
    val voiceName: String,
    val roleName: String?,
    val id: String = "",
    val explanation: String = "",
    /** 已配角色但依据不够确定，需要用户核对。 */
    val uncertain: Boolean = false,
)

data class MainUiState(
    val startupLoading: Boolean = false,
    val startupError: String? = null,
    val readingSaveError: String? = null,
    val section: AppSection = AppSection.WORKBENCH,
    val settingsDetail: app.noveltts.ui.settings.SettingsDetailPage? = null,
    val navigationBackStack: List<PageDestination> = emptyList(),
    val globalRolesTab: Boolean = false,
    override val text: String = "",
    override val speed: Int = 50,
    override val volume: Int = 50,
    override val pitch: Int = 25,
    override val packSpeedMultiplier: Float = 1f,
    override val onlineServiceSpeedMultiplier: Float = 1f,
    override val builtInRoles: BuiltInRoleSettings = BuiltInRoleSettings(),
    override val globalControlsExpanded: Boolean = false,
    override val systemVoiceId: String = "",
    override val voices: List<VoiceDescriptor> = emptyList(),
    val voiceCatalogLoaded: Boolean = false,
    val voiceSourceKeys: Set<String> = emptySet(),
    val packs: List<VoicePack> = emptyList(),
    override val packProblems: List<String> = emptyList(),
    val pendingPackUpdate: PackUpdatePreview? = null,
    override val firstSegmentEnabled: Boolean = false,
    override val firstSegmentReady: Boolean = false,
    override val engineHealth: Map<String, app.noveltts.engine.EngineHealthResult> = emptyMap(),
    val voiceOverrides: Map<String, app.noveltts.data.voicepack.VoiceOverride> = emptyMap(),
    val voiceOverridesError: String? = null,
    val recoveryWarning: String? = null,
    override val roles: List<RoleRule> = emptyList(),
    override val replacements: List<ReplacementRule> = emptyList(),
    override val readingProfiles: List<ReadingProfile> = emptyList(),
    override val bookLibrary: BookLibrary = BookLibrary(),
    override val booksLoadError: String? = null,
    override val bookBusy: Boolean = false,
    val bookOperationId: String = "",
    val bookOperationError: String? = null,
    override val profilesLoadError: String? = null,
    override val activeProfileId: String = "",
    override val recoveryCandidates: List<RuleRecoveryCandidate> = emptyList(),
    val roleGroups: List<RuleGroup> = listOf(RuleGroup.DEFAULT),
    val replacementGroups: List<RuleGroup> = listOf(RuleGroup.DEFAULT),
    /** 角色规则文件读取失败的原因；非空时禁止保存角色规则，避免覆盖待恢复的文件。 */
    override val rolesLoadError: String? = null,
    override val replacementsLoadError: String? = null,
    override val preview: List<PreviewSegment> = emptyList(),
    override val pipelineIssues: List<PipelineIssue> = emptyList(),
    override val previewBusy: Boolean = false,
    override val previewError: String? = null,
    override val keepAwake: Boolean = false,
    override val punctuationFilter: Boolean = true,
    /** 没写是谁说的对话怎么读。 */
    override val unattributedPolicy: UnattributedPolicy = UnattributedPolicy.DEFAULT,
    override val licenseConfigured: Boolean = false,
    override val licenseMask: String = "",
    override val edgeEndpoint: String = SettingsStore.DEFAULT_EDGE_ENDPOINT,
    val compatibilityProxy: Boolean = false,
    /** 外观：白天 / 夜间 / 跟随系统；见 [ThemeMode]。 */
    override val themeMode: ThemeMode = ThemeMode.DEFAULT,
    override val themeColor: app.noveltts.data.settings.ThemeColor = app.noveltts.data.settings.ThemeColor.DEFAULT,
    val localTtsEnginePackage: String = "",
    override val maxRetryCount: Int = SettingsStore.DEFAULT_MAX_RETRY_COUNT,
    override val requestTimeoutSec: Int = SettingsStore.DEFAULT_REQUEST_TIMEOUT_SEC,
    override val maxSegmentChars: Int = SettingsStore.DEFAULT_MAX_SEGMENT_CHARS,
    override val silenceBetweenSegmentsMs: Int = SettingsStore.DEFAULT_SILENCE_MS,
    override val cacheEnabled: Boolean = SettingsStore.DEFAULT_CACHE_ENABLED,
    override val cacheMaxMb: Int = SettingsStore.DEFAULT_CACHE_MAX_MB,
    override val bgmEnabled: Boolean = SettingsStore.DEFAULT_BGM_ENABLED,
    override val bgmVolume: Int = SettingsStore.DEFAULT_BGM_VOLUME,
    override val bgmLoop: Boolean = SettingsStore.DEFAULT_BGM_LOOP,
    override val bgmDuck: Boolean = SettingsStore.DEFAULT_BGM_DUCK,
    override val bgmUri: String = "",
    override val forwardEnabled: Boolean = SettingsStore.DEFAULT_FORWARD_ENABLED,
    override val forwardPort: Int = SettingsStore.DEFAULT_FORWARD_PORT,
    override val forwardBind: String = SettingsStore.DEFAULT_FORWARD_BIND,
    override val forwardToken: String = "",
    /** HTTP 转发服务是否真的在监听；由 [MainViewModel.refreshForwardServer] 刷新。 */
    override val forwardRunning: Boolean = false,
    override val forwardApplying: Boolean = false,
    override val forwardError: String? = null,
    override val forwardActiveRequests: Int = 0,
    override val forwardQueuedRequests: Int = 0,
    override val cacheHits: Long = 0,
    override val cacheMisses: Long = 0,
    /** 缓存目录里 *.mp3 / audiocache 下 *.pcm / *.tmp 的占用，由 [MainViewModel.refreshCacheUsage] 刷新。 */
    override val cacheBytes: Long = 0L,
    override val cacheFileCount: Int = 0,
    override val isSpeaking: Boolean = false,
    override val isPreview: Boolean = false,
    override val previewVoiceId: String? = null,
    override val isPaused: Boolean = false,
    override val completedSegments: Int = 0,
    override val playbackVoiceName: String = "",
    override val playbackIsDialogue: Boolean = false,
    override val playbackFallbackReason: String? = null,
    val playbackError: Boolean = false,
    /** 正在朗读的分段下标（从 0 开始）；-1 表示尚未开始。 */
    override val currentSegmentIndex: Int = -1,
    override val totalSegments: Int = 0,
    /** 单段试听中的分段下标；整篇朗读时为 null。 */
    override val playingSegmentIndex: Int? = null,
    override val statusMessage: String = "导入语音包后即可在系统 TTS 中选择 NovelTTS 音色。",
    val catalog: List<CatalogEntry> = emptyList(),
    val catalogUrl: String = "",
    val packBusyId: String? = null,
    val packProgress: Int = -1,
    val packStatus: String? = null,
) : WorkbenchUiState, SettingsUiState {
    val narratorVoiceId: String get() = builtInRoles.narrator.voiceId
    val dialogueVoiceId: String get() = builtInRoles.dialogue.voiceId
    override val usableVoices: List<VoiceDescriptor> get() = voices.filter { it.usable }
    val isImportingPack: Boolean get() = packBusyId == PACK_BUSY_IMPORT
    val roleSet: RuleSet<RoleRule> get() = RuleSet(roleGroups, roles)
    val replacementSet: RuleSet<ReplacementRule> get() = RuleSet(replacementGroups, replacements)
}

