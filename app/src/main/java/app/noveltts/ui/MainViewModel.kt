package app.noveltts.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import app.noveltts.data.config.BookLibraryJson
import app.noveltts.domain.CueProfile
import app.noveltts.domain.CueProfiles
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.noveltts.audio.BgmCoordinator
import app.noveltts.audio.IndependentBgm
import app.noveltts.service.ForwardForegroundService
import app.noveltts.audio.BgmSafHelper
import app.noveltts.data.config.BgmPlayMode
import app.noveltts.data.config.BgmPlaylist
import app.noveltts.data.config.BgmPlaylistRepository
import app.noveltts.data.config.BgmTrack
import app.noveltts.data.backup.BackupRestorePreview
import app.noveltts.data.config.ReadingProfile
import app.noveltts.domain.BookLibrary
import app.noveltts.domain.BookRoleProfile
import app.noveltts.domain.BookCharacter
import app.noveltts.data.config.ReadingProfiles
import app.noveltts.data.config.ProfileSwitchPreview
import app.noveltts.data.config.RuleRecoveryCandidate
import app.noveltts.data.config.RuleEditorDraft
import app.noveltts.data.config.RulesImportPreview
import app.noveltts.data.config.RuleImportStrategy
import app.noveltts.data.config.RulesKind
import app.noveltts.data.config.RulesImportApplyResult
import app.noveltts.data.config.RulesStoreException
import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.update.AppUpdateChecker
import app.noveltts.data.update.CachedReleaseResponse
import app.noveltts.data.update.UpdateCheckCache
import app.noveltts.ui.theme.ThemeMode
import app.noveltts.data.voicepack.CatalogEntry
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoicePack
import app.noveltts.data.voicepack.VoicePackEvents
import app.noveltts.domain.BuiltInRole
import app.noveltts.domain.RolePlaybackSettings
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleGroup
import app.noveltts.domain.RuleSet
import app.noveltts.domain.UnattributedPolicy
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.LogVerbosity
import app.noveltts.service.PlaybackSession
import java.util.concurrent.atomic.AtomicBoolean
import app.noveltts.forward.ForwardConfig
import app.noveltts.forward.ForwardController

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val preferences by app.noveltts.data.config.configurationLazy { app.noveltts.data.settings.AppPreferences.open(application) }
    private val readingPreferences by app.noveltts.data.config.configurationLazy { app.noveltts.data.settings.AppPreferences.open(application, app.noveltts.data.settings.AppPreferences.READING) }
    private val textPreferences by app.noveltts.data.config.configurationLazy { app.noveltts.data.settings.AppPreferences.open(application, app.noveltts.data.settings.AppPreferences.TEXT) }
    private val initialLoad = kotlinx.coroutines.CompletableDeferred<Unit>()
    private var startupJob: Job? = null
    private var baseLoaded = false
    private var loadedVoiceRevision = -1L
    private val textEdited = AtomicBoolean(false)
    private var textSaveJob: Job? = null
    private val dependencies = app.noveltts.runtime.EntryDependencies.create(application)
    private val settings get() = dependencies.settings
    private val packStore get() = dependencies.packs
    private val registry get() = dependencies.registry
    private val voiceOverrides get() = dependencies.overrides
    private val rulesRepository get() = dependencies.rules
    private val bookRepository get() = dependencies.books
    private val bgmRepository by app.noveltts.data.config.configurationLazy { BgmPlaylistRepository(application) }
    private val bgmMutex = kotlinx.coroutines.sync.Mutex()
    private val engines get() = dependencies.engines
    private val synthesizer get() = dependencies.synthesizer

    private var previewJob: Job? = null
    private var previewGeneration = 0L

    private val appVersionName: String = runCatching {
        application.packageManager.getPackageInfo(application.packageName, 0).versionName.orEmpty()
    }.getOrDefault("")

    private val _uiState = MutableStateFlow(MainUiState(startupLoading = true, appVersion = appVersionName))
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            BgmCoordinator.state.collect { bgmState ->
                _uiState.update { it.copy(bgmPlayback = bgmState) }
            }
        }
    }

    private val updateChecker by lazy {
        AppUpdateChecker(
            cache = object : UpdateCheckCache {
                override fun load(): CachedReleaseResponse? {
                    val etag = preferences.getString(PREF_UPDATE_ETAG, null).orEmpty()
                    val body = preferences.getString(PREF_UPDATE_BODY, null).orEmpty()
                    return if (etag.isNotBlank() && body.isNotBlank()) CachedReleaseResponse(etag, body) else null
                }

                override fun save(entry: CachedReleaseResponse) {
                    preferences.edit()
                        .putString(PREF_UPDATE_ETAG, entry.etag)
                        .putString(PREF_UPDATE_BODY, entry.body)
                        .apply()
                }

                override fun clear() {
                    preferences.edit().remove(PREF_UPDATE_ETAG).remove(PREF_UPDATE_BODY).apply()
                }
            },
        )
    }

    private val configurationFiles by lazy { ConfigurationFiles(application) }
    private val configurationTransaction by app.noveltts.data.config.configurationLazy { ConfigurationTransaction(application, rulesRepository, bookRepository, voiceOverrides, settings) }
    private val ruleOperations by app.noveltts.data.config.configurationLazy { RuleOperations(viewModelScope, _uiState, preferences, rulesRepository, ::refreshPreview, ::recomputeGenderHints, configurationFiles) }
    private val bookOperations by app.noveltts.data.config.configurationLazy { BookOperations(viewModelScope, _uiState, preferences, rulesRepository, bookRepository, registry, settings, ::refreshBooks, configurationTransaction) }
    private val packOperationsDelegate = app.noveltts.data.config.configurationLazy { PackOperations(application, viewModelScope, _uiState, preferences, rulesRepository, bookRepository, packStore, settings, ::refreshVoices) }
    private val packOperations by packOperationsDelegate
    private val dataOperations by app.noveltts.data.config.configurationLazy { DataOperations(application, viewModelScope, _uiState, preferences, rulesRepository, bookRepository, voiceOverrides, settings, ::refreshAll, configurationTransaction, configurationFiles) }
    private val cacheOperations by lazy { CacheOperations(application, viewModelScope, _uiState) }
    private val playback = AppPlaybackController(application, viewModelScope, dependencies, _uiState, initialLoad,
        request = { _uiState.value.readingRequest() },
        onBooksLoaded = { library -> _uiState.update { it.copy(bookLibrary = library, booksLoadError = null) } },
        refreshCacheUsage = ::refreshCacheUsage)

    init {
        viewModelScope.launch { app.noveltts.engine.EngineHealth.state.collect { health -> _uiState.update { it.copy(engineHealth = health) } } }
        viewModelScope.launch {
            ForwardController.state.collect { runtime ->
                _uiState.update { it.copy(forwardRunning = runtime.running, forwardApplying = runtime.applying,
                    forwardEnabled = if (runtime.port != 0 && !runtime.applying && runtime.error == null)
                        runtime.desiredEnabled else it.forwardEnabled,
                    forwardError = runtime.error, forwardActiveRequests = runtime.activeRequests,
                    forwardQueuedRequests = runtime.queuedRequests) }
            }
        }
        refreshAll()
    }

    fun selectSection(section: AppSection) {
        _uiState.update {
            if (section == AppSection.REPLACEMENTS) it.openPage(PageDestination(section, rolesTab = it.rolesTab))
            else it.selectRootPage(section)
        }
        if (section == AppSection.BOOKS) refreshBooks()
    }

    fun openRoles(global: Boolean = false) {
        val tab = if (global) RolesSubTab.GLOBAL else RolesSubTab.BOOK
        _uiState.update { it.openPage(PageDestination(AppSection.BOOKS, rolesTab = tab)) }
        refreshBooks()
    }

    fun openRoleDetail(detail: RoleDetailPage) {
        _uiState.update {
            it.openPage(PageDestination(AppSection.BOOKS, rolesTab = RolesSubTab.BOOK, roleDetail = detail))
        }
    }

    fun openAdvancedRecognition(tab: Int = 0) {
        val clamped = tab.coerceIn(0, 1)
        _uiState.update {
            it.copy(advancedRecognitionTab = clamped)
                .openPage(PageDestination(AppSection.BOOKS, rolesTab = it.rolesTab, roleDetail = RoleDetailPage.ADVANCED_RECOGNITION))
        }
    }

    fun selectAdvancedRecognitionTab(tab: Int) {
        _uiState.update { it.copy(advancedRecognitionTab = tab.coerceIn(0, 1)) }
    }

    fun openGenderHintEditor(original: app.noveltts.domain.GenderHintRule? = null) {
        _uiState.update {
            it.copy(genderHintEditorDraft = GenderHintEditorDraft(original = original))
                .openPage(PageDestination(AppSection.BOOKS, rolesTab = it.rolesTab, roleDetail = RoleDetailPage.GENDER_HINT_EDITOR))
        }
    }

    fun updateGenderHintDraft(transform: (GenderHintEditorDraft) -> GenderHintEditorDraft) {
        _uiState.update { state ->
            val current = state.genderHintEditorDraft ?: return@update state
            state.copy(genderHintEditorDraft = transform(current))
        }
    }

    fun closeGenderHintEditor() {
        _uiState.update { it.copy(genderHintEditorDraft = null).backToParent() }
    }

    fun openSettingsDetail(page: app.noveltts.ui.settings.SettingsDetailPage) {
        _uiState.update { it.openPage(PageDestination(AppSection.SETTINGS, page, it.rolesTab)) }
    }

    fun openLogs() = openSettingsDetail(app.noveltts.ui.settings.SettingsDetailPage.LOGS)

    fun openAmbience() = openSettingsDetail(app.noveltts.ui.settings.SettingsDetailPage.BACKGROUND_MUSIC)

    fun openOnlineEditor(editor: OnlineEditor) {
        _uiState.update { it.openPage(it.destination().copy(onlineEditor = editor)) }
    }

    fun openVoiceCheck(filter: String = "") {
        stopPreview()
        _uiState.update { it.openPage(it.destination().copy(voiceCheckFilter = filter)) }
    }

    fun openPackVoices(packId: String, checkVoices: Boolean = false) {
        if (checkVoices) {
            stopPreview()
            _uiState.update {
                it.openPage(it.destination().copy(voiceSourceDetailKey = "pack:$packId", voiceCheckFilter = ""))
            }
        } else openSourceVoices("pack:$packId")
    }

    fun openSourceVoices(sourceKey: String) {
        val section = if (sourceKey.startsWith("pack:")) AppSection.PACKS else AppSection.ONLINE_SERVICES
        _uiState.update {
            it.openPage(
                PageDestination(
                    section = section,
                    rolesTab = it.rolesTab,
                    voiceSourceDetailKey = sourceKey,
                    managedSoundSource = it.managedSoundSource,
                ),
            )
        }
    }

    fun openManageSounds(source: String) {
        val target = soundSectionForSource(source)
        val initialSourceKey = source.takeIf { it.startsWith("pack:") || it.startsWith("service:") }
        _uiState.update {
            it.openPage(
                PageDestination(
                    section = target,
                    rolesTab = it.rolesTab,
                    voiceSourceDetailKey = initialSourceKey,
                    managedSoundSource = source.ifBlank { "all" },
                ),
            )
        }
    }

    fun switchSoundSection(section: AppSection) {
        _uiState.update { it.switchSoundPage(section) }
    }

    fun navigateBack() {
        _uiState.update { it.backToParent() }
        if (_uiState.value.section == AppSection.BOOKS) refreshBooks()
    }

    private fun refreshBooks() {
        if (!initialLoad.isCompleted) return
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            viewModelScope.launch(Dispatchers.IO) { refreshBooks() }
            return
        }
        rulesRepository.withConfigurationLock {
            val hints = runCatching { rulesRepository.loadGenderHints() }.getOrDefault(_uiState.value.genderHints)
            val result = runCatching { _uiState.value.usableVoices.associate { it.systemName to it.gender }.let { bookRepository.ensureDefaultProfile(it.keys, it, hints) } }
            val nextLibrary = result.getOrDefault(_uiState.value.bookLibrary)
            val bookHints = computeBookHints(nextLibrary, hints)
            _uiState.update { it.copy(bookLibrary = nextLibrary, booksLoadError = result.exceptionOrNull()?.message, bookCharacterHints = bookHints) }
        }
        refreshPreview()
    }

    fun selectRoleTab(tab: RolesSubTab) {
        _uiState.update { it.copy(rolesTab = tab) }
    }

    fun prepareGlobalRole(book: BookRoleProfile, character: BookCharacter) = bookOperations.prepareGlobalRole(book, character)

    suspend fun createBook(book: BookRoleProfile): Result<Unit> = bookOperations.createBook(book)

    suspend fun saveCues(expected: CueProfiles, updated: CueProfiles) = bookOperations.saveCues(expected, updated)

    fun openSpeakerCueEditor(
        profile: CueProfile? = null,
        existing: Boolean = false,
        label: String = profile?.name.orEmpty(),
    ) {
        val baseWords = profile?.words ?: app.noveltts.domain.CueWords.DEFAULT
        val draft = CueEditorDraft(
            profileId = if (existing) requireNotNull(profile).id else "",
            originalName = if (existing) requireNotNull(profile).name else "",
            originalWords = baseWords,
            name = label,
            words = baseWords,
        )
        _uiState.update {
            it.copy(cueEditorDraft = draft)
                .openPage(PageDestination(AppSection.BOOKS, rolesTab = RolesSubTab.BOOK, roleDetail = RoleDetailPage.SPEAKER_CUE_EDITOR))
        }
    }

    fun updateSpeakerCueDraft(transform: (CueEditorDraft) -> CueEditorDraft) {
        _uiState.update { state ->
            val current = state.cueEditorDraft ?: return@update state
            state.copy(cueEditorDraft = transform(current).copy(error = null))
        }
    }

    fun closeSpeakerCueEditor() {
        _uiState.update { it.copy(cueEditorDraft = null).backToParent() }
    }

    fun saveSpeakerCueDraft() {
        val snapshot = _uiState.value
        val draft = snapshot.cueEditorDraft ?: return
        if (snapshot.bookBusy) return
        val profiles = snapshot.bookLibrary.cues ?: CueProfiles()
        val existing = if (draft.profileId.isNotEmpty()) profiles.items.firstOrNull { it.id == draft.profileId } else null
        if (draft.profileId.isNotEmpty() && (existing == null || existing.name != draft.originalName || existing.words != draft.originalWords)) {
            _uiState.update { it.copy(cueEditorDraft = draft.copy(error = "识别方案已变化，请返回后重新打开编辑")) }
            return
        }
        val label = draft.name.trim()
        if (label.isBlank() || label.length > 32 || label.any(Char::isISOControl)) {
            _uiState.update { it.copy(cueEditorDraft = draft.copy(error = "请输入 1–32 个字的方案名称")) }
            return
        }
        if (label == "内置默认" || profiles.items.any { it.name == label && it.id != draft.profileId }) {
            _uiState.update { it.copy(cueEditorDraft = draft.copy(error = "方案名称重复或不可使用「内置默认」")) }
            return
        }
        if (draft.isNew && profiles.items.size >= BookLibraryJson.MAX_CUE_PROFILES) {
            _uiState.update { it.copy(cueEditorDraft = draft.copy(error = "最多保存 ${BookLibraryJson.MAX_CUE_PROFILES} 套自定义识别方案")) }
            return
        }
        val normalized = runCatching { app.noveltts.domain.CueWords.normalize(draft.words.groups) }.getOrElse { err ->
            _uiState.update { it.copy(cueEditorDraft = draft.copy(error = err.message ?: "词表校验失败")) }
            return
        }
        val nextProfile = existing?.copy(name = label, words = normalized) ?: CueProfile(label, normalized)
        val activate = draft.isNew || profiles.activeId == existing?.id
        viewModelScope.launch {
            bookOperations.saveCues(profiles, profiles.save(nextProfile, activate = activate)).fold(
                onSuccess = {
                    _uiState.update { it.copy(cueEditorDraft = null).backToParent() }
                },
                onFailure = { err ->
                    _uiState.update { state ->
                        state.copy(cueEditorDraft = state.cueEditorDraft?.copy(error = err.message ?: "保存失败"))
                    }
                },
            )
        }
    }

    suspend fun exportCues(uri: Uri, profile: CueProfile) = withContext(Dispatchers.IO) {
        runCatching { writeJsonTo(uri, BookLibraryJson.exportCueProfile(profile)) }
    }

    suspend fun importCues(uri: Uri) = withContext(Dispatchers.IO) {
        runCatching { BookLibraryJson.importCueProfile(configurationFiles.readImportText(uri)) }
    }

    fun selectBook(id: String, expectedRevision: String) = bookOperations.selectBook(id, expectedRevision)

    suspend fun updateBook(expected: BookRoleProfile, name: String, pool: List<String>): Result<Unit> = bookOperations.updateBook(expected, name, pool)

    suspend fun saveBookCharacter(expected: BookRoleProfile, character: BookCharacter, resolvedCandidateName: String? = null): Result<Unit> =
        bookOperations.saveBookCharacter(expected, character, resolvedCandidateName)

    suspend fun deleteBook(expected: BookRoleProfile): Result<Unit> = bookOperations.deleteBook(expected)
    fun setBookDiscovery(expected: BookRoleProfile, enabled: Boolean) = bookOperations.setBookDiscovery(expected, enabled)
    fun setBookAutoAdopt(expected: BookRoleProfile, enabled: Boolean) = bookOperations.setBookAutoAdopt(expected, enabled)
    fun reassignBookPoolCharacters(expected: BookRoleProfile) = bookOperations.reassignBookPoolCharacters(expected)
    fun ignoreBookCandidate(expected: BookRoleProfile, name: String) = bookOperations.ignoreBookCandidate(expected, name)
    suspend fun addIgnoredBookName(expected: BookRoleProfile, rawName: String): Result<Boolean> = bookOperations.addIgnoredBookName(expected, rawName)
    fun removeIgnoredBookName(expected: BookRoleProfile, name: String) = bookOperations.removeIgnoredBookName(expected, name)
    fun resetIgnoredBookNames(expected: BookRoleProfile) = bookOperations.resetIgnoredBookNames(expected)
    suspend fun deleteBookCharacter(expected: BookRoleProfile, id: String): Result<Unit> = bookOperations.deleteBookCharacter(expected, id)
    suspend fun mergeBookCharacters(expected: BookRoleProfile, source: String, target: String): Result<Unit> = bookOperations.mergeBookCharacters(expected, source, target)
    suspend fun bookRecoveryPreview(): Result<Pair<String, Int>> = bookOperations.bookRecoveryPreview()
    suspend fun recoverBooks(fingerprint: String): Result<Unit> = bookOperations.recoverBooks(fingerprint)

    fun updateText(value: String) {
        textEdited.set(true)
        _uiState.update { it.copy(text = value) }
        textSaveJob?.cancel()
        textSaveJob = viewModelScope.launch {
            initialLoad.await()
            delay(300)
            withContext(Dispatchers.IO) { textPreferences.edit().putString(KEY_LAST_TEXT, value).apply() }
        }
        refreshPreview()
    }

    fun updateSpeed(value: Int) = updateSlider(KEY_SPEED, value) { state, progress ->
        state.copy(speed = progress)
    }

    fun updateVolume(value: Int) = updateSlider(KEY_VOLUME, value) { state, progress ->
        state.copy(volume = progress)
    }

    fun updatePitch(value: Int) = updateSlider(KEY_PITCH, value) { state, progress ->
        state.copy(pitch = progress)
    }

    fun updatePackSpeedMultiplier(value: Float) {
        val safe = (kotlin.math.round(value.coerceIn(SettingsStore.SOURCE_SPEED_RANGE) * 20f) / 20f)
        settings.packSpeedMultiplier = safe
        _uiState.update { it.copy(packSpeedMultiplier = safe) }
        refreshVoices()
    }

    fun updateOnlineServiceSpeedMultiplier(value: Float) {
        val safe = (kotlin.math.round(value.coerceIn(SettingsStore.SOURCE_SPEED_RANGE) * 20f) / 20f)
        settings.onlineServiceSpeedMultiplier = safe
        _uiState.update { it.copy(onlineServiceSpeedMultiplier = safe) }
        refreshVoices()
    }

    suspend fun updateBuiltInRole(role: BuiltInRole, settings: RolePlaybackSettings) {
        val saved = settings.normalized()
        withContext(Dispatchers.IO) { this@MainViewModel.settings.commitBuiltInRole(role, saved) }
        _uiState.update { it.copy(builtInRoles = it.builtInRoles.with(role, saved)) }
        refreshPreview()
    }

    /**
     * 只改倍率、保留已保存的音色：界面上的音色可能是原音色暂不可用时的回落值，
     * 不能因为用户调了语速就把回落值写成新的选择。
     */
    suspend fun updateBuiltInMultipliers(role: BuiltInRole, rate: Float, pitch: Float, volume: Float) {
        val saved = withContext(Dispatchers.IO) {
            settings.withConfigurationLock {
                val next = settings.builtInRoles()[role].copy(rate = rate, pitch = pitch, volume = volume).normalized()
                settings.commitBuiltInRole(role, next)
                next
            }
        }
        _uiState.update { it.copy(builtInRoles = it.builtInRoles.with(role, saved.copy(voiceId = it.builtInRoles[role].voiceId))) }
        refreshPreview()
    }

    fun setGlobalControlsExpanded(expanded: Boolean) {
        rulesRepository.withConfigurationLock {
            preferences.edit().putBoolean(KEY_GLOBAL_CONTROLS_EXPANDED, expanded).apply()
        }
        _uiState.update { it.copy(globalControlsExpanded = expanded) }
    }

    fun selectSystemVoice(voiceId: String) {
        settings.systemVoice = voiceId
        _uiState.update { it.copy(systemVoiceId = voiceId) }
        VoicePackEvents.notifyChanged(getApplication())
    }

    fun setPunctuationFilter(enabled: Boolean) {
        settings.punctuationFilter = enabled
        _uiState.update { it.copy(punctuationFilter = enabled) }
        refreshPreview()
    }

    fun setUnattributedPolicy(policy: UnattributedPolicy) {
        if (_uiState.value.unattributedPolicy == policy) return
        settings.unattributedDialogue = policy.name
        _uiState.update { it.copy(unattributedPolicy = policy) }
        refreshPreview()
    }

    fun setLicense(value: String) {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { settings.setLicense(value) } }
            saved.onFailure { error ->
                _uiState.update { it.copy(statusMessage = "许可证未保存：${error.message}") }
                return@launch
            }
            VoicePackEvents.notifyChanged(getApplication())
            refreshVoices()
            _uiState.update {
                it.copy(
                    statusMessage = if (value.isBlank()) {
                        "已清除 Embedded Speech 许可证。"
                    } else {
                        "许可证已加密保存，离线音色重新扫描完成。"
                    },
                )
            }
        }
    }

    fun setEdgeEndpoint(value: String) {
        runCatching { settings.edgeEndpoint = value }.onFailure { error ->
            _uiState.update { it.copy(statusMessage = error.message.orEmpty()) }; return
        }
        _uiState.update {
            it.copy(
                edgeEndpoint = settings.edgeEndpoint,
                statusMessage = "Edge 端点已保存，下一次在线合成生效。",
            )
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        if (_uiState.value.themeMode == mode) return
        settings.themeMode = mode.name
        _uiState.update { it.copy(themeMode = ThemeMode.fromStorage(settings.themeMode)) }
    }

    fun setThemeColor(color: app.noveltts.data.settings.ThemeColor) {
        if (_uiState.value.themeColor == color) return
        settings.themeColor = color.name
        _uiState.update { it.copy(themeColor = app.noveltts.data.settings.ThemeColor.fromStorage(settings.themeColor)) }
    }

    fun setPureBlackDark(enabled: Boolean) {
        if (_uiState.value.pureBlackDark == enabled) return
        settings.pureBlackDark = enabled
        _uiState.update { it.copy(pureBlackDark = settings.pureBlackDark) }
    }

    fun resetAppearance() {
        settings.resetAppearance()
        _uiState.update {
            it.copy(
                themeMode = ThemeMode.DEFAULT,
                themeColor = app.noveltts.data.settings.ThemeColor.DEFAULT,
                pureBlackDark = SettingsStore.DEFAULT_PURE_BLACK_DARK,
            )
        }
    }

    private val keepAwakeMutex = kotlinx.coroutines.sync.Mutex()

    fun setKeepAwake(enabled: Boolean) {
        _uiState.update { it.copy(keepAwake = enabled) }
        viewModelScope.launch {
            keepAwakeMutex.withLock {
                val target = _uiState.value.keepAwake
                val result = withContext(Dispatchers.IO) {
                    runCatching { settings.keepAwake = target }
                }
                result.onFailure { error ->
                    val persisted = withContext(Dispatchers.IO) { runCatching { settings.keepAwake }.getOrDefault(false) }
                    _uiState.update { it.copy(keepAwake = persisted, statusMessage = "锁屏持续朗读设置未保存：${error.message}") }
                }
            }
        }
    }

    fun clearRecentText() {
        textEdited.set(true)
        textSaveJob?.cancel()
        textSaveJob = viewModelScope.launch(Dispatchers.IO) {
            initialLoad.await()
            textPreferences.edit().remove(KEY_LAST_TEXT).apply()
        }
        _uiState.update { it.copy(text = "") }
        refreshPreview()
    }

    fun speak() = playback.speak()

    /** 只朗读分段预览中的某一段：用于逐段检查音色、断句是否正确。 */
    fun previewSegment(index: Int) = playback.previewSegment(index)
    internal suspend fun checkPackVoice(voice: VoiceDescriptor): app.noveltts.engine.VoiceCheckResult =
        withContext(Dispatchers.IO) {
            fun current() = (voice.serviceId != null || packStore.matchesRevision(voice.packId, voice.contentRevision)) && engines.accountCurrent(voice)
            if (!app.noveltts.engine.PackVoiceCheck.eligible(voice) || !current())
                return@withContext app.noveltts.engine.VoiceCheckResult(null, "包或账号已变更，请重新打开")
            val options = engines.requestOptions()
            val timeoutMs = options.timeoutSec.coerceIn(10, 300) * 1000L
            val request = app.noveltts.engine.api.SynthesisRequest(app.noveltts.engine.PackVoiceCheck.TEXT, voice.systemName,
                options = options, deadlineNanos = app.noveltts.engine.ElapsedClock.nanos() + timeoutMs * 1_000_000L, voiceCheck = true)
            // Retest a previous denial without re-enabling a user-disabled voice or playing cached audio.
            val result = app.noveltts.engine.PackVoiceCheck.test(timeoutMs) { listener ->
                engines.speak(voice.copy(usable = true), request, listener)
            }
            if (!current()) return@withContext app.noveltts.engine.VoiceCheckResult(null, "包或账号已变更，请重新打开")
            result.status?.let { status ->
                if (app.noveltts.data.voicepack.OnlineVoiceAccess.record(voice, status))
                    app.noveltts.data.voicepack.VoicePackEvents.notifyChanged(getApplication())
            }
            result
        }

    /** 用固定示例句试听单个音色；倍率用于按某个角色的设置试听。 */
    fun previewVoice(voice: VoiceDescriptor, rate: Float = 1f, pitch: Float = 1f, volume: Float = 1f) = playback.previewVoice(voice, rate, pitch, volume)

    private fun buildPlan(state: MainUiState) = playback.buildPlan(state.readingRequest())

    fun stop() = playback.stop()
    fun stopPreview() = playback.stopPreview()

    fun pause() = playback.pause()
    fun resume() = playback.resume()
    fun previousSegment() = playback.previousSegment()
    fun nextSegment() = playback.nextSegment()
    fun retryCurrentSegment() = playback.retryCurrentSegment()
    fun useStandbyVoice() = playback.useStandbyVoice()

    fun refreshAll() = refreshConfiguration(voicesOnly = false)

    fun refreshVoices() = refreshConfiguration(voicesOnly = true)

    private fun refreshConfiguration(voicesOnly: Boolean) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            if (!initialLoad.isCompleted && startupJob?.isActive == true) return
            if (!initialLoad.isCompleted) _uiState.update { it.copy(startupLoading = true, startupError = null) }
            startupJob = viewModelScope.launch(Dispatchers.IO) {
                try {
                    if (!voicesOnly) ForwardController.ensureConfiguredStarted(getApplication())
                    refreshConfiguration(voicesOnly)
                }
                catch (error: kotlinx.coroutines.CancellationException) { throw error }
                catch (error: Exception) { _uiState.update { it.copy(startupLoading = false,
                    packStatus = if (it.lastPackImport != null) "语音包已导入，暂时无法确认可用音色" else it.packStatus,
                    startupError = if (!initialLoad.isCompleted) "配置读取失败：${error.message}" else null,
                    statusMessage = "配置读取失败：${error.message}") } }
            }
            return
        }
        val refreshed = rulesRepository.withConfigurationLock {
            val voiceRevision = VoicePackEvents.revision
            if (voicesOnly && initialLoad.isCompleted && loadedVoiceRevision == voiceRevision) return@withConfigurationLock false
            val onlyVoices = voicesOnly && initialLoad.isCompleted
            if (!baseLoaded) {
                val base = loadBaseState()
                playback.restoreProgress(base)
                _uiState.update { current -> base.copy(startupLoading = true, section = current.section,
                    settingsDetail = current.settingsDetail, navigationBackStack = current.navigationBackStack,
                    text = if (textEdited.get()) current.text else base.text,
                    engineHealth = current.engineHealth, forwardRunning = current.forwardRunning,
                    forwardApplying = current.forwardApplying, forwardError = current.forwardError,
                    forwardActiveRequests = current.forwardActiveRequests, forwardQueuedRequests = current.forwardQueuedRequests,
                    appVersion = appVersionName, updateChecking = current.updateChecking,
                    updateResult = current.updateResult, updateCheckedAt = current.updateCheckedAt) }
                // Cache directories and engine adapters also belong to background initialization.
                synthesizer
                baseLoaded = true
            }
            val packs = packStore.installed()
            val voices = registry.voices(settings.hasLicense())
            val narrator = voices.firstOrNull {
                it.usable && it.systemName == settings.narratorVoice
            } ?: voices.firstOrNull { it.usable }
            val dialogue = voices.firstOrNull {
                it.usable && it.systemName == settings.dialogueVoice
            } ?: narrator
            val systemVoice = voices.firstOrNull {
                it.usable && it.systemName == settings.systemVoice
            } ?: narrator
            val profiles = if (onlyVoices) null else runCatching { ReadingProfiles.decode(preferences.getString(ReadingProfiles.KEY, null)) }
            val roles = if (onlyVoices) null else loadRules { rulesRepository.loadRoles() }
            val replacements = if (onlyVoices) null else loadRules { rulesRepository.loadReplacements() }
            val genderHintsResult = if (onlyVoices) null else runCatching { rulesRepository.loadGenderHints() }
            val activeGenderHints = genderHintsResult?.getOrNull() ?: _uiState.value.genderHints
            val books = runCatching { bookRepository.ensureDefaultProfile(voices.filter { it.usable }.mapTo(HashSet()) { it.systemName }, voices.associate { it.systemName to it.gender }, activeGenderHints) }
            val overrides = runCatching { voiceOverrides.load() }
            val effectiveLibrary = books.getOrNull() ?: _uiState.value.bookLibrary
            val effectiveRoles = roles?.getOrNull()?.items ?: _uiState.value.roles
            val bookHints = computeBookHints(effectiveLibrary, activeGenderHints)
            val roleHints = computeRoleHints(effectiveRoles, activeGenderHints)
            val bgmPlaylist = runCatching { bgmRepository.load(legacyUri = settings.legacyBgmUri()) }.getOrDefault(BgmPlaylist())
            val bgmMissing = BgmSafHelper.missingPermissionUris(getApplication(), bgmPlaylist)
            _uiState.update {
                it.copy(
                    recoveryWarning = app.noveltts.data.backup.ConfigurationRecovery.lastError,
                    packs = packs.keepingPackOrder(it.packs),
                    packStatus = if (it.lastPackImport != null && packs.none(it.lastPackImport::matches))
                        "语音包已导入，暂时无法确认可用音色" else it.packStatus,
                    packProblems = packStore.problems() + listOfNotNull(registry.serviceProblem),
                    voiceOverrides = overrides.getOrDefault(emptyMap()),
                    voiceOverridesError = overrides.exceptionOrNull()?.message,
                    keepAwake = settings.keepAwake,
                    readingProfiles = profiles?.getOrNull() ?: it.readingProfiles,
                    profilesLoadError = if (profiles == null) it.profilesLoadError else profiles.exceptionOrNull()?.message,
                    bookLibrary = effectiveLibrary,
                    booksLoadError = books.exceptionOrNull()?.message,
                    activeProfileId = preferences.getString("activeProfileId", "").orEmpty(),
                    voices = voices,
                    voiceCatalogLoaded = true,
                    voiceSourceKeys = registry.sourceKeys,
                    roles = effectiveRoles,
                    roleGroups = roles?.getOrNull()?.groups ?: it.roleGroups,
                    rolesLoadError = if (roles == null) it.rolesLoadError else roles.exceptionOrNull()?.message,
                    replacements = replacements?.getOrNull()?.items ?: it.replacements,
                    replacementGroups = replacements?.getOrNull()?.groups ?: it.replacementGroups,
                    replacementsLoadError = if (replacements == null) it.replacementsLoadError else replacements.exceptionOrNull()?.message,
                    genderHints = activeGenderHints,
                    genderHintsLoadError = if (genderHintsResult == null) it.genderHintsLoadError else genderHintsResult.exceptionOrNull()?.message,
                    bookCharacterHints = bookHints,
                    globalRoleHints = roleHints,
                    builtInRoles = settings.builtInRoles().withVoices(narrator?.systemName, dialogue?.systemName),
                    systemVoiceId = systemVoice?.systemName.orEmpty(),
                    punctuationFilter = settings.punctuationFilter,
                    unattributedPolicy = UnattributedPolicy.fromStorage(settings.unattributedDialogue),
                    licenseConfigured = settings.hasLicense(),
                    licenseMask = settings.licenseMask(),
                    edgeEndpoint = settings.edgeEndpoint,
                    maxRetryCount = settings.maxRetryCount,
                    requestTimeoutSec = settings.requestTimeoutSec,
                    maxSegmentChars = settings.maxSegmentChars,
                    silenceBetweenSegmentsMs = settings.silenceBetweenSegmentsMs,
                    cacheEnabled = settings.cacheEnabled,
                    cacheMaxMb = settings.cacheMaxMb,
                    logVerbosity = LogVerbosity.fromStorage(settings.logVerbosity),
                    logDiskMiB = settings.logDiskMiB,
                    bgmEnabled = settings.bgmEnabled,
                    bgmStopWithForward = settings.bgmStopWithForward,
                    bgmRememberPosition = settings.bgmRememberPosition,
                    bgmVolume = settings.bgmVolume,
                    bgmPlayMode = BgmPlayMode.fromStorage(settings.bgmPlayMode),
                    bgmTracks = bgmPlaylist.tracks,
                    bgmFolders = bgmPlaylist.folders,
                    bgmMissingPermissionUris = bgmMissing,
                    chapterSfxEnabled = settings.chapterSfxEnabled,
                    chapterSfxPreset = app.noveltts.audio.ChapterSfxPreset.fromStorage(settings.chapterSfxPreset),
                    chapterSfxVolume = settings.chapterSfxVolume,
                    chapterSfxHasCustom = app.noveltts.audio.ChapterSfx.customFile(getApplication()).isFile,
                    forwardEnabled = settings.forwardEnabled,
                    forwardFreezeGuard = settings.forwardFreezeGuard,
                    forwardPort = settings.forwardPort,
                    forwardBind = settings.forwardBind,
                    forwardToken = settings.forwardToken,
                    catalogUrl = preferences.getString(KEY_CATALOG_URL, "").orEmpty(),
                )
            }
            loadedVoiceRevision = voiceRevision
            true
        }
        if (!refreshed) return
        if (!voicesOnly) refreshForwardServer()
        settings.attachDiagnostics()
        syncBgmCoordinator()
        _uiState.update { it.copy(startupLoading = false, startupError = null) }
        initialLoad.complete(Unit)
        refreshPreview()
    }

    /** 保存角色规则；[newGroup] 非空时与规则一起落盘，避免"先建组再保存"两次写入。 */
    fun saveRole(rule: RoleRule, newGroup: RuleGroup? = null, expected: RoleRule? = null): Boolean = ruleOperations.saveRole(rule, newGroup, expected)

    /**
     * 把仍用旧式匹配范围的角色改为自动判断说话人。只改匹配范围；
     * 匹配词不是纯称呼（真正的正则）或还要匹配旁白的规则保持原样。
     */
    fun migrateRolesToAuto() = ruleOperations.migrateRolesToAuto()

    fun deleteRole(rule: RoleRule) = ruleOperations.deleteRole(rule)

    fun toggleRole(rule: RoleRule, enabled: Boolean) = ruleOperations.toggleRole(rule, enabled)

    /** 保存替换规则；[newGroup] 非空时与规则一起落盘。 */
    fun saveReplacement(rule: ReplacementRule, newGroup: RuleGroup? = null, expected: ReplacementRule? = null): Boolean = ruleOperations.saveReplacement(rule, newGroup, expected)

    fun deleteReplacement(rule: ReplacementRule) = ruleOperations.deleteReplacement(rule)

    fun toggleReplacement(rule: ReplacementRule, enabled: Boolean) = ruleOperations.toggleReplacement(rule, enabled)

    fun testReplacements(text: String, draft: ReplacementRule? = null, includeSaved: Boolean = true): String = ruleOperations.testReplacements(text, draft, includeSaved)

    fun rememberRoleDraft(rule: RoleRule, newGroupName: String, fields: Map<String, String>, expected: RoleRule?) = ruleOperations.rememberRoleDraft(rule, newGroupName, fields, expected)
    fun rememberReplacementDraft(rule: ReplacementRule, newGroupName: String, fields: Map<String, String>, expected: ReplacementRule?) = ruleOperations.rememberReplacementDraft(rule, newGroupName, fields, expected)
    fun roleDraft(): RuleEditorDraft<RoleRule>? = ruleOperations.roleDraft()
    fun replacementDraft(): RuleEditorDraft<ReplacementRule>? = ruleOperations.replacementDraft()
    fun clearRuleDraft(kind: RulesKind) = ruleOperations.clearRuleDraft(kind)

    fun setCatalogUrl(url: String) {
        _uiState.update { it.copy(catalogUrl = url) }
        viewModelScope.launch(Dispatchers.IO) {
            rulesRepository.withConfigurationLock { preferences.edit().putString(KEY_CATALOG_URL, url.trim()).apply() }
        }
    }

    fun importPack(uri: Uri) = packOperations.importPack(uri)

    fun refreshCatalog() = packOperations.refreshCatalog()

    fun downloadPack(entry: CatalogEntry) = packOperations.downloadPack(entry)

    fun installPackFromUrl(url: String) = packOperations.installPackFromUrl(url)

    fun confirmPackUpdate(accepted: Boolean) = packOperations.confirmPackUpdate(accepted)

    fun removePack(pack: VoicePack) = packOperations.removePack(pack)

    override fun onCleared() {
        if (packOperationsDelegate.isInitialized()) packOperations.close()
        playback.close()
        dependencies.close()
        super.onCleared()
    }

    private fun refreshPreview() {
        if (!initialLoad.isCompleted) return
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            viewModelScope.launch { refreshPreview() }
            return
        }
        previewJob?.cancel()
        val generation = ++previewGeneration
        val state = _uiState.value
        _uiState.update { it.copy(previewBusy = true) }
        previewJob = viewModelScope.launch {
        delay(180)
        val built = withContext(Dispatchers.Default) { runCatching { app.noveltts.domain.RuleRuntime.preview { buildPlan(state).pipeline } } }
        if (generation != previewGeneration) return@launch
        val result = built.getOrElse { error ->
            _uiState.update { it.copy(preview = emptyList(), pipelineIssues = emptyList(), previewBusy = false,
                previewError = error.message, statusMessage = "分段预览失败：${error.message}") }
            return@launch
        }
        if (generation != previewGeneration) return@launch
        val names = state.voices.associate { it.systemName to it.displayName }
        val preview = result.segments.map { segment ->
            PreviewSegment(
                text = segment.text,
                isDialogue = segment.isDialogue,
                voiceId = segment.voiceId,
                voiceName = names[segment.voiceId] ?: "未选择音色",
                roleName = segment.roleName,
                id = segment.id,
                explanation = segment.fallbackReason ?: speakerExplanation(segment),
                uncertain = segment.attribution?.uncertain == true,
            )
        }
        _uiState.update { it.copy(preview = preview, pipelineIssues = result.issues, previewBusy = false, previewError = null) }
        }
    }

    private fun <T> loadRules(load: () -> RuleSet<T>): Result<RuleSet<T>> =
        try {
            Result.success(load())
        } catch (error: RulesStoreException) {
            Log.w(TAG, "rules load failed", error)
            Result.failure(error)
        }

    // ---- 规则：分组 / 拖拽排序 / 导入导出（阶段 2） --------------------------

    fun saveRuleGroup(kind: RulesKind, group: RuleGroup) = ruleOperations.saveGroup(kind, group)

    fun toggleReplacementGroupItems(groupId: String, enabled: Boolean) = ruleOperations.toggleReplacementGroupItems(groupId, enabled)

    fun deleteRuleGroup(kind: RulesKind, group: RuleGroup) = ruleOperations.deleteGroup(kind, group)

    fun moveRule(kind: RulesKind, ruleId: String, targetGroupId: String, targetIndex: Int) =
        ruleOperations.moveRule(kind, ruleId, targetGroupId, targetIndex)

    /** 导出建议文件名，如 roles-export-20261115.json。 */
    fun exportFileName(kind: RulesKind): String = ruleOperations.exportFileName(kind)

    suspend fun exportRulesTo(uri: Uri, kind: RulesKind): Result<String> = ruleOperations.exportRulesTo(uri, kind)

    /** 第一步：读取并解析导入文件，产出冲突预览（不写盘）。 */
    suspend fun prepareRoleImport(uri: Uri): Result<RulesImportPreview<RoleRule>> = ruleOperations.prepareRoleImport(uri)

    suspend fun prepareReplacementImport(uri: Uri): Result<RulesImportPreview<ReplacementRule>> = ruleOperations.prepareReplacementImport(uri)

    /** 第二步：按用户选择的策略合并并落盘。 */
    suspend fun applyRoleImport(preview: RulesImportPreview<RoleRule>, strategy: RuleImportStrategy): Result<RulesImportApplyResult<RoleRule>> = ruleOperations.applyRoleImport(preview, strategy)

    suspend fun applyReplacementImport(preview: RulesImportPreview<ReplacementRule>, strategy: RuleImportStrategy): Result<RulesImportApplyResult<ReplacementRule>> = ruleOperations.applyReplacementImport(preview, strategy)

    /** 用"已保存"的角色规则跑一次测试，列出命中的角色与音色（编辑中的内容不参与）。 */
    fun testRoleMatch(text: String, draft: RoleRule? = null, includeSaved: Boolean = true): String = ruleOperations.testRoleMatch(text, draft, includeSaved)

    fun saveGenderHintRule(rule: app.noveltts.domain.GenderHintRule, expected: app.noveltts.domain.GenderHintRule? = null): Boolean =
        ruleOperations.saveGenderHintRule(rule, expected)
    fun deleteGenderHintRule(id: String) = ruleOperations.deleteGenderHintRule(id)
    fun toggleGenderHintRule(id: String, enabled: Boolean) = ruleOperations.toggleGenderHintRule(id, enabled)
    fun moveGenderHintRule(id: String, delta: Int) = ruleOperations.moveGenderHintRule(id, delta)
    fun setBuiltinGenderHintEnabled(enabled: Boolean) = ruleOperations.setBuiltinGenderHintEnabled(enabled)
    fun restoreDefaultGenderHints() = ruleOperations.restoreDefaultGenderHints()
    fun resetCorruptGenderHints() = ruleOperations.resetCorruptGenderHints()
    fun testGenderHint(names: List<String>, draft: app.noveltts.domain.GenderHintRule? = null): app.noveltts.domain.GenderHintMatch? =
        ruleOperations.testGenderHint(names, draft)

    private fun recomputeGenderHints(hints: app.noveltts.domain.GenderHintSet) {
        viewModelScope.launch(Dispatchers.Default) {
            val state = _uiState.value
            val bookHints = computeBookHints(state.bookLibrary, hints)
            val roleHints = computeRoleHints(state.roles, hints)
            _uiState.update { it.copy(bookCharacterHints = bookHints, globalRoleHints = roleHints) }
        }
    }

    private fun computeBookHints(library: BookLibrary, hints: app.noveltts.domain.GenderHintSet): Map<String, app.noveltts.domain.GenderHintMatch> =
        runCatching {
            val targets = library.activeBook?.characters.orEmpty().associate { it.id to it.names }
            app.noveltts.domain.GenderHintMatcher.resolveBatch(targets, hints)
        }.getOrDefault(emptyMap())

    private fun computeRoleHints(roles: List<RoleRule>, hints: app.noveltts.domain.GenderHintSet): Map<String, app.noveltts.domain.GenderHintMatch> =
        runCatching {
            val targets = roles.mapNotNull { role ->
                val names = app.noveltts.domain.GenderHintMatcher.roleTargetNames(role)
                if (names.isEmpty()) null else role.id to names
            }.toMap()
            app.noveltts.domain.GenderHintMatcher.resolveBatch(targets, hints)
        }.getOrDefault(emptyMap())

    fun setMaxRetryCount(value: Int) = saveIntSetting(
        value = value,
        range = SettingsStore.RETRY_COUNT_RANGE,
        setter = { settings.maxRetryCount = it },
        render = { state, v -> state.copy(maxRetryCount = v) },
    )

    fun setRequestTimeoutSec(value: Int) = saveIntSetting(
        value = value,
        range = SettingsStore.REQUEST_TIMEOUT_RANGE,
        setter = { settings.requestTimeoutSec = it },
        render = { state, v -> state.copy(requestTimeoutSec = v) },
    )

    fun setMaxSegmentChars(value: Int) = saveIntSetting(
        value = value,
        range = SettingsStore.SEGMENT_CHARS_RANGE,
        setter = { settings.maxSegmentChars = it },
        render = { state, v -> state.copy(maxSegmentChars = v) },
    )

    fun setSilenceBetweenSegmentsMs(value: Int) = saveIntSetting(
        value = value,
        range = SettingsStore.SILENCE_RANGE,
        setter = { settings.silenceBetweenSegmentsMs = it },
        render = { state, v -> state.copy(silenceBetweenSegmentsMs = v) },
    )

    fun setLogVerbosity(mode: LogVerbosity) {
        if (_uiState.value.logVerbosity == mode) return
        settings.logVerbosity = mode.name
        DiagnosticsLog.setVerbosity(mode)
        _uiState.update { it.copy(logVerbosity = mode) }
    }

    fun setLogDiskMiB(limit: Int) {
        settings.logDiskMiB = limit
        DiagnosticsLog.setDiskLimitMiB(limit)
        _uiState.update { it.copy(logDiskMiB = limit) }
    }

    fun setCacheEnabled(enabled: Boolean) {
        saveBoolSetting(
            value = enabled,
            setter = { settings.cacheEnabled = it },
            render = { state, v -> state.copy(cacheEnabled = v) },
        )
        // 设置变化立即生效：同步合成器并驱逐一次超限文件（不重建 synthesizer）。
        viewModelScope.launch(Dispatchers.IO) { synthesizer.configureCache(settings.cacheEnabled, settings.cacheMaxMb) }
    }

    fun setCacheMaxMb(value: Int) {
        saveIntSetting(
            value = value,
            range = SettingsStore.CACHE_MAX_MB_RANGE,
            setter = { settings.cacheMaxMb = it },
            render = { state, v -> state.copy(cacheMaxMb = v) },
        )
        viewModelScope.launch(Dispatchers.IO) { synthesizer.configureCache(settings.cacheEnabled, settings.cacheMaxMb) }
    }

    fun setBgmRememberPosition(value: Boolean) {
        saveBoolSetting(
            value,
            setter = { settings.bgmRememberPosition = it },
            render = { state, v -> state.copy(bgmRememberPosition = v) },
        )
        syncBgmCoordinator()
    }

    fun setBgmStopWithForward(value: Boolean) = saveBoolSetting(
        value,
        setter = { settings.bgmStopWithForward = it },
        render = { state, v -> state.copy(bgmStopWithForward = v) },
    )

    fun setForwardFreezeGuard(value: Boolean) = saveBoolSetting(
        value,
        setter = { settings.forwardFreezeGuard = it },
        render = { state, v -> state.copy(forwardFreezeGuard = v) },
    )

    fun setIndependentBgm(enabled: Boolean) {
        if (!enabled) {
            BgmCoordinator.setIndependent(getApplication(), IndependentBgm.OFF)
            return
        }
        val app = getApplication<Application>()
        try {
            app.startForegroundService(
                Intent(app, ForwardForegroundService::class.java).setAction(ForwardForegroundService.ACTION_PLAY_BGM),
            )
        } catch (error: Exception) {
            _uiState.update { it.copy(statusMessage = "独立播放启动失败：${error.message ?: "无法启动后台服务"}") }
        }
    }

    fun setBgmEnabled(enabled: Boolean) {
        saveBoolSetting(
            value = enabled,
            setter = { settings.bgmEnabled = it },
            render = { state, v -> state.copy(bgmEnabled = v) },
        )
        syncBgmCoordinator()
    }

    fun setBgmVolume(value: Int) {
        saveIntSetting(
            value = value,
            range = SettingsStore.BGM_VOLUME_RANGE,
            setter = { settings.bgmVolume = it },
            render = { state, v -> state.copy(bgmVolume = v) },
        )
        syncBgmCoordinator()
    }

    fun setBgmPlayMode(mode: BgmPlayMode) {
        settings.bgmPlayMode = mode.name
        _uiState.update { it.copy(bgmPlayMode = mode) }
        syncBgmCoordinator()
    }

    fun setChapterSfxEnabled(enabled: Boolean) {
        saveBoolSetting(
            value = enabled,
            setter = { settings.chapterSfxEnabled = it },
            render = { state, v -> state.copy(chapterSfxEnabled = v) },
        )
    }

    fun setChapterSfxPreset(preset: app.noveltts.audio.ChapterSfxPreset) {
        settings.chapterSfxPreset = preset.name
        _uiState.update { it.copy(chapterSfxPreset = preset) }
    }

    fun setChapterSfxVolume(value: Int) {
        saveIntSetting(
            value = value,
            range = SettingsStore.CHAPTER_SFX_VOLUME_RANGE,
            setter = { settings.chapterSfxVolume = it },
            render = { state, v -> state.copy(chapterSfxVolume = v) },
        )
    }

    fun importChapterSfxAudio(uri: Uri) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { app.noveltts.audio.ChapterSfx.importCustomAudio(getApplication(), uri) }
            }
            result.onSuccess {
                settings.chapterSfxPreset = app.noveltts.audio.ChapterSfxPreset.CUSTOM.name
                _uiState.update {
                    it.copy(
                        chapterSfxPreset = app.noveltts.audio.ChapterSfxPreset.CUSTOM,
                        chapterSfxHasCustom = true,
                        statusMessage = "已导入自定义切章音效（最长保留 3 秒）",
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(statusMessage = "切章音效导入失败：${err.message ?: err.javaClass.simpleName}") }
            }
        }
    }

    fun previewChapterSfx() {
        val state = _uiState.value
        val custom = app.noveltts.audio.ChapterSfx.customFile(getApplication())
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.noveltts.audio.ChapterSfx.previewSync(state.chapterSfxPreset, state.chapterSfxVolume, custom)
            }
        }
    }

    fun addBgmFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            bgmMutex.withLock {
                val result = withContext(Dispatchers.IO) { BgmSafHelper.importFiles(getApplication(), uris) }
                val current = _uiState.value
                val merged = mergeBgmPlaylist(
                    existing = BgmPlaylist(current.bgmTracks, current.bgmFolders),
                    incomingTracks = result.tracks,
                    incomingFolder = null,
                )
                persistBgmPlaylist(merged, autoEnable = current.bgmTracks.isEmpty() && merged.tracks.isNotEmpty(), notice = result.warning)
            }
        }
    }

    fun addBgmFolder(treeUri: Uri) {
        viewModelScope.launch {
            bgmMutex.withLock {
                val result = withContext(Dispatchers.IO) { BgmSafHelper.importFolder(getApplication(), treeUri) }
                if (result.folder == null && result.tracks.isEmpty()) {
                    result.warning?.let { msg -> _uiState.update { it.copy(statusMessage = msg) } }
                    return@withLock
                }
                val current = _uiState.value
                val merged = mergeBgmPlaylist(
                    existing = BgmPlaylist(current.bgmTracks, current.bgmFolders),
                    incomingTracks = result.tracks,
                    incomingFolder = result.folder,
                )
                val addedCount = merged.tracks.size - current.bgmTracks.size
                val notice = result.warning ?: "已从文件夹添加 $addedCount 首背景音乐"
                persistBgmPlaylist(merged, autoEnable = current.bgmTracks.isEmpty() && merged.tracks.isNotEmpty(), notice = notice)
            }
        }
    }

    fun refreshBgmFolders() {
        viewModelScope.launch {
            bgmMutex.withLock {
                val current = _uiState.value
                if (current.bgmFolders.isEmpty()) return@withLock
                val (updated, warning) = withContext(Dispatchers.IO) {
                    val app = getApplication<Application>()
                    val existingByUri = current.bgmTracks.associateBy { it.uri }
                    val standalone = current.bgmTracks.filter { it.treeUri == null }
                    val scanned = ArrayList<BgmTrack>()
                    val failedFolders = ArrayList<String>()
                    for (folder in current.bgmFolders) {
                        runCatching { BgmSafHelper.scanFolder(app, Uri.parse(folder.uri)) }
                            .onSuccess { list ->
                                list.forEach { t ->
                                    val prev = existingByUri[t.uri]
                                    scanned.add(
                                        if (prev != null) t.copy(id = prev.id, volumePercent = prev.volumePercent)
                                        else t,
                                    )
                                }
                            }
                            .onFailure {
                                // 扫描失败时保留该文件夹既有曲目与音量设置，避免临时权限失效清空列表。
                                failedFolders.add(folder.displayName)
                                scanned.addAll(current.bgmTracks.filter { it.treeUri == folder.uri })
                            }
                    }
                    val playlist = BgmPlaylist(tracks = standalone + scanned, folders = current.bgmFolders)
                    val msg = if (failedFolders.isNotEmpty()) {
                        "以下文件夹缺少读取权限或无法访问：${failedFolders.joinToString("、")}，请重新授权"
                    } else {
                        "已刷新文件夹，当前共 ${playlist.tracks.size} 首背景音乐"
                    }
                    playlist to msg
                }
                persistBgmPlaylist(updated, autoEnable = false, notice = warning)
            }
        }
    }

    fun setBgmTrackVolume(trackId: String, volumePercent: Int) {
        val clamped = volumePercent.coerceIn(BgmTrack.VOLUME_RANGE)
        val current = _uiState.value
        val updatedTracks = current.bgmTracks.map { if (it.id == trackId) it.copy(volumePercent = clamped) else it }
        _uiState.update { it.copy(bgmTracks = updatedTracks) }
        syncBgmCoordinator()
        viewModelScope.launch {
            bgmMutex.withLock {
                val latest = _uiState.value
                withContext(Dispatchers.IO) {
                    runCatching { bgmRepository.save(BgmPlaylist(latest.bgmTracks, latest.bgmFolders)) }
                }.onFailure { error ->
                    _uiState.update { it.copy(statusMessage = "背景音乐音量保存失败：${error.message ?: error.javaClass.simpleName}") }
                }
            }
        }
    }

    fun removeBgmTrack(trackId: String) {
        viewModelScope.launch {
            bgmMutex.withLock {
                val current = _uiState.value
                val updated = BgmPlaylist(
                    tracks = current.bgmTracks.filterNot { it.id == trackId },
                    folders = current.bgmFolders,
                )
                persistBgmPlaylist(updated, autoEnable = false, notice = null)
            }
        }
    }

    fun restoreBgmTrack(track: BgmTrack, index: Int) {
        viewModelScope.launch {
            bgmMutex.withLock {
                val current = _uiState.value
                if (current.bgmTracks.any { it.id == track.id || it.uri == track.uri }) return@withLock
                val restored = current.bgmTracks.toMutableList()
                restored.add(index.coerceIn(0, restored.size), track)
                persistBgmPlaylist(BgmPlaylist(restored, current.bgmFolders), autoEnable = false, notice = "已恢复《${track.displayName}》")
            }
        }
    }

    fun clearBgmPlaylist() {
        BgmCoordinator.stopPreview()
        viewModelScope.launch {
            bgmMutex.withLock {
                persistBgmPlaylist(BgmPlaylist(), autoEnable = false, notice = "已清空背景音乐列表")
            }
        }
    }

    fun recheckBgmPermissions() {
        val current = _uiState.value
        val missing = BgmSafHelper.missingPermissionUris(getApplication(), BgmPlaylist(current.bgmTracks, current.bgmFolders))
        _uiState.update { it.copy(bgmMissingPermissionUris = missing) }
    }

    fun toggleBgmPlayback(trackId: String? = null) {
        val bgmState = BgmCoordinator.state.value
        val sameTrack = trackId == null || bgmState.currentTrackId == trackId
        if (bgmState.independent.active) {
            val pause = sameTrack && bgmState.independent == IndependentBgm.PLAYING
            BgmCoordinator.setIndependent(getApplication(), if (pause) IndependentBgm.PAUSED else IndependentBgm.PLAYING, trackId)
        } else if (bgmState.isPreview && sameTrack) {
            BgmCoordinator.stopPreview()
        } else {
            BgmCoordinator.startPreview(getApplication(), trackId)
        }
    }

    fun nextBgmTrack() = BgmCoordinator.nextTrack(getApplication())

    fun previousBgmTrack() = BgmCoordinator.previousTrack(getApplication())

    private fun mergeBgmPlaylist(
        existing: BgmPlaylist,
        incomingTracks: List<BgmTrack>,
        incomingFolder: app.noveltts.data.config.BgmFolder?,
    ): BgmPlaylist {
        val byUri = LinkedHashMap<String, BgmTrack>()
        existing.tracks.forEach { byUri[it.uri] = it }
        incomingTracks.forEach { incoming ->
            val prev = byUri[incoming.uri]
            byUri[incoming.uri] = if (prev != null) {
                incoming.copy(id = prev.id, volumePercent = prev.volumePercent)
            } else {
                incoming
            }
        }
        val folders = if (incomingFolder == null) existing.folders
        else (existing.folders.filterNot { it.uri == incomingFolder.uri } + incomingFolder)
        return BgmPlaylist(tracks = byUri.values.toList(), folders = folders)
    }

    private suspend fun persistBgmPlaylist(playlist: BgmPlaylist, autoEnable: Boolean, notice: String?) {
        val saved = withContext(Dispatchers.IO) { runCatching { bgmRepository.save(playlist) } }.getOrElse { error ->
            _uiState.update { it.copy(statusMessage = "背景音乐列表保存失败：${error.message ?: error.javaClass.simpleName}") }
            return
        }
        val missing = BgmSafHelper.missingPermissionUris(getApplication(), saved)
        if (autoEnable && !settings.bgmEnabled) {
            settings.bgmEnabled = true
        }
        val enabledNow = settings.bgmEnabled
        _uiState.update { state ->
            state.copy(
                bgmEnabled = enabledNow,
                bgmTracks = saved.tracks,
                bgmFolders = saved.folders,
                bgmMissingPermissionUris = missing,
                statusMessage = notice ?: state.statusMessage,
            )
        }
        BgmCoordinator.clearError()
        syncBgmCoordinator()
    }

    private fun syncBgmCoordinator() {
        val state = _uiState.value
        BgmCoordinator.syncConfig(
            getApplication(), state.bgmEnabled, state.bgmVolume, state.bgmPlayMode,
            state.bgmTracks, rememberPosition = state.bgmRememberPosition,
        )
    }

    fun editForward(draft: ForwardDraft?) {
        _uiState.update { state -> state.copy(forwardDraft = draft?.takeUnless { it == state.savedForward }) }
    }

    fun toggleForward(enabled: Boolean) = applyForwardConfig(_uiState.value.forwardToggle(enabled), false)

    fun applyForwardParameters() {
        val state = _uiState.value
        val draft = state.forwardDraft ?: return
        applyForwardConfig(draft.config(state.forwardRunning), true)
    }

    private fun applyForwardConfig(config: ForwardConfig, parameters: Boolean) {
        if (_uiState.value.forwardApplying || ForwardController.state.value.applying) return
        _uiState.update { it.copy(forwardApplying = true, forwardError = null) }
        viewModelScope.launch {
            ForwardController.apply(getApplication(), config).onSuccess { runtime ->
                val message = when {
                    parameters && !runtime.running -> "监听参数已保存"
                    runtime.running -> "HTTP 转发已监听 ${runtime.host}:${runtime.port}"
                    else -> "HTTP 转发已停止"
                }
                _uiState.update { it.copy(forwardEnabled = config.enabled, forwardPort = config.port,
                    forwardBind = config.host, forwardToken = config.token, statusMessage = message,
                    forwardDraft = when {
                        parameters -> null
                        it.forwardDraft?.token == it.forwardToken -> it.forwardDraft.copy(token = config.token)
                        else -> it.forwardDraft
                    }, forwardApplying = false) }
            }.onFailure { error ->
                _uiState.update { it.copy(forwardApplying = false, forwardError =
                    ForwardController.state.value.error ?: error.message ?: "转发设置未生效") }
            }
        }
    }
    private fun refreshForwardServer() { ForwardController.startConfigured(getApplication()) }
    fun legadoJson(): String = app.noveltts.forward.LegadoIntegration.configJson(ForwardController.configured(getApplication()))
    suspend fun exportLegadoTo(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching { writeJsonTo(uri, legadoJson()); "已导出阅读朗读配置，包含本机访问令牌" }
    }
    suspend fun saveVoiceOverride(id: String, draft: app.noveltts.data.voicepack.VoiceOverride,
        expected: app.noveltts.data.voicepack.VoiceOverride?): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching { voiceOverrides.save(id, draft, expected); VoicePackEvents.notifyChanged(getApplication()); refreshAll() }
    }
    suspend fun curateVoices(
        voices: List<VoiceDescriptor>,
        patch: app.noveltts.data.voicepack.VoiceCurationPatch,
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            app.noveltts.data.voicepack.VoiceCurationRepository(getApplication()).apply(voices, patch).also {
                if (it > 0) refreshAll()
            }
        }
    }

    fun recoverVoiceOverrides() {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { voiceOverrides.recoverBackup(); VoicePackEvents.notifyChanged(getApplication()) } }
            refreshAll()
            _uiState.update { it.copy(statusMessage = result.exceptionOrNull()?.message ?: "音色配置备份已恢复") }
        }
    }
    fun resetVoiceOverrides() {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { voiceOverrides.resetCorrupt() } }
            if (result.isSuccess) VoicePackEvents.notifyChanged(getApplication())
            refreshAll()
            _uiState.update { it.copy(statusMessage = result.exceptionOrNull()?.message ?: "音色配置已重置，原文件已保留") }
        }
    }
    fun backupFileName(): String = dataOperations.backupFileName()

    /** 导出到 SAF 选定的文件；失败以 Result 返回，由 UI 提示。 */
    suspend fun exportBackupTo(uri: Uri, includeSensitive: Boolean): Result<String> = dataOperations.exportBackupTo(uri, includeSensitive)

    /** 第一步：读取并校验备份文件，算出冲突预览。 */
    suspend fun prepareBackupRestore(uri: Uri): Result<BackupRestorePreview> = dataOperations.prepareBackupRestore(uri)

    /**
     * 第二步：按预览策略合并，两个规则文件一起原子还原，成功后可选恢复设置与敏感凭据。
     */
    fun applyBackupRestore(
        preview: BackupRestorePreview, strategy: RuleImportStrategy, applySettings: Boolean = true,
        applyCredentials: Boolean = false, voiceMapping: Map<String, String> = emptyMap(),
        keepMissingVoices: Boolean = false, repairCorrupt: Boolean = false,
    ): Result<String> = dataOperations.applyBackupRestore(preview, strategy, applySettings, applyCredentials, voiceMapping, keepMissingVoices, repairCorrupt)

    fun saveReadingProfile(name: String): Result<String> = dataOperations.saveReadingProfile(name)
    fun deleteReadingProfile(profile: ReadingProfile): Result<String> = dataOperations.deleteReadingProfile(profile)
    fun previewReadingProfile(profile: ReadingProfile): ProfileSwitchPreview = dataOperations.previewReadingProfile(profile)
    fun applyReadingProfile(preview: ProfileSwitchPreview, mapping: Map<String, String>, dropMissingGroups: Boolean): Result<String> = dataOperations.applyReadingProfile(preview, mapping, dropMissingGroups)
    fun refreshRecoveryCandidates() = dataOperations.refreshRecoveryCandidates()
    fun restoreRuleCandidate(candidate: RuleRecoveryCandidate): Result<String> = dataOperations.restoreRuleCandidate(candidate)
    fun refreshCacheUsage() = cacheOperations.refreshCacheUsage()

    /** 只删 *.mp3 / *.tmp 与 audiocache 下的 *.pcm；语音包、spool 与 SharedPreferences 不在删除范围内。 */
    fun clearCache() = cacheOperations.clearCache()

    private fun saveIntSetting(
        value: Int,
        range: IntRange,
        setter: (Int) -> Unit,
        render: (MainUiState, Int) -> MainUiState,
    ) {
        val clamped = value.coerceIn(range)
        setter(clamped)
        _uiState.update { render(it, clamped) }
    }

    private fun saveBoolSetting(
        value: Boolean,
        setter: (Boolean) -> Unit,
        render: (MainUiState, Boolean) -> MainUiState,
    ) {
        setter(value)
        _uiState.update { render(it, value) }
    }

    private fun writeJsonTo(uri: Uri, json: String) = configurationFiles.writeJsonTo(uri, json)

    private fun loadBaseState(): MainUiState = MainUiState(
        appVersion = appVersionName,
        isPaused = readingPreferences.contains("readingSnapshot"),
        playbackError = readingPreferences.contains("readingSnapshot") && preferences.getBoolean("readingError", false),
        currentSegmentIndex = preferences.getInt("readingIndex", -1),
        totalSegments = preferences.getInt("readingTotal", 0),
        text = textPreferences.getString(KEY_LAST_TEXT, "").orEmpty().ifBlank { DEFAULT_TEST_TEXT },
        speed = preferences.getInt(KEY_SPEED, 50),
        volume = preferences.getInt(KEY_VOLUME, 50),
        pitch = preferences.getInt(KEY_PITCH, 25),
        packSpeedMultiplier = settings.packSpeedMultiplier,
        onlineServiceSpeedMultiplier = settings.onlineServiceSpeedMultiplier,
        keepAwake = settings.keepAwake,
        builtInRoles = settings.builtInRoles(),
        globalControlsExpanded = preferences.getBoolean(KEY_GLOBAL_CONTROLS_EXPANDED, false),
        systemVoiceId = settings.systemVoice,
        punctuationFilter = settings.punctuationFilter,
        unattributedPolicy = UnattributedPolicy.fromStorage(settings.unattributedDialogue),

        edgeEndpoint = settings.edgeEndpoint,
        logVerbosity = LogVerbosity.fromStorage(settings.logVerbosity),
        logDiskMiB = settings.logDiskMiB,
        themeMode = ThemeMode.fromStorage(settings.themeMode),
        themeColor = app.noveltts.data.settings.ThemeColor.fromStorage(settings.themeColor),
        pureBlackDark = settings.pureBlackDark,
        catalogUrl = preferences.getString(KEY_CATALOG_URL, "").orEmpty(),
    )

    private fun updateSlider(
        key: String,
        value: Int,
        transform: (MainUiState, Int) -> MainUiState,
    ) {
        rulesRepository.withConfigurationLock { preferences.edit().putInt(key, value).apply() }
        _uiState.update { transform(it, value) }
    }

    fun checkAppUpdate() {
        if (_uiState.value.updateChecking) return
        val version = _uiState.value.appVersion
        _uiState.update { it.copy(updateChecking = true) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { updateChecker.check(version) }
            val checkedAt = java.time.LocalTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
            _uiState.update {
                it.copy(
                    updateChecking = false,
                    updateResult = result,
                    updateCheckedAt = checkedAt,
                )
            }
        }
    }

    private companion object {
        const val TAG = "MainViewModel"
        const val KEY_LAST_TEXT = "lastText"

        /** 首次打开时预填的测试段落：旁白 + 两段中文引号对话，便于导入语音包后立刻试听。 */
        private const val DEFAULT_TEST_TEXT = """傍晚的风掠过屋檐，远处的铃声一阵一阵。
「你终于来了。」她抬起头，眼睛里映着最后一缕霞光。
他没有回答，只是把手里的灯往前递了递。
「走吧，天要黑了。」"""
        const val KEY_SPEED = "speed"
        const val KEY_VOLUME = "volume"
        const val KEY_PITCH = "pitch"
        const val KEY_GLOBAL_CONTROLS_EXPANDED = "globalControlsExpanded"

        const val KEY_CATALOG_URL = "catalogUrl"
        const val PREF_UPDATE_ETAG = "updateCheckEtag"
        const val PREF_UPDATE_BODY = "updateCheckBody"
    }
}
