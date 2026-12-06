package app.noveltts.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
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

/** An atomic projection of the root state; it stores no second mutable snapshot. */
internal class UiStateAccess<T>(private val read: () -> T, private val change: ((T) -> T) -> Unit) {
    val value: T get() = read()
    fun update(transform: (T) -> T) = change(transform)
}

data class RulesUiState(
    val roles: List<RoleRule> = emptyList(),
    val replacements: List<ReplacementRule> = emptyList(),
    val roleGroups: List<RuleGroup> = listOf(RuleGroup.DEFAULT),
    val replacementGroups: List<RuleGroup> = listOf(RuleGroup.DEFAULT),
    val rolesLoadError: String? = null,
    val replacementsLoadError: String? = null,
    val voices: List<VoiceDescriptor> = emptyList(),
    val builtInRoles: BuiltInRoleSettings = BuiltInRoleSettings(),
    val unattributedPolicy: UnattributedPolicy = UnattributedPolicy.DEFAULT,
    val statusMessage: String = "导入语音包后即可在系统 TTS 中选择 NovelTTS 音色。",
    val bookLibrary: BookLibrary = BookLibrary(),
) {
    val narratorVoiceId: String get() = builtInRoles.narrator.voiceId
    val dialogueVoiceId: String get() = builtInRoles.dialogue.voiceId
    val usableVoices: List<VoiceDescriptor> get() = voices.filter { it.usable }
    val roleSet: RuleSet<RoleRule> get() = RuleSet(roleGroups, roles)
    val replacementSet: RuleSet<ReplacementRule> get() = RuleSet(replacementGroups, replacements)
}

fun MainUiState.toRulesUiState() = RulesUiState(
    roles = roles,
    replacements = replacements,
    roleGroups = roleGroups,
    replacementGroups = replacementGroups,
    rolesLoadError = rolesLoadError,
    replacementsLoadError = replacementsLoadError,
    voices = voices,
    builtInRoles = builtInRoles,
    unattributedPolicy = unattributedPolicy,
    statusMessage = statusMessage,
    bookLibrary = bookLibrary,
)

internal fun MutableStateFlow<MainUiState>.rulesUiState() = UiStateAccess(
    read = { value.toRulesUiState() },
    change = { transform -> update { current ->
        val next = transform(current.toRulesUiState())
        current.copy(
            roles = next.roles,
            replacements = next.replacements,
            roleGroups = next.roleGroups,
            replacementGroups = next.replacementGroups,
            rolesLoadError = next.rolesLoadError,
            replacementsLoadError = next.replacementsLoadError,
            voices = next.voices,
            builtInRoles = next.builtInRoles,
            unattributedPolicy = next.unattributedPolicy,
            statusMessage = next.statusMessage,
            bookLibrary = next.bookLibrary,
        )
    } },
)

data class BooksUiState(
    val isPreview: Boolean = false,
    val previewError: String? = null,
    val previewVoiceId: String? = null,
    val builtInRoles: BuiltInRoleSettings = BuiltInRoleSettings(),
    val bookLibrary: BookLibrary = BookLibrary(),
    val booksLoadError: String? = null,
    val bookBusy: Boolean = false,
    val bookOperationId: String = "",
    val bookOperationError: String? = null,
    val globalRolesTab: Boolean = false,
    val rolesLoadError: String? = null,
    val statusMessage: String = "导入语音包后即可在系统 TTS 中选择 NovelTTS 音色。",
    val voices: List<VoiceDescriptor> = emptyList(),
    val roles: List<RoleRule> = emptyList(),
) {
    val usableVoices: List<VoiceDescriptor> get() = voices.filter { it.usable }
}

fun MainUiState.toBooksUiState() = BooksUiState(
    isPreview = isPreview,
    previewError = previewError,
    previewVoiceId = previewVoiceId,
    builtInRoles = builtInRoles,
    bookLibrary = bookLibrary,
    booksLoadError = booksLoadError,
    bookBusy = bookBusy,
    bookOperationId = bookOperationId,
    bookOperationError = bookOperationError,
    globalRolesTab = globalRolesTab,
    rolesLoadError = rolesLoadError,
    statusMessage = statusMessage,
    voices = voices,
    roles = roles,
)

internal fun MutableStateFlow<MainUiState>.booksUiState() = UiStateAccess(
    read = { value.toBooksUiState() },
    change = { transform -> update { current ->
        val next = transform(current.toBooksUiState())
        current.copy(
            bookLibrary = next.bookLibrary,
            booksLoadError = next.booksLoadError,
            bookBusy = next.bookBusy,
            bookOperationId = next.bookOperationId,
            bookOperationError = next.bookOperationError,
            globalRolesTab = next.globalRolesTab,
            rolesLoadError = next.rolesLoadError,
            statusMessage = next.statusMessage,
            voices = next.voices,
            roles = next.roles,
        )
    } },
)

data class PacksUiState(
    val statusMessage: String = "导入语音包后即可在系统 TTS 中选择 NovelTTS 音色。",
    val previewError: String? = null,
    val previewVoiceId: String? = null,
    val isPreview: Boolean = false,
    val packs: List<VoicePack> = emptyList(),
    val packProblems: List<String> = emptyList(),
    val pendingPackUpdate: PackUpdatePreview? = null,
    val catalog: List<CatalogEntry> = emptyList(),
    val catalogUrl: String = "",
    val packBusyId: String? = null,
    val packProgress: Int = -1,
    val packStatus: String? = null,
    val voices: List<VoiceDescriptor> = emptyList(),
    val voiceOverrides: Map<String, app.noveltts.data.voicepack.VoiceOverride> = emptyMap(),
    val voiceOverridesError: String? = null,
    val engineHealth: Map<String, app.noveltts.engine.EngineHealthResult> = emptyMap(),
) {
    val usableVoices: List<VoiceDescriptor> get() = voices.filter { it.usable }
    val isImportingPack: Boolean get() = packBusyId == PACK_BUSY_IMPORT
}

fun MainUiState.toPacksUiState() = PacksUiState(
    statusMessage = statusMessage,
    previewError = previewError,
    previewVoiceId = previewVoiceId,
    isPreview = isPreview,
    packs = packs,
    packProblems = packProblems,
    pendingPackUpdate = pendingPackUpdate,
    catalog = catalog,
    catalogUrl = catalogUrl,
    packBusyId = packBusyId,
    packProgress = packProgress,
    packStatus = packStatus,
    voices = voices,
    voiceOverrides = voiceOverrides,
    voiceOverridesError = voiceOverridesError,
    engineHealth = engineHealth,
)

internal fun MutableStateFlow<MainUiState>.packsUiState() = UiStateAccess(
    read = { value.toPacksUiState() },
    change = { transform -> update { current ->
        val next = transform(current.toPacksUiState())
        current.copy(
            packs = next.packs,
            packProblems = next.packProblems,
            pendingPackUpdate = next.pendingPackUpdate,
            catalog = next.catalog,
            catalogUrl = next.catalogUrl,
            packBusyId = next.packBusyId,
            packProgress = next.packProgress,
            packStatus = next.packStatus,
            voices = next.voices,
            voiceOverrides = next.voiceOverrides,
            voiceOverridesError = next.voiceOverridesError,
            engineHealth = next.engineHealth,
        )
    } },
)

data class DataUiState(
    val roles: List<RoleRule> = emptyList(),
    val replacements: List<ReplacementRule> = emptyList(),
    val roleGroups: List<RuleGroup> = listOf(RuleGroup.DEFAULT),
    val replacementGroups: List<RuleGroup> = listOf(RuleGroup.DEFAULT),
    val rolesLoadError: String? = null,
    val replacementsLoadError: String? = null,
    val readingProfiles: List<ReadingProfile> = emptyList(),
    val profilesLoadError: String? = null,
    val bookLibrary: BookLibrary = BookLibrary(),
    val activeProfileId: String = "",
    val voices: List<VoiceDescriptor> = emptyList(),
    val builtInRoles: BuiltInRoleSettings = BuiltInRoleSettings(),
    val systemVoiceId: String = "",
    val speed: Int = 50,
    val pitch: Int = 25,
    val volume: Int = 50,
    val punctuationFilter: Boolean = true,
    val silenceBetweenSegmentsMs: Int = SettingsStore.DEFAULT_SILENCE_MS,
    val maxSegmentChars: Int = SettingsStore.DEFAULT_MAX_SEGMENT_CHARS,
    val themeMode: ThemeMode = ThemeMode.DEFAULT,
    val themeColor: app.noveltts.data.settings.ThemeColor = app.noveltts.data.settings.ThemeColor.DEFAULT,
    val recoveryCandidates: List<RuleRecoveryCandidate> = emptyList(),
    val statusMessage: String = "导入语音包后即可在系统 TTS 中选择 NovelTTS 音色。",
    val isSpeaking: Boolean = false,
) {
    val narratorVoiceId: String get() = builtInRoles.narrator.voiceId
    val dialogueVoiceId: String get() = builtInRoles.dialogue.voiceId
    val usableVoices: List<VoiceDescriptor> get() = voices.filter { it.usable }
    val roleSet: RuleSet<RoleRule> get() = RuleSet(roleGroups, roles)
    val replacementSet: RuleSet<ReplacementRule> get() = RuleSet(replacementGroups, replacements)
}

fun MainUiState.toDataUiState() = DataUiState(
    roles = roles,
    replacements = replacements,
    roleGroups = roleGroups,
    replacementGroups = replacementGroups,
    rolesLoadError = rolesLoadError,
    replacementsLoadError = replacementsLoadError,
    readingProfiles = readingProfiles,
    profilesLoadError = profilesLoadError,
    bookLibrary = bookLibrary,
    activeProfileId = activeProfileId,
    voices = voices,
    builtInRoles = builtInRoles,
    systemVoiceId = systemVoiceId,
    speed = speed,
    pitch = pitch,
    volume = volume,
    punctuationFilter = punctuationFilter,
    silenceBetweenSegmentsMs = silenceBetweenSegmentsMs,
    maxSegmentChars = maxSegmentChars,
    themeMode = themeMode,
    themeColor = themeColor,
    recoveryCandidates = recoveryCandidates,
    statusMessage = statusMessage,
    isSpeaking = isSpeaking,
)

internal fun MutableStateFlow<MainUiState>.dataUiState() = UiStateAccess(
    read = { value.toDataUiState() },
    change = { transform -> update { current ->
        val next = transform(current.toDataUiState())
        current.copy(
            roles = next.roles,
            replacements = next.replacements,
            roleGroups = next.roleGroups,
            replacementGroups = next.replacementGroups,
            rolesLoadError = next.rolesLoadError,
            replacementsLoadError = next.replacementsLoadError,
            readingProfiles = next.readingProfiles,
            profilesLoadError = next.profilesLoadError,
            bookLibrary = next.bookLibrary,
            activeProfileId = next.activeProfileId,
            voices = next.voices,
            builtInRoles = next.builtInRoles,
            systemVoiceId = next.systemVoiceId,
            speed = next.speed,
            pitch = next.pitch,
            volume = next.volume,
            punctuationFilter = next.punctuationFilter,
            silenceBetweenSegmentsMs = next.silenceBetweenSegmentsMs,
            maxSegmentChars = next.maxSegmentChars,
            themeMode = next.themeMode,
            themeColor = next.themeColor,
            recoveryCandidates = next.recoveryCandidates,
            statusMessage = next.statusMessage,
            isSpeaking = next.isSpeaking,
        )
    } },
)

data class CacheUiState(
    val cacheHits: Long = 0,
    val cacheMisses: Long = 0,
    val cacheBytes: Long = 0L,
    val cacheFileCount: Int = 0,
    val statusMessage: String = "导入语音包后即可在系统 TTS 中选择 NovelTTS 音色。",
) {

}

fun MainUiState.toCacheUiState() = CacheUiState(
    cacheHits = cacheHits,
    cacheMisses = cacheMisses,
    cacheBytes = cacheBytes,
    cacheFileCount = cacheFileCount,
    statusMessage = statusMessage,
)

internal fun MutableStateFlow<MainUiState>.cacheUiState() = UiStateAccess(
    read = { value.toCacheUiState() },
    change = { transform -> update { current ->
        val next = transform(current.toCacheUiState())
        current.copy(
            cacheHits = next.cacheHits,
            cacheMisses = next.cacheMisses,
            cacheBytes = next.cacheBytes,
            cacheFileCount = next.cacheFileCount,
            statusMessage = next.statusMessage,
        )
    } },
)

data class PlaybackUiState(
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
    val readingSaveError: String? = null,
    val statusMessage: String = "导入语音包后即可在系统 TTS 中选择 NovelTTS 音色。",
    val previewError: String? = null,
    val pipelineIssues: List<PipelineIssue> = emptyList(),
    val previewBusy: Boolean = false,
    val voices: List<VoiceDescriptor> = emptyList(),
) {
    val usableVoices: List<VoiceDescriptor> get() = voices.filter { it.usable }
}

fun MainUiState.toPlaybackUiState() = PlaybackUiState(
    isSpeaking = isSpeaking,
    isPreview = isPreview,
    previewVoiceId = previewVoiceId,
    isPaused = isPaused,
    completedSegments = completedSegments,
    playbackVoiceName = playbackVoiceName,
    playbackIsDialogue = playbackIsDialogue,
    playbackFallbackReason = playbackFallbackReason,
    playbackError = playbackError,
    currentSegmentIndex = currentSegmentIndex,
    totalSegments = totalSegments,
    playingSegmentIndex = playingSegmentIndex,
    readingSaveError = readingSaveError,
    statusMessage = statusMessage,
    previewError = previewError,
    pipelineIssues = pipelineIssues,
    previewBusy = previewBusy,
    voices = voices,
)

internal fun MutableStateFlow<MainUiState>.playbackUiState() = UiStateAccess(
    read = { value.toPlaybackUiState() },
    change = { transform -> update { current ->
        val next = transform(current.toPlaybackUiState())
        current.copy(
            isSpeaking = next.isSpeaking,
            isPreview = next.isPreview,
            previewVoiceId = next.previewVoiceId,
            isPaused = next.isPaused,
            completedSegments = next.completedSegments,
            playbackVoiceName = next.playbackVoiceName,
            playbackIsDialogue = next.playbackIsDialogue,
            playbackFallbackReason = next.playbackFallbackReason,
            playbackError = next.playbackError,
            currentSegmentIndex = next.currentSegmentIndex,
            totalSegments = next.totalSegments,
            playingSegmentIndex = next.playingSegmentIndex,
            readingSaveError = next.readingSaveError,
            statusMessage = next.statusMessage,
            previewError = next.previewError,
            pipelineIssues = next.pipelineIssues,
            previewBusy = next.previewBusy,
            voices = next.voices,
        )
    } },
)

