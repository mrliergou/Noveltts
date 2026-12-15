package app.noveltts.ui

import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import app.noveltts.data.config.RulesImport
import app.noveltts.data.config.RuleDrafts
import app.noveltts.data.config.RuleEditorDraft
import app.noveltts.data.config.RulesImportPreview
import app.noveltts.data.config.RuleImportStrategy
import app.noveltts.data.config.RulesKind
import app.noveltts.data.config.RuleMutations
import app.noveltts.data.config.RulesImportApplyResult
import app.noveltts.data.config.RulesRepository
import app.noveltts.data.config.RulesStoreException
import app.noveltts.domain.GenderHintMatch
import app.noveltts.domain.GenderHintMatcher
import app.noveltts.domain.GenderHintRule
import app.noveltts.domain.GenderHintSet
import app.noveltts.domain.ReplacementScope
import app.noveltts.domain.RoleMatchScope
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleGroup
import app.noveltts.domain.RuleSet
import app.noveltts.domain.SynthesisPlanBuilder
import app.noveltts.domain.TextPipeline
import app.noveltts.domain.RoleAliases
import app.noveltts.domain.RuleValidation

internal class RuleOperations(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val _uiState: MutableStateFlow<MainUiState>,
    private val preferences: android.content.SharedPreferences,
    private val rulesRepository: RulesRepository,
    private val refreshPreview: () -> Unit,
    private val refreshGenderHints: (GenderHintSet) -> Unit,
    private val files: ConfigurationFiles,
) {
    private val ruleWriteMutex = Mutex()
    private fun enqueueRuleChange(action: () -> Unit) {
        scope.launch { ruleWriteMutex.withLock { withContext(Dispatchers.IO) { action() } } }
    }
    private fun writeJsonTo(uri: Uri, json: String) = files.writeJsonTo(uri, json)
    private fun readImportText(uri: Uri) = files.readImportText(uri)

    private fun removeRolePreservingReplacements(roleId: String): Result<String> = runCatching {
        val (saved, role, linked) = rulesRepository.withConfigurationLock {
            val current = rulesRepository.loadRoles()
            val role = current.items.firstOrNull { it.id == roleId } ?: error("角色不存在")
            val linked = rulesRepository.loadReplacements().items.count {
                it.scope == ReplacementScope.ROLE && it.targetRoleId == roleId
            }
            val saved = RuleMutations(rulesRepository).roles { it.copy(items = it.items.filterNot { rule -> rule.id == roleId }) }
            Triple(saved, role, linked)
        }
        val message = "已删除角色「${role.name}」" + if (linked > 0) "，保留 $linked 条定向替换规则，重新绑定后生效" else ""
        _uiState.update { it.copy(roleGroups = saved.groups, roles = saved.items, statusMessage = message) }
        refreshPreview()
        refreshGenderHints(_uiState.value.genderHints)
        message
    }

    fun saveRole(rule: RoleRule, newGroup: RuleGroup? = null, expected: RoleRule? = null): Boolean {
        RuleValidation.roleError(rule)?.let { error ->
            _uiState.update { it.copy(statusMessage = error) }; return false
        }
        val loadError = _uiState.value.rolesLoadError
        if (loadError != null) {
            _uiState.update { it.copy(statusMessage = "角色规则文件无法读取，已阻止保存：$loadError") }
            return false
        }
        val saved = try {
            rulesRepository.upsertRole(rule, newGroup = newGroup, expected = expected, requireNew = expected == null)
        } catch (error: RulesStoreException) {
            Log.w(TAG, "saveRole failed", error)
            _uiState.update { it.copy(statusMessage = "角色规则保存失败：${error.message}") }
            return false
        }
        _uiState.update { it.copy(roleGroups = saved.groups, roles = saved.items,
            statusMessage = "角色规则「${rule.name}」已保存") }
        refreshPreview()
        refreshGenderHints(_uiState.value.genderHints)
        return true
    }

    fun migrateRolesToAuto() = enqueueRuleChange {
        mutateRoles("角色匹配方式已更新") { current ->
            current.copy(items = current.items.map {
                if (RoleAliases.canSwitchToAuto(it)) it.copy(matchScope = RoleMatchScope.AUTO) else it
            })
        }
    }

    fun deleteRole(rule: RoleRule) = enqueueRuleChange {
        removeRolePreservingReplacements(rule.id).onFailure { error ->
            _uiState.update { it.copy(statusMessage = "删除失败：${error.message}") }
        }
    }

    fun toggleRole(rule: RoleRule, enabled: Boolean) = enqueueRuleChange {
        mutateRoles("角色启停状态已保存") { current ->
            check(current.items.any { it.id == rule.id }) { "角色已删除，请刷新后重试" }
            current.copy(items = current.items.map { if (it.id == rule.id) it.copy(enabled = enabled) else it })
        }
    }

    fun saveReplacement(rule: ReplacementRule, newGroup: RuleGroup? = null, expected: ReplacementRule? = null): Boolean {
        RuleValidation.replacementError(rule)?.let { error ->
            _uiState.update { it.copy(statusMessage = error) }; return false
        }
        val loadError = _uiState.value.replacementsLoadError
        if (loadError != null) {
            _uiState.update { it.copy(statusMessage = "替换规则文件无法读取，已阻止保存：$loadError") }
            return false
        }
        val saved = try {
            rulesRepository.upsertReplacement(rule, newGroup, expected = expected)
        } catch (error: RulesStoreException) {
            Log.w(TAG, "saveReplacement failed", error)
            _uiState.update { it.copy(statusMessage = "替换规则保存失败：${error.message}") }
            return false
        }
        _uiState.update { it.copy(replacementGroups = saved.groups, replacements = saved.items,
            statusMessage = "替换规则「${rule.name}」已保存") }
        refreshPreview()
        return true
    }

    fun deleteReplacement(rule: ReplacementRule) = enqueueRuleChange {
        mutateReplacements("替换规则已删除") { current ->
            check(current.items.any { it.id == rule.id }) { "规则已删除，请刷新后重试" }
            current.copy(items = current.items.filterNot { it.id == rule.id })
        }
    }

    fun toggleReplacement(rule: ReplacementRule, enabled: Boolean) = enqueueRuleChange {
        mutateReplacements("替换规则启停状态已保存") { current ->
            check(current.items.any { it.id == rule.id }) { "规则已删除，请刷新后重试" }
            current.copy(items = current.items.map { if (it.id == rule.id) it.copy(enabled = enabled) else it })
        }
    }

    fun toggleReplacementGroupItems(groupId: String, enabled: Boolean) = enqueueRuleChange {
        mutateReplacements(if (enabled) "组内规则已全部启用" else "组内规则已全部停用") { current ->
            check(current.groups.any { it.id == groupId }) { "分组已删除，请刷新后重试" }
            current.copy(
                groups = current.groups.map { if (it.id == groupId && enabled) it.copy(enabled = true) else it },
                items = current.items.map { if (it.groupId == groupId) it.copy(enabled = enabled) else it },
            )
        }
    }

    fun testReplacements(text: String, draft: ReplacementRule? = null, includeSaved: Boolean = true): String {
        val state = _uiState.value
        val rules = if (draft == null) state.replacements else
            (if (includeSaved) state.replacements.filterNot { it.id == draft.id } else emptyList()) +
                draft.copy(enabled = if (includeSaved) draft.enabled else true)
        val result = app.noveltts.domain.RuleRuntime.preview { TextPipeline.build(
            text = text,
            builtInRoles = app.noveltts.domain.BuiltInRoleSettings(),
            roles = state.roles,
            replacements = rules,
            filterPurePunctuation = false,
            roleGroups = state.roleGroups,
            cueWords = state.bookLibrary.cues?.words ?: app.noveltts.domain.CueWords.DEFAULT,
            replacementGroups = if (includeSaved) state.replacementGroups else emptyList(),
        ) }
        return buildString {
            append(result.segments.joinToString("\n") { it.text })
            result.replacements.forEach { append("\n${it.ruleName}：${it.before} → ${it.after}") }
            result.issues.forEach { append("\n${it.message}") }
        }
    }

    private val roleDraftGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val replacementDraftGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    fun rememberRoleDraft(rule: RoleRule, newGroupName: String, fields: Map<String, String>, expected: RoleRule?) {
        val generation = roleDraftGeneration.get()
        val groups = _uiState.value.roleGroups
        scope.launch(Dispatchers.IO) {
            runCatching {
                rulesRepository.withConfigurationLock {
                    if (roleDraftGeneration.get() != generation) return@withConfigurationLock
                    preferences.edit().putString("roleDraft", RuleDrafts.encodeRole(rule, groups, newGroupName, fields, expected)).apply()
                }
            }.onFailure { error -> _uiState.update { it.copy(statusMessage = "草稿保存失败：${error.message}") } }
        }
    }

    fun rememberReplacementDraft(rule: ReplacementRule, newGroupName: String, fields: Map<String, String>, expected: ReplacementRule?) {
        val generation = replacementDraftGeneration.get()
        val groups = _uiState.value.replacementGroups
        scope.launch(Dispatchers.IO) {
            runCatching {
                rulesRepository.withConfigurationLock {
                    if (replacementDraftGeneration.get() != generation) return@withConfigurationLock
                    preferences.edit().putString("replacementDraft", RuleDrafts.encodeReplacement(rule, groups, newGroupName, fields, expected)).apply()
                }
            }.onFailure { error -> _uiState.update { it.copy(statusMessage = "草稿保存失败：${error.message}") } }
        }
    }

    fun roleDraft(): RuleEditorDraft<RoleRule>? = rulesRepository.withConfigurationLock { runCatching {
        val text = preferences.getString("roleDraft", null) ?: return@withConfigurationLock null
        RuleDrafts.readRole(text)
    }.onFailure { _uiState.update { it.copy(statusMessage = "角色草稿无法读取，原数据已保留") } }.getOrNull() }

    fun replacementDraft(): RuleEditorDraft<ReplacementRule>? = rulesRepository.withConfigurationLock { runCatching {
        val text = preferences.getString("replacementDraft", null) ?: return@withConfigurationLock null
        RuleDrafts.readReplacement(text)
    }.onFailure { _uiState.update { it.copy(statusMessage = "替换草稿无法读取，原数据已保留") } }.getOrNull() }

    fun clearRuleDraft(kind: RulesKind) {
        val key = if (kind == RulesKind.ROLE) {
            roleDraftGeneration.incrementAndGet()
            "roleDraft"
        } else {
            replacementDraftGeneration.incrementAndGet()
            "replacementDraft"
        }
        scope.launch(Dispatchers.IO) {
            rulesRepository.withConfigurationLock { preferences.edit().remove(key).apply() }
        }
    }

    private fun mutateRoles(message: String, change: (RuleSet<RoleRule>) -> RuleSet<RoleRule>): Boolean = try {
        val saved = RuleMutations(rulesRepository).roles(change)
        _uiState.update { it.copy(roleGroups = saved.groups, roles = saved.items, statusMessage = message) }
        refreshPreview()
        refreshGenderHints(_uiState.value.genderHints)
        true
    } catch (error: Exception) {
        _uiState.update { it.copy(statusMessage = "保存失败：${error.message}") }
        false
    }

    private fun mutateReplacements(message: String, change: (RuleSet<ReplacementRule>) -> RuleSet<ReplacementRule>): Boolean = try {
        val saved = RuleMutations(rulesRepository).replacements(change)
        _uiState.update { it.copy(replacementGroups = saved.groups, replacements = saved.items, statusMessage = message) }
        refreshPreview()
        true
    } catch (error: Exception) {
        _uiState.update { it.copy(statusMessage = "保存失败：${error.message}") }
        false
    }

    fun saveGroup(kind: RulesKind, group: RuleGroup) {
        when (kind) {
            RulesKind.ROLE -> {
                val base = _uiState.value.roleGroups.firstOrNull { it.id == group.id }
                enqueueRuleChange { mutateRoles("角色分组已保存") { RuleMutations.saveGroup(it, group, base) } }
            }
            RulesKind.REPLACEMENT -> {
                val base = _uiState.value.replacementGroups.firstOrNull { it.id == group.id }
                enqueueRuleChange { mutateReplacements("替换分组已保存") { RuleMutations.saveGroup(it, group, base) } }
            }
        }
    }

    fun deleteGroup(kind: RulesKind, group: RuleGroup) {
        if (group.id == RuleGroup.DEFAULT_ID) {
            _uiState.update { it.copy(statusMessage = "默认分组不能删除") }
            return
        }
        enqueueRuleChange {
            val message = "分组已删除，规则已移到默认分组"
            when (kind) {
                RulesKind.ROLE -> mutateRoles(message) { current ->
                    current.copy(
                        groups = current.groups.filterNot { it.id == group.id },
                        items = current.items.map { if (it.groupId == group.id) it.copy(groupId = RuleGroup.DEFAULT_ID) else it },
                    )
                }
                RulesKind.REPLACEMENT -> mutateReplacements(message) { current ->
                    current.copy(
                        groups = current.groups.filterNot { it.id == group.id },
                        items = current.items.map { if (it.groupId == group.id) it.copy(groupId = RuleGroup.DEFAULT_ID) else it },
                    )
                }
            }
        }
    }

    fun moveRule(kind: RulesKind, ruleId: String, targetGroupId: String, targetIndex: Int) {
        when (kind) {
            RulesKind.ROLE -> {
                val ordered = _uiState.value.roles.filter { it.groupId == targetGroupId }.sortedBy { it.sortIndex }
                val anchor = RuleMutations.anchor(ordered.map { it.id }, ruleId, targetIndex) ?: return
                enqueueRuleChange {
                    mutateRoles("角色顺序已保存") {
                        RuleMutations.move(it, ruleId, targetGroupId, anchor.id, anchor.after,
                            RoleRule::id, RoleRule::groupId, RoleRule::sortIndex) { item, group, rank -> item.copy(groupId = group, sortIndex = rank) }
                    }
                }
            }
            RulesKind.REPLACEMENT -> {
                val ordered = _uiState.value.replacements.filter { it.groupId == targetGroupId }.sortedBy { it.sortIndex }
                val anchor = RuleMutations.anchor(ordered.map { it.id }, ruleId, targetIndex) ?: return
                enqueueRuleChange {
                    mutateReplacements("替换顺序已保存") {
                        RuleMutations.move(it, ruleId, targetGroupId, anchor.id, anchor.after,
                            ReplacementRule::id, ReplacementRule::groupId, ReplacementRule::sortIndex) { item, group, rank -> item.copy(groupId = group, sortIndex = rank) }
                    }
                }
            }
        }
    }

    private fun rulesExportJson(): String = RulesImport.exportRoles(RuleSet(_uiState.value.roleGroups, _uiState.value.roles))

    private fun replacementsExportJson(): String =
        RulesImport.exportReplacements(RuleSet(_uiState.value.replacementGroups, _uiState.value.replacements))

    fun exportFileName(kind: RulesKind): String = RulesImport.exportFileName(kind)

    suspend fun exportRulesTo(uri: Uri, kind: RulesKind): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val (json, count) = when (kind) {
                RulesKind.ROLE -> rulesExportJson() to _uiState.value.roles.size
                RulesKind.REPLACEMENT -> replacementsExportJson() to _uiState.value.replacements.size
            }
            writeJsonTo(uri, json)
            "已导出 $count 条${kind.label}"
        }.also { result -> _uiState.update { it.copy(statusMessage = result.getOrElse { error -> "导出失败：${error.message}" }) } }
    }

    suspend fun prepareRoleImport(uri: Uri): Result<RulesImportPreview<RoleRule>> = withContext(Dispatchers.IO) {
        runCatching {
            val text = readImportText(uri)
            rulesRepository.withConfigurationLock {
                val current = rulesRepository.loadRoles()
                RulesImport.previewRoles(text, current.groups, current.items)
            }
        }
    }

    suspend fun prepareReplacementImport(uri: Uri): Result<RulesImportPreview<ReplacementRule>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val text = files.readReplacementImportText(uri)
                rulesRepository.withConfigurationLock {
                    val current = rulesRepository.loadReplacements()
                    RulesImport.previewReplacements(text, current.groups, current.items, sourceName = files.importFileName(uri))
                }
            }
        }

    suspend fun applyRoleImport(preview: RulesImportPreview<RoleRule>, strategy: RuleImportStrategy): Result<RulesImportApplyResult<RoleRule>> = withContext(Dispatchers.IO) { runCatching {
        val result = RuleMutations(rulesRepository).applyRoles(preview, strategy)
        if (result is RulesImportApplyResult.Applied) {
            val saved = result.configuration
            _uiState.update { it.copy(roleGroups = saved.groups, roles = saved.items,
                statusMessage = "导入完成，当前共 ${saved.items.size} 条角色规则") }
            refreshPreview()
            refreshGenderHints(_uiState.value.genderHints)
        }
        result
    } }

    suspend fun applyReplacementImport(preview: RulesImportPreview<ReplacementRule>, strategy: RuleImportStrategy): Result<RulesImportApplyResult<ReplacementRule>> = withContext(Dispatchers.IO) { runCatching {
        val result = RuleMutations(rulesRepository).applyReplacements(preview, strategy)
        if (result is RulesImportApplyResult.Applied) {
            val saved = result.configuration
            _uiState.update { it.copy(replacementGroups = saved.groups, replacements = saved.items,
                statusMessage = result.report.summary) }
            refreshPreview()
        }
        result
    } }

    fun testRoleMatch(text: String, draft: RoleRule? = null, includeSaved: Boolean = true): String {
        if (text.isBlank()) return "请输入测试文本"
        val state = _uiState.value
        val rules = if (draft == null) state.roles else
            (if (includeSaved) state.roles.filterNot { it.id == draft.id } else emptyList()) +
                draft.copy(enabled = if (includeSaved) draft.enabled else true)
        val result = app.noveltts.domain.RuleRuntime.preview { SynthesisPlanBuilder.build(
            text = text,
            builtInRoles = state.builtInRoles,
            roles = RuleSet(if (includeSaved) state.roleGroups else emptyList(), rules),
            replacements = state.replacementSet,
            filterPurePunctuation = false,
            voices = state.voices,
            unattributedPolicy = state.unattributedPolicy,
            cueWords = state.bookLibrary.cues?.words ?: app.noveltts.domain.CueWords.DEFAULT,
        ).pipeline }
        if (result.segments.isEmpty()) return "没有可测试的片段。"
        val matched = result.segments.mapIndexed { index, segment ->
            "第 ${index + 1} 段「${segment.text.take(30)}」→ ${segment.roleName ?: if (segment.isDialogue) "默认对话" else "旁白"} · ${voiceName(segment.voiceId)}" +
                " · ${speakerExplanation(segment)}" + (if (segment.attribution?.uncertain == true) "（不确定）" else "") +
                (segment.fallbackReason?.let { "\n$it" } ?: "")
        }
        return matched.joinToString("\n") + result.issues.joinToString("") { "\n${it.message}" }
    }

    private fun voiceName(voiceId: String?): String {
        if (voiceId.isNullOrBlank()) return "未选择音色"
        return _uiState.value.voices.firstOrNull { it.systemName == voiceId }?.displayName ?: voiceId
    }

    fun saveGenderHintRule(rule: GenderHintRule, expected: GenderHintRule? = null): Boolean {
        RuleValidation.genderRuleError(rule)?.let { error ->
            _uiState.update { it.copy(statusMessage = error) }; return false
        }
        val loadError = _uiState.value.genderHintsLoadError
        if (loadError != null) {
            _uiState.update { it.copy(statusMessage = "性别提示规则文件无法读取，已阻止保存：$loadError") }
            return false
        }
        val saved = try {
            rulesRepository.upsertGenderHint(rule, expected = expected)
        } catch (error: Exception) {
            _uiState.update { it.copy(statusMessage = "性别提示规则保存失败：${error.message}") }
            return false
        }
        _uiState.update { it.copy(genderHints = saved, genderHintsLoadError = null, statusMessage = "性别提示规则「${rule.name}」已保存") }
        refreshGenderHints(saved)
        return true
    }

    fun deleteGenderHintRule(id: String) = enqueueRuleChange {
        mutateGenderHints("性别提示规则已删除") { rulesRepository.deleteGenderHint(id) }
    }

    fun toggleGenderHintRule(id: String, enabled: Boolean) = enqueueRuleChange {
        mutateGenderHints("性别提示规则状态已保存") { rulesRepository.toggleGenderHint(id, enabled) }
    }

    fun moveGenderHintRule(id: String, delta: Int) = enqueueRuleChange {
        mutateGenderHints("性别提示规则顺序已保存") { rulesRepository.moveGenderHint(id, delta) }
    }

    fun setBuiltinGenderHintEnabled(enabled: Boolean) = enqueueRuleChange {
        mutateGenderHints(if (enabled) "已启用默认兜底规则" else "已停用默认兜底规则") {
            rulesRepository.setBuiltinGenderHintEnabled(enabled)
        }
    }

    fun restoreDefaultGenderHints() = enqueueRuleChange {
        mutateGenderHints("已恢复默认兜底规则") { rulesRepository.setBuiltinGenderHintEnabled(true) }
    }

    fun resetCorruptGenderHints() = enqueueRuleChange {
        mutateGenderHints("已重置性别提示规则为默认配置") { rulesRepository.saveGenderHints(GenderHintSet()) }
    }

    fun testGenderHint(names: List<String>, draft: GenderHintRule? = null): GenderHintMatch? {
        val current = _uiState.value.genderHints
        val effective = if (draft == null) current else {
            val replaced = current.rules.filterNot { it.id == draft.id } + draft.copy(enabled = true)
            current.copy(rules = replaced)
        }
        return GenderHintMatcher.resolve(names, effective)
    }

    private fun mutateGenderHints(message: String, change: () -> GenderHintSet) {
        try {
            val saved = change()
            _uiState.update { it.copy(genderHints = saved, genderHintsLoadError = null, statusMessage = message) }
            refreshGenderHints(saved)
        } catch (error: Exception) {
            _uiState.update { it.copy(statusMessage = "保存失败：${error.message}") }
        }
    }

    private companion object {
        const val TAG = "RuleOperations"
    }
}
