package app.noveltts.ui

import app.noveltts.data.config.ReadingProfile
import app.noveltts.data.config.RuleRecoveryCandidate
import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.settings.ThemeColor
import app.noveltts.data.update.UpdateCheckResult
import app.noveltts.data.voicepack.CatalogEntry
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoiceOverride
import app.noveltts.data.voicepack.VoicePack
import app.noveltts.domain.AttributionKind
import app.noveltts.domain.BookLibrary
import app.noveltts.domain.BuiltInRoleSettings
import app.noveltts.domain.GenderHintMatch
import app.noveltts.domain.GenderHintMatchMode
import app.noveltts.domain.GenderHintRule
import app.noveltts.domain.GenderHintSet
import app.noveltts.domain.PipelineIssue
import app.noveltts.domain.PipelineSegment
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleGroup
import app.noveltts.domain.RuleSet
import app.noveltts.domain.UnattributedPolicy
import app.noveltts.domain.VoiceId
import app.noveltts.domain.VoicePreference
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.EngineHealthResult
import app.noveltts.engine.LogVerbosity
import app.noveltts.forward.ForwardConfig
import app.noveltts.ui.settings.SettingsDetailPage
import app.noveltts.ui.theme.ThemeMode

enum class AppSection(val label: String) {
    WORKBENCH("朗读"),
    PACKS("语音包"),
    ONLINE_SERVICES("在线服务"),
    BOOKS("角色"),
    REPLACEMENTS("替换"),
    SETTINGS("设置"),
}

enum class RolesSubTab(val label: String) {
    BOOK("配音规则"),
    GLOBAL("全局角色"),
    REPLACEMENTS("替换规则"),
}

enum class RoleDetailPage(val label: String) {
    VOICE_POOL("声音池"),
    IGNORED_NAMES("忽略池"),
    ADVANCED_RECOGNITION("高级识别规则"),
    SPEAKER_CUES("说话人识别词表"),
    SPEAKER_CUE_EDITOR("编辑识别词表"),
    GENDER_HINT_EDITOR("性别提示规则"),
}

data class GenderHintEditorDraft(
    val original: GenderHintRule? = null,
    val id: String = original?.id ?: java.util.UUID.randomUUID().toString(),
    val name: String = original?.name.orEmpty(),
    val pattern: String = original?.pattern.orEmpty(),
    val preference: VoicePreference = original?.preference ?: VoicePreference.FEMALE,
    val matchMode: GenderHintMatchMode = original?.matchMode ?: GenderHintMatchMode.CONTAINS,
    val enabled: Boolean = original?.enabled ?: true,
    val sortIndex: Int = original?.sortIndex ?: 0,
    val saving: Boolean = false,
) {
    val isNew: Boolean get() = original == null
    fun toRule(): GenderHintRule = GenderHintRule(
        id = id,
        name = name.trim(),
        pattern = pattern.trim(),
        preference = preference,
        matchMode = matchMode,
        enabled = enabled,
        sortIndex = sortIndex,
    )
    val dirty: Boolean
        get() = if (original == null) {
            name.isNotBlank() || pattern.isNotBlank() || preference != VoicePreference.FEMALE ||
                matchMode != GenderHintMatchMode.CONTAINS || !enabled
        } else {
            toRule() != original
        }
}

data class CueEditorDraft(
    val profileId: String = "",
    val originalName: String = "",
    val originalWords: app.noveltts.domain.CueWords = app.noveltts.domain.CueWords.DEFAULT,
    val name: String = "",
    val words: app.noveltts.domain.CueWords = app.noveltts.domain.CueWords.DEFAULT,
    val error: String? = null,
) {
    val isNew: Boolean get() = profileId.isEmpty()
    val dirty: Boolean
        get() = if (isNew) {
            name.isNotBlank() || !words.isDefault
        } else {
            name != originalName || words != originalWords
        }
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
            fun belongsToPack(voiceId: String) = VoiceId.belongsToPack(voiceId, previous.id)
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

internal fun speakerExplanation(segment: PipelineSegment): String {
    val attribution = segment.attribution
    val evidence = attribution?.evidence.orEmpty()
    return when (attribution?.kind) {
        AttributionKind.LEAD_IN, AttributionKind.NEARBY -> "前文「$evidence」"
        AttributionKind.TRAILING -> "后文「$evidence」"
        AttributionKind.CONTINUED -> "没写是谁，沿用上一句的说话人"
        AttributionKind.LEGACY_RULE -> "命中角色规则「${segment.roleName}」"
        AttributionKind.UNKNOWN -> "没写是谁，使用默认对话音色"
        null -> when {
            segment.roleName != null -> "命中角色规则「${segment.roleName}」"
            segment.isDialogue -> "未命中角色，使用默认对话音色"
            else -> "使用旁白音色"
        }
    }
}

/** Kept in the ViewModel only. An incomplete port must never block stopping the listener. */
data class ForwardDraft(val portText: String, val bind: String, val token: String) {
    fun config(running: Boolean) = ForwardConfig(running, bind, portText.toIntOrNull() ?: 0, token.trim())
}

data class MainUiState(
    val startupLoading: Boolean = false,
    val startupError: String? = null,
    val readingSaveError: String? = null,
    val section: AppSection = AppSection.WORKBENCH,
    val settingsDetail: SettingsDetailPage? = null,
    val navigationBackStack: List<PageDestination> = emptyList(),
    val rolesTab: RolesSubTab = RolesSubTab.BOOK,
    val roleDetail: RoleDetailPage? = null,
    val onlineEditor: OnlineEditor? = null,
    val voiceSourceDetailKey: String? = null,
    val voiceCheckFilter: String? = null,
    val managedSoundSource: String? = null,
    val text: String = "",
    val speed: Int = 50,
    val volume: Int = 50,
    val pitch: Int = 25,
    val packSpeedMultiplier: Float = 1f,
    val onlineServiceSpeedMultiplier: Float = 1f,
    val builtInRoles: BuiltInRoleSettings = BuiltInRoleSettings(),
    val globalControlsExpanded: Boolean = false,
    val systemVoiceId: String = "",
    val voices: List<VoiceDescriptor> = emptyList(),
    val voiceCatalogLoaded: Boolean = false,
    val voiceSourceKeys: Set<String> = emptySet(),
    val packs: List<VoicePack> = emptyList(),
    val packProblems: List<String> = emptyList(),
    val pendingPackUpdate: PackUpdatePreview? = null,
    val engineHealth: Map<String, EngineHealthResult> = emptyMap(),
    val voiceOverrides: Map<String, VoiceOverride> = emptyMap(),
    val voiceOverridesError: String? = null,
    val recoveryWarning: String? = null,
    val roles: List<RoleRule> = emptyList(),
    val replacements: List<ReplacementRule> = emptyList(),
    val readingProfiles: List<ReadingProfile> = emptyList(),
    val bookLibrary: BookLibrary = BookLibrary(),
    val booksLoadError: String? = null,
    val bookBusy: Boolean = false,
    val bookOperationError: String? = null,
    val advancedRecognitionTab: Int = 0,
    val cueEditorDraft: CueEditorDraft? = null,
    val genderHintEditorDraft: GenderHintEditorDraft? = null,
    val profilesLoadError: String? = null,
    val activeProfileId: String = "",
    val recoveryCandidates: List<RuleRecoveryCandidate> = emptyList(),
    val roleGroups: List<RuleGroup> = listOf(RuleGroup.DEFAULT),
    val replacementGroups: List<RuleGroup> = listOf(RuleGroup.DEFAULT),
    val rolesLoadError: String? = null,
    val replacementsLoadError: String? = null,
    val genderHints: GenderHintSet = GenderHintSet(),
    val genderHintsLoadError: String? = null,
    val bookCharacterHints: Map<String, GenderHintMatch> = emptyMap(),
    val globalRoleHints: Map<String, GenderHintMatch> = emptyMap(),
    val preview: List<PreviewSegment> = emptyList(),
    val pipelineIssues: List<PipelineIssue> = emptyList(),
    val previewBusy: Boolean = false,
    val previewError: String? = null,
    val keepAwake: Boolean = false,
    val punctuationFilter: Boolean = true,
    val unattributedPolicy: UnattributedPolicy = UnattributedPolicy.DEFAULT,
    val licenseConfigured: Boolean = false,
    val licenseMask: String = "",
    val edgeEndpoint: String = SettingsStore.DEFAULT_EDGE_ENDPOINT,
    val themeMode: ThemeMode = ThemeMode.DEFAULT,
    val themeColor: ThemeColor = ThemeColor.DEFAULT,
    val pureBlackDark: Boolean = SettingsStore.DEFAULT_PURE_BLACK_DARK,
    val maxRetryCount: Int = SettingsStore.DEFAULT_MAX_RETRY_COUNT,
    val requestTimeoutSec: Int = SettingsStore.DEFAULT_REQUEST_TIMEOUT_SEC,
    val maxSegmentChars: Int = SettingsStore.DEFAULT_MAX_SEGMENT_CHARS,
    val silenceBetweenSegmentsMs: Int = SettingsStore.DEFAULT_SILENCE_MS,
    val cacheEnabled: Boolean = SettingsStore.DEFAULT_CACHE_ENABLED,
    val cacheMaxMb: Int = SettingsStore.DEFAULT_CACHE_MAX_MB,
    val logVerbosity: LogVerbosity = LogVerbosity.DEFAULT,
    val logDiskMiB: Int = DiagnosticsLog.DEFAULT_DISK_MIB,
    val bgmEnabled: Boolean = SettingsStore.DEFAULT_BGM_ENABLED,
    val bgmStopWithForward: Boolean = SettingsStore.DEFAULT_BGM_STOP_WITH_FORWARD,
    val bgmRememberPosition: Boolean = SettingsStore.DEFAULT_BGM_REMEMBER_POSITION,
    val bgmVolume: Int = SettingsStore.DEFAULT_BGM_VOLUME,
    val bgmPlayMode: app.noveltts.data.config.BgmPlayMode = app.noveltts.data.config.BgmPlayMode.DEFAULT,
    val bgmTracks: List<app.noveltts.data.config.BgmTrack> = emptyList(),
    val bgmFolders: List<app.noveltts.data.config.BgmFolder> = emptyList(),
    val bgmMissingPermissionUris: Set<String> = emptySet(),
    val bgmPlayback: app.noveltts.audio.BgmPlaybackState = app.noveltts.audio.BgmPlaybackState(),
    val chapterSfxEnabled: Boolean = SettingsStore.DEFAULT_CHAPTER_SFX_ENABLED,
    val chapterSfxPreset: app.noveltts.audio.ChapterSfxPreset = app.noveltts.audio.ChapterSfxPreset.DEFAULT,
    val chapterSfxVolume: Int = SettingsStore.DEFAULT_CHAPTER_SFX_VOLUME,
    val chapterSfxHasCustom: Boolean = false,
    val forwardEnabled: Boolean = SettingsStore.DEFAULT_FORWARD_ENABLED,
    val forwardFreezeGuard: Boolean = SettingsStore.DEFAULT_FORWARD_FREEZE_GUARD,
    val forwardPort: Int = SettingsStore.DEFAULT_FORWARD_PORT,
    val forwardBind: String = SettingsStore.DEFAULT_FORWARD_BIND,
    val forwardToken: String = "",
    val forwardDraft: ForwardDraft? = null,
    val forwardRunning: Boolean = false,
    val forwardApplying: Boolean = false,
    val forwardError: String? = null,
    val forwardActiveRequests: Int = 0,
    val forwardQueuedRequests: Int = 0,
    val cacheHits: Long = 0,
    val cacheMisses: Long = 0,
    val cacheBytes: Long = 0L,
    val cacheFileCount: Int = 0,
    val isSpeaking: Boolean = false,
    val isPreview: Boolean = false,
    val previewVoiceId: String? = null,
    val isPaused: Boolean = false,
    val completedSegments: Int = 0,
    val playbackVoiceName: String = "",
    val playbackIsDialogue: Boolean = false,
    val playbackFallbackReason: String? = null,
    val playbackError: Boolean = false,
    val currentSegmentIndex: Int = -1,
    val totalSegments: Int = 0,
    val playingSegmentIndex: Int? = null,
    val statusMessage: String = "选择音色并输入文本，即可开始多角色朗读。",
    val catalog: List<CatalogEntry> = emptyList(),
    val catalogUrl: String = "",
    val packBusyId: String? = null,
    val packProgress: Int = -1,
    val packStatus: String? = null,
    val lastPackImport: PackImportResult? = null,
    val appVersion: String = "",
    val updateChecking: Boolean = false,
    val updateResult: UpdateCheckResult? = null,
    val updateCheckedAt: String = "",
) {
    val savedForward: ForwardDraft get() = ForwardDraft(forwardPort.toString(), forwardBind, forwardToken)
    fun forwardToggle(enable: Boolean): ForwardConfig {
        val saved = savedForward.config(enable)
        return if (enable && saved.token.isBlank()) saved.copy(token = java.util.UUID.randomUUID().toString()) else saved
    }
    val globalRolesTab: Boolean get() = rolesTab == RolesSubTab.GLOBAL
    val narratorVoiceId: String get() = builtInRoles.narrator.voiceId
    val dialogueVoiceId: String get() = builtInRoles.dialogue.voiceId
    val usableVoices: List<VoiceDescriptor> get() = voices.filter { it.usable }
    val isImportingPack: Boolean get() = packBusyId == PACK_BUSY_IMPORT
    val roleSet: RuleSet<RoleRule> get() = RuleSet(roleGroups, roles)
    val replacementSet: RuleSet<ReplacementRule> get() = RuleSet(replacementGroups, replacements)
}
