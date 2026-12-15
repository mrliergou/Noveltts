package app.noveltts.ui

import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.domain.BuiltInRoleSettings
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleGroup
import app.noveltts.domain.RuleSet
import app.noveltts.domain.UnattributedPolicy

data class ReadingRequest(
    val text: String = "",
    val speed: Int = 50,
    val pitch: Int = 25,
    val volume: Int = 50,
    val builtInRoles: BuiltInRoleSettings = BuiltInRoleSettings(),
    val roles: List<RoleRule> = emptyList(),
    val replacements: List<ReplacementRule> = emptyList(),
    val roleGroups: List<RuleGroup> = listOf(RuleGroup.DEFAULT),
    val replacementGroups: List<RuleGroup> = listOf(RuleGroup.DEFAULT),
    val voices: List<VoiceDescriptor> = emptyList(),
    val book: app.noveltts.domain.BookRoleProfile? = null,
    val cues: app.noveltts.domain.CueProfile? = null,
    val booksLoadError: String? = null,
    val punctuationFilter: Boolean = true,
    val unattributedPolicy: UnattributedPolicy = UnattributedPolicy.DEFAULT,
    val maxSegmentChars: Int = SettingsStore.DEFAULT_MAX_SEGMENT_CHARS,
    val edgeEndpoint: String = SettingsStore.DEFAULT_EDGE_ENDPOINT,
    val requestTimeoutSec: Int = SettingsStore.DEFAULT_REQUEST_TIMEOUT_SEC,
    val maxRetryCount: Int = SettingsStore.DEFAULT_MAX_RETRY_COUNT,
    val silenceBetweenSegmentsMs: Int = SettingsStore.DEFAULT_SILENCE_MS,
    val cacheEnabled: Boolean = SettingsStore.DEFAULT_CACHE_ENABLED,
    val cacheMaxMb: Int = SettingsStore.DEFAULT_CACHE_MAX_MB,
    val bgmEnabled: Boolean = SettingsStore.DEFAULT_BGM_ENABLED,
    val bgmVolume: Int = SettingsStore.DEFAULT_BGM_VOLUME,
    val bgmPlayMode: app.noveltts.data.config.BgmPlayMode = app.noveltts.data.config.BgmPlayMode.DEFAULT,
) {
    fun buildPlan() = app.noveltts.domain.SynthesisPlanBuilder.build(
        text = text.also { check(booksLoadError == null) { booksLoadError.orEmpty() } },
        builtInRoles = builtInRoles, roles = roleSet, replacements = replacementSet,
        filterPurePunctuation = punctuationFilter, voices = voices, maxSegmentChars = maxSegmentChars,
        unattributedPolicy = unattributedPolicy, book = book,
        cueWords = cues?.words ?: app.noveltts.domain.CueWords.DEFAULT,
    )
    val narratorVoiceId: String get() = builtInRoles.narrator.voiceId
    val dialogueVoiceId: String get() = builtInRoles.dialogue.voiceId
    val usableVoices: List<VoiceDescriptor> get() = voices.filter { it.usable }
    val roleSet: RuleSet<RoleRule> get() = RuleSet(roleGroups, roles)
    val replacementSet: RuleSet<ReplacementRule> get() = RuleSet(replacementGroups, replacements)
}

internal fun MainUiState.readingRequest() = ReadingRequest(
    text = text,
    speed = speed,
    pitch = pitch,
    volume = volume,
    builtInRoles = builtInRoles,
    roles = roles,
    replacements = replacements,
    roleGroups = roleGroups,
    replacementGroups = replacementGroups,
    voices = voices,
    book = bookLibrary.activeBook,
    cues = bookLibrary.cues?.active,
    booksLoadError = booksLoadError,
    punctuationFilter = punctuationFilter,
    unattributedPolicy = unattributedPolicy,
    maxSegmentChars = maxSegmentChars,
    edgeEndpoint = edgeEndpoint,
    requestTimeoutSec = requestTimeoutSec,
    maxRetryCount = maxRetryCount,
    silenceBetweenSegmentsMs = silenceBetweenSegmentsMs,
    cacheEnabled = cacheEnabled,
    cacheMaxMb = cacheMaxMb,
    bgmEnabled = bgmEnabled,
    bgmVolume = bgmVolume,
    bgmPlayMode = bgmPlayMode,
)
