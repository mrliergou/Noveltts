package app.noveltts.ui

import app.noveltts.data.config.ReadingProfile
import app.noveltts.domain.BookLibrary
import app.noveltts.data.config.RuleRecoveryCandidate
import app.noveltts.ui.theme.ThemeMode
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.domain.BuiltInRoleSettings
import app.noveltts.domain.PipelineIssue
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.RoleRule
import app.noveltts.domain.UnattributedPolicy

/** Read-only workbench contract; the root snapshot remains the single source. */
interface WorkbenchUiState {
    val roles: List<RoleRule>
    val builtInRoles: BuiltInRoleSettings
    val voices: List<VoiceDescriptor>
    val previewVoiceId: String?
    val rolesLoadError: String?
    val statusMessage: String
    val previewError: String?
    val speed: Int
    val pitch: Int
    val volume: Int
    val replacements: List<ReplacementRule>
    val text: String
    val bookLibrary: BookLibrary
    val preview: List<PreviewSegment>
    val previewBusy: Boolean
    val globalControlsExpanded: Boolean
    val packSpeedMultiplier: Float
    val onlineServiceSpeedMultiplier: Float
    val booksLoadError: String?
    val bookBusy: Boolean
    val isSpeaking: Boolean
    val isPaused: Boolean
    val totalSegments: Int
    val playingSegmentIndex: Int?
    val pipelineIssues: List<PipelineIssue>
    val currentSegmentIndex: Int
    val completedSegments: Int
    val playbackIsDialogue: Boolean
    val playbackVoiceName: String
    val isPreview: Boolean
    val playbackFallbackReason: String?
}

/** Read-only settings contract; the root snapshot remains the single source. */
interface SettingsUiState {
    val recoveryCandidates: List<RuleRecoveryCandidate>
    val cacheBytes: Long
    val cacheFileCount: Int
    val cacheHits: Long
    val cacheMisses: Long
    val rolesLoadError: String?
    val replacementsLoadError: String?
    val profilesLoadError: String?
    val booksLoadError: String?
    val packProblems: List<String>
    val usableVoices: List<VoiceDescriptor>
    val bookLibrary: BookLibrary
    val readingProfiles: List<ReadingProfile>
    val activeProfileId: String
    val previewVoiceId: String?
    val statusMessage: String
    val previewError: String?
    val themeMode: ThemeMode
    val themeColor: app.noveltts.data.settings.ThemeColor
    val voices: List<VoiceDescriptor>
    val systemVoiceId: String
    val punctuationFilter: Boolean
    val silenceBetweenSegmentsMs: Int
    val maxRetryCount: Int
    val requestTimeoutSec: Int
    val maxSegmentChars: Int
    val bgmEnabled: Boolean
    val bgmUri: String
    val isSpeaking: Boolean
    val bgmVolume: Int
    val bgmLoop: Boolean
    val bgmDuck: Boolean
    val forwardEnabled: Boolean
    val forwardRunning: Boolean
    val forwardBind: String
    val forwardPort: Int
    val licenseConfigured: Boolean
    val keepAwake: Boolean
    val firstSegmentEnabled: Boolean
    val firstSegmentReady: Boolean
    val unattributedPolicy: UnattributedPolicy
    val cacheEnabled: Boolean
    val cacheMaxMb: Int
    val engineHealth: Map<String, app.noveltts.engine.EngineHealthResult>
    val edgeEndpoint: String
    val forwardToken: String
    val forwardApplying: Boolean
    val forwardActiveRequests: Int
    val forwardQueuedRequests: Int
    val forwardError: String?
    val licenseMask: String
}

