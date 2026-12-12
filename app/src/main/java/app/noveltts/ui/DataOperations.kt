package app.noveltts.ui

import android.app.Application
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.noveltts.data.backup.BackupCredentials
import app.noveltts.data.backup.BackupManager
import app.noveltts.data.backup.BackupSettings
import app.noveltts.data.backup.BackupRestorePreview
import app.noveltts.data.backup.ConfigurationRecovery
import app.noveltts.data.config.ReadingProfile
import app.noveltts.data.config.BookRolesRepository
import app.noveltts.domain.BookLibrary
import app.noveltts.data.config.ReadingProfiles
import app.noveltts.data.config.ProfileSwitchPreview
import app.noveltts.data.config.RuleRecoveryCandidate
import app.noveltts.data.config.RulesImport
import app.noveltts.data.config.RuleImportStrategy
import app.noveltts.data.config.RulesRepository
import app.noveltts.data.online.OnlineServiceStore
import app.noveltts.data.settings.SettingsStore
import app.noveltts.ui.theme.ThemeMode
import app.noveltts.data.voicepack.VoiceOverrides
import app.noveltts.data.voicepack.VoicePackEvents
import app.noveltts.domain.RuleGroup
import java.io.File

internal class ConfigurationFiles(private val application: Application) {
    fun importFileName(uri: Uri): String = application.contentResolver.query(
        uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null,
    )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        ?.takeIf { it.isNotBlank() } ?: "导入规则"

    fun readBackupText(uri: Uri): String {
        val stream = application.contentResolver.openInputStream(uri) ?: throw IllegalStateException("无法读取所选文件")
        return stream.use { BackupManager.readText(it) }
    }

    fun readImportText(uri: Uri): String {
        val stream = application.contentResolver.openInputStream(uri) ?: throw IllegalStateException("无法读取所选文件")
        return stream.use { RulesImport.readText(it) }
    }

    fun readReplacementImportText(uri: Uri): String {
        val stream = application.contentResolver.openInputStream(uri) ?: throw IllegalStateException("无法读取所选文件")
        return stream.use { RulesImport.readReplacementText(it) }
    }

    fun writeJsonTo(uri: Uri, json: String) {
        val stream = application.contentResolver.openOutputStream(uri, "wt") ?: throw IllegalStateException("无法写入所选文件")
        stream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
    }
}

internal class ConfigurationTransaction(
    private val application: Application,
    private val rulesRepository: RulesRepository,
    private val bookRepository: BookRolesRepository,
    private val voiceOverrides: VoiceOverrides,
    private val settings: SettingsStore,
) {
    fun run(apply: () -> Unit) = rulesRepository.withConfigurationLock {
        settings.flush()
        val settingsBefore = settings.snapshot()
        val credentialsBefore = settings.credentialSnapshot()
        val shared = File(application.applicationInfo.dataDir, "shared_prefs")
        ConfigurationRecovery.transaction(application).run(
            rulesRepository.transactionFiles() + bookRepository.files() + voiceOverrides.files() +
                OnlineServiceStore(application).files() + listOf(
                    File(shared, "noveltts.xml"),
                    File(shared, "noveltts.xml.bak"),
                    File(shared, "noveltts.secrets.xml"),
                    File(shared, "noveltts.secrets.xml.bak"),
                ),
            rollbackMemory = {
                settings.commitValues(settingsBefore, replace = true)
                settings.restoreCredentialSnapshot(credentialsBefore)
            },
            apply = apply,
        )
    }
}

internal class DataOperations(
    private val application: Application,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val _uiState: MutableStateFlow<MainUiState>,
    private val preferences: android.content.SharedPreferences,
    private val rulesRepository: RulesRepository,
    private val bookRepository: BookRolesRepository,
    private val voiceOverrides: VoiceOverrides,
    private val settings: SettingsStore,
    private val refreshAll: () -> Unit,
    private val transaction: ConfigurationTransaction,
    private val files: ConfigurationFiles,
) {
    private fun transactionalConfiguration(action: () -> Unit) = transaction.run(action)
    private fun writeJsonTo(uri: Uri, json: String) = files.writeJsonTo(uri, json)
    private fun readBackupText(uri: Uri) = files.readBackupText(uri)
    fun backupFileName(): String = BackupManager.exportFileName()

    fun backupJson(includeSensitive: Boolean): String = rulesRepository.withConfigurationLock { BackupManager.exportJson(
        roleSet = rulesRepository.loadRoles(),
        replacementSet = rulesRepository.loadReplacements(),
        settings = BackupSettings.snapshot(settings),
        appVersion = application.let { app ->
            app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
        },
        voiceOverrides = voiceOverrides.load(),
        profiles = ReadingProfiles.decode(preferences.getString(ReadingProfiles.KEY, null)),
        bookLibrary = bookRepository.load(),
        onlineServices = app.noveltts.data.online.OnlineServiceStore(application).load(),
        genderHints = rulesRepository.loadGenderHints(),
        voiceHints = _uiState.value.voices.associate { it.systemName to it.displayName },
        credentials = if (includeSensitive) {
            BackupCredentials(settings.license(), settings.forwardToken)
        } else {
            null
        },
    ) }

    suspend fun exportBackupTo(uri: Uri, includeSensitive: Boolean): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val state = _uiState.value
                writeJsonTo(uri, backupJson(includeSensitive))
                buildString {
                    append("已导出备份：角色 ")
                    append(state.roles.size)
                    append(" 条、替换 ")
                    append(state.replacements.size)
                    append(" 条、设置 ")
                    append(BackupSettings.snapshot(settings).size)
                    append(" 项")
                    append("、书籍 "); append(state.bookLibrary.books.size); append(" 本")
                    append("、在线服务预设（不含 API Key）")
                    append(if (includeSensitive) "（包含许可证与访问令牌）" else "（不含许可证与访问令牌）")
                }
            }
        }

    suspend fun prepareBackupRestore(uri: Uri): Result<BackupRestorePreview> =
        withContext(Dispatchers.IO) {
            runCatching {
                val parsed = BackupManager.parse(readBackupText(uri))
                val state = _uiState.value
                rulesRepository.withConfigurationLock { BackupManager.previewRestore(
                    backup = parsed,
                    currentRoleGroups = state.roleGroups,
                    currentRoles = state.roles,
                    currentReplacementGroups = state.replacementGroups,
                    currentReplacements = state.replacements,
                    bookRevision = runCatching { bookRepository.load().revision }.getOrNull(),
                    bookFingerprint = bookRepository.recoveryFingerprint(),
                    serviceFingerprint = app.noveltts.data.online.OnlineServiceStore(application).fingerprint(),
                ) }
            }
        }

    fun applyBackupRestore(
        preview: BackupRestorePreview, strategy: RuleImportStrategy, applySettings: Boolean = true,
        applyCredentials: Boolean = false, voiceMapping: Map<String, String> = emptyMap(),
        keepMissingVoices: Boolean = false, repairCorrupt: Boolean = false,
    ): Result<String> = runCatching {
        val state = _uiState.value
        check(repairCorrupt || (state.rolesLoadError == null && state.replacementsLoadError == null && state.profilesLoadError == null)) {
            "现有配置无法读取，请勾选使用备份修复，或先从本机备份恢复" }
        val usable = state.usableVoices.map { it.systemName }.toSet()
        check(voiceMapping.values.all { it in usable }) { "映射音色已不可用，请重新选择" }
        val mapped = BackupManager.remapVoices(preview, voiceMapping)
        check(keepMissingVoices || BackupManager.missingVoiceIds(mapped, usable, applySettings).isEmpty()) { "请先映射缺失音色，或选择保留缺失引用" }
        val roles = RulesImport.mergeRoles(mapped.roles, state.roleSet, strategy)
        val roleIds = mapped.roles.entries.associate { entry ->
            entry.rule.id to if (strategy == RuleImportStrategy.REPLACE_ALL) entry.rule.id else
                (state.roles.firstOrNull { it.id == entry.rule.id } ?: state.roles.firstOrNull { it.name.trim() == entry.rule.name.trim() })?.id.orEmpty().ifBlank { entry.rule.id }
        }
        val replacementPreview = mapped.replacements.copy(entries = mapped.replacements.entries.map { entry ->
            entry.copy(rule = entry.rule.copy(targetRoleId = roleIds[entry.rule.targetRoleId] ?: entry.rule.targetRoleId)) })
        val replacements = RulesImport.mergeReplacements(replacementPreview, state.replacementSet, strategy)
        fun groupMap(source: List<RuleGroup>, current: List<RuleGroup>): Map<String, String> = source.associate { group ->
            group.id to if (strategy == RuleImportStrategy.REPLACE_ALL) group.id else
                (current.firstOrNull { it.id == group.id } ?: current.firstOrNull { it.name.trim() == group.name.trim() })?.id.orEmpty().ifBlank { group.id }
        }
        val roleGroupMap = groupMap(mapped.roles.groups, state.roleGroups)
        val replacementGroupMap = groupMap(mapped.replacements.groups, state.replacementGroups)
        val incomingProfiles = mapped.backup.profiles.map { profile -> profile.copy(
            roleGroups = profile.roleGroups.map { roleGroupMap[it] ?: it }, replacementGroups = profile.replacementGroups.map { replacementGroupMap[it] ?: it }) }
        val profiles = if (!mapped.backup.includesProfiles) state.readingProfiles else if (strategy == RuleImportStrategy.REPLACE_ALL) incomingProfiles else {
            val combined = state.readingProfiles.toMutableList()
            incomingProfiles.forEach { profile ->
                val index = combined.indexOfFirst { it.id == profile.id || it.name.trim() == profile.name.trim() }
                if (index < 0) combined += profile
                else if (strategy == RuleImportStrategy.OVERWRITE) combined[index] = profile.copy(id = combined[index].id)
            }
            combined.toList()
        }
        val encodedProfiles = ReadingProfiles.encode(profiles)
        transactionalConfiguration {
            mapped.backup.bookLibrary?.let { incoming ->
                check(mapped.bookFingerprint == bookRepository.recoveryFingerprint()) { "书籍配置已变化，请重新预览备份" }
                val current = runCatching { bookRepository.load() }
                check(current.isSuccess || repairCorrupt) { "书籍配置无法读取，请先确认使用备份修复" }
                check(current.getOrNull()?.revision == mapped.bookRevision) { "书籍配置已变化，请重新预览备份" }
                bookRepository.restore(BookRolesRepository.merge(current.getOrDefault(BookLibrary()), incoming, strategy),
                    mapped.bookRevision, repairCorrupt = current.isFailure && repairCorrupt)
            }
            if (!repairCorrupt) {
                check(mapped.roles.baseFingerprint == RulesImport.rolesFingerprint(rulesRepository.loadRoles()) &&
                    mapped.replacements.baseFingerprint == RulesImport.replacementsFingerprint(rulesRepository.loadReplacements())) {
                    "现有规则已变化，请重新导入备份并核对预览；未写入任何配置"
                }
            }
            val mergedGenderHints = mapped.backup.genderHints?.let { incoming ->
                val currentHints = if (repairCorrupt) runCatching { rulesRepository.loadGenderHints() }.getOrDefault(app.noveltts.domain.GenderHintSet())
                else rulesRepository.loadGenderHints()
                BackupManager.mergeGenderHints(currentHints, incoming, strategy)
            }
            rulesRepository.restoreAll(roles, replacements, mergedGenderHints)
            if (applySettings) {
                mapped.backup.onlineServices?.let { incoming ->
                    app.noveltts.data.online.OnlineServiceStore(application).restore(
                        incoming, strategy, mapped.serviceFingerprint, repairCorrupt)
                }
                applyBackupSettings(mapped.backup.settings)
                mapped.backup.voiceOverrides?.let { incoming ->
                    val current = if (repairCorrupt) runCatching { voiceOverrides.load() }.getOrDefault(emptyMap()) else voiceOverrides.load()
                    voiceOverrides.restore(when (strategy) {
                        RuleImportStrategy.REPLACE_ALL -> incoming
                        RuleImportStrategy.SKIP -> incoming + current
                        RuleImportStrategy.OVERWRITE -> current + incoming
                    })
                }
            }
            if (applyCredentials) mapped.backup.credentials?.let { credentials ->
                credentials.license?.let(settings::setLicense)
                credentials.forwardToken?.let { settings.commitValues(mapOf("forwardToken" to it)) }
            }
            if (mapped.backup.includesProfiles && (incomingProfiles.isNotEmpty() || strategy == RuleImportStrategy.REPLACE_ALL))
                settings.commitValues(mapOf(ReadingProfiles.KEY to encodedProfiles, "activeProfileId" to ""))
        }
        VoicePackEvents.notifyChanged(application)
        refreshAll()
        refreshRecoveryCandidates()
        val message = "已还原：角色 ${roles.items.size} 条、替换 ${replacements.items.size} 条、阅读方案 ${profiles.size} 个；" +
            (if (mapped.backup.bookLibrary == null) "本机书籍保留" else "书籍已按所选策略合并")
        _uiState.update { it.copy(statusMessage = message) }
        message
    }

    fun saveReadingProfile(name: String): Result<String> = runCatching { rulesRepository.withConfigurationLock {
        val state = _uiState.value
        check(state.profilesLoadError == null) { "阅读方案存储不可读，请先恢复" }
        val label = name.trim().take(60)
        require(label.isNotBlank()) { "请填写方案名称" }
        require(state.readingProfiles.none { it.name == label }) { "已有同名方案" }
        val profile = ReadingProfile(name = label, narratorVoice = state.narratorVoiceId, dialogueVoice = state.dialogueVoiceId,
            systemVoice = state.systemVoiceId, roleGroups = state.roleGroups.filter { it.enabled }.map { it.id },
            replacementGroups = state.replacementGroups.filter { it.enabled }.map { it.id }, speed = state.speed, pitch = state.pitch, volume = state.volume,
            punctuationFilter = state.punctuationFilter, silenceMs = state.silenceBetweenSegmentsMs, maxSegmentChars = state.maxSegmentChars,
            voiceHints = state.voices.associate { it.systemName to it.displayName },
            groupHints = (state.roleGroups + state.replacementGroups).associate { it.id to it.name },
            narratorRate = state.builtInRoles.narrator.rate, narratorPitch = state.builtInRoles.narrator.pitch,
            narratorVolume = state.builtInRoles.narrator.volume, dialogueRate = state.builtInRoles.dialogue.rate,
            dialoguePitch = state.builtInRoles.dialogue.pitch, dialogueVolume = state.builtInRoles.dialogue.volume)
        val profiles = state.readingProfiles + profile
        settings.commitValues(mapOf(ReadingProfiles.KEY to ReadingProfiles.encode(profiles)))
        _uiState.update { it.copy(readingProfiles = profiles) }
        "已保存方案「$label」"
    } }

    fun deleteReadingProfile(profile: ReadingProfile): Result<String> = runCatching { rulesRepository.withConfigurationLock {
        val state = _uiState.value
        check(state.profilesLoadError == null) { "阅读方案存储不可读，请先恢复" }
        val profiles = state.readingProfiles.filterNot { it.id == profile.id }
        val activeId = state.activeProfileId.takeUnless { it == profile.id }.orEmpty()
        settings.commitValues(mapOf(ReadingProfiles.KEY to ReadingProfiles.encode(profiles), "activeProfileId" to activeId))
        _uiState.update { it.copy(readingProfiles = profiles, activeProfileId = activeId) }
        "已删除方案「${profile.name}」"
    } }

    fun previewReadingProfile(profile: ReadingProfile): ProfileSwitchPreview = ReadingProfiles.preview(profile,
        _uiState.value.voices, _uiState.value.roleGroups, _uiState.value.replacementGroups)

    fun applyReadingProfile(preview: ProfileSwitchPreview, mapping: Map<String, String>, dropMissingGroups: Boolean): Result<String> = runCatching {
        val state = _uiState.value
        check(state.rolesLoadError == null && state.replacementsLoadError == null) { "规则文件不可读，请先恢复" }
        val mapped = preview.profile.remapVoices(mapping)
        val fresh = ReadingProfiles.preview(mapped, state.voices, state.roleGroups, state.replacementGroups)
        check(fresh.missingVoices.isEmpty()) { "请先映射缺失音色" }
        check(dropMissingGroups || (fresh.missingRoleGroups.isEmpty() && fresh.missingReplacementGroups.isEmpty())) { "请确认忽略已删除的分组" }
        val saved = mapped.copy(roleGroups = mapped.roleGroups.filter { id -> state.roleGroups.any { it.id == id } },
            replacementGroups = mapped.replacementGroups.filter { id -> state.replacementGroups.any { it.id == id } })
        transactionalConfiguration {
            val currentRoles = rulesRepository.loadRoles()
            val currentReplacements = rulesRepository.loadReplacements()
            check(dropMissingGroups || (saved.roleGroups.all { id -> currentRoles.groups.any { it.id == id } } &&
                saved.replacementGroups.all { id -> currentReplacements.groups.any { it.id == id } })) { "分组已变化，请重新预览阅读方案" }
            rulesRepository.restoreAll(currentRoles.copy(groups = currentRoles.groups.map { it.copy(enabled = it.id in saved.roleGroups) }),
                currentReplacements.copy(groups = currentReplacements.groups.map { it.copy(enabled = it.id in saved.replacementGroups) }))
            settings.commitValues(mapOf("narratorVoice" to saved.narratorVoice, "dialogueVoice" to saved.dialogueVoice, "systemVoice" to saved.systemVoice,
                KEY_SPEED to saved.speed, KEY_PITCH to saved.pitch, KEY_VOLUME to saved.volume,
                "punctuationFilter" to saved.punctuationFilter, "silenceBetweenSegmentsMs" to saved.silenceMs,
                "maxSegmentChars" to saved.maxSegmentChars, "activeProfileId" to saved.id,
                ReadingProfiles.KEY to ReadingProfiles.encode(state.readingProfiles.map { if (it.id == saved.id) saved else it }))
                + SettingsStore.builtInMultiplierValues(saved.builtInRoles))
        }
        refreshAll()
        _uiState.update { it.copy(speed = saved.speed, pitch = saved.pitch, volume = saved.volume) }
        ("已切换为「${saved.name}」" + if (state.isSpeaking) "，当前朗读继续使用原计划" else "")
            .also { message -> _uiState.update { it.copy(statusMessage = message) } }
    }

    fun refreshRecoveryCandidates() { scope.launch {
        val candidates = withContext(Dispatchers.IO) { rulesRepository.recoveryCandidates() }
        _uiState.update { it.copy(recoveryCandidates = candidates) }
    } }

    fun restoreRuleCandidate(candidate: RuleRecoveryCandidate): Result<String> = runCatching {
        transactionalConfiguration { rulesRepository.restoreCandidate(candidate) }
        refreshAll(); refreshRecoveryCandidates()
        "已从本机备份恢复 ${candidate.ruleCount} 条规则"
    }

    private fun applyBackupSettings(values: Map<String, Any>) {
        settings.commitValues(BackupSettings.normalize(values))
        _uiState.update { it.copy(themeMode = ThemeMode.fromStorage(settings.themeMode),
            themeColor = app.noveltts.data.settings.ThemeColor.fromStorage(settings.themeColor)) }
    }

    private companion object {
        const val KEY_SPEED = "speed"
        const val KEY_PITCH = "pitch"
        const val KEY_VOLUME = "volume"
    }
}
