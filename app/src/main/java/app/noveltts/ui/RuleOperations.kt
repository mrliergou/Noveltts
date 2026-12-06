package app.noveltts.ui

import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
    private val _uiState: UiStateAccess<RulesUiState>,
    private val preferences: android.content.SharedPreferences,
    private val rulesRepository: RulesRepository,
    private val refreshPreview: () -> Unit,
    private val files: ConfigurationFiles,
) {
    private val ruleWriteMutex = Mutex()
    private fun enqueueRuleChange(action: () -> Unit) {
        scope.launch { ruleWriteMutex.withLock { withContext(Dispatchers.IO) { action() } } }
    }
    private fun writeJsonTo(uri: Uri, json: String) = files.writeJsonTo(uri, json)
    private fun readImportText(uri: Uri) = files.readImportText(uri)
    suspend fun saveConfiguredRole(rule: RoleRule, isNew: Boolean, expected: RoleRule? = null): Result<RoleRule> = scope.async {
        runCatching {
            check(_uiState.value.rolesLoadError == null) { "角色规则文件无法读取，请先恢复" }
            withContext(Dispatchers.Default) { RuleValidation.roleError(rule) }?.let { error(it) }
            if (isNew) require(rule.voiceIds.all { id -> _uiState.value.usableVoices.any { it.systemName == id } }) {
                "请选择可用音色"
            }
            val saved = withContext(Dispatchers.IO) { rulesRepository.upsertRole(rule, requireUniqueName = isNew, expected = expected) }
            _uiState.update { it.copy(roleGroups = saved.groups, roles = saved.items,
                statusMessage = "角色规则「${rule.name}」已保存") }
            refreshPreview()
            saved.items.first { it.id == rule.id }
        }
    }.await()

    fun removeRolePreservingReplacements(roleId: String): Result<String> = runCatching {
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

    fun testReplacements(text: String, draft: ReplacementRule? = null, includeSaved: Boolean = true): String {
        val state = _uiState.value
        val rules = if (draft == null) state.replacements else
            (if (includeSaved) state.replacements.filterNot { it.id == draft.id } else emptyList()) +
                draft.copy(enabled = if (includeSaved) draft.enabled else true)
        val result = app.noveltts.domain.RuleRuntime.preview { TextPipeline.build(
        text = text,
        narratorVoiceId = null,
        dialogueVoiceId = null,
        roles = state.roles,
        replacements = rules,
        filterPurePunctuation = false,
        roleGroups = state.roleGroups,
        replacementGroups = if (includeSaved) state.replacementGroups else emptyList(),
    ) }
        return buildString {
            append(result.segments.joinToString("\n") { it.text })
            result.replacements.forEach { append("\n${it.ruleName}：${it.before} → ${it.after}") }
            result.issues.forEach { append("\n${it.message}") }
        }
    }

    fun rememberRoleDraft(rule: RoleRule, newGroupName: String, fields: Map<String, String>, expected: RoleRule?) {
        runCatching { rulesRepository.withConfigurationLock { preferences.edit().putString("roleDraft", RuleDrafts.encodeRole(rule, _uiState.value.roleGroups, newGroupName, fields, expected))
            .putString("roleDraftGroup", newGroupName).apply() } }
            .onFailure { error -> _uiState.update { it.copy(statusMessage = "草稿保存失败：${error.message}") } }
    }

    fun rememberReplacementDraft(rule: ReplacementRule, newGroupName: String, fields: Map<String, String>, expected: ReplacementRule?) {
        runCatching { rulesRepository.withConfigurationLock { preferences.edit().putString("replacementDraft", RuleDrafts.encodeReplacement(rule, _uiState.value.replacementGroups, newGroupName, fields, expected))
            .putString("replacementDraftGroup", newGroupName).apply() } }
            .onFailure { error -> _uiState.update { it.copy(statusMessage = "草稿保存失败：${error.message}") } }
    }

    fun roleDraft(): RuleEditorDraft<RoleRule>? = rulesRepository.withConfigurationLock { runCatching {
        val text = preferences.getString("roleDraft", null) ?: return@withConfigurationLock null
        RuleDrafts.readRole(text, preferences.getString("roleDraftGroup", "").orEmpty())
    }.onFailure { _uiState.update { it.copy(statusMessage = "角色草稿无法读取，原数据已保留") } }.getOrNull() }

    fun replacementDraft(): RuleEditorDraft<ReplacementRule>? = rulesRepository.withConfigurationLock { runCatching {
        val text = preferences.getString("replacementDraft", null) ?: return@withConfigurationLock null
        RuleDrafts.readReplacement(text, preferences.getString("replacementDraftGroup", "").orEmpty())
    }.onFailure { _uiState.update { it.copy(statusMessage = "替换草稿无法读取，原数据已保留") } }.getOrNull() }

    fun clearRuleDraft(kind: RulesKind) {
        val key = if (kind == RulesKind.ROLE) "roleDraft" else "replacementDraft"
        rulesRepository.withConfigurationLock { preferences.edit().remove(key).remove(key + "Group").apply() }
    }

    private fun mutateRoles(message: String, change: (RuleSet<RoleRule>) -> RuleSet<RoleRule>): Boolean = try {
        val saved = RuleMutations(rulesRepository).roles(change)
        _uiState.update { it.copy(roleGroups = saved.groups, roles = saved.items, statusMessage = message) }
        refreshPreview()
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

    fun saveRoleGroup(group: RuleGroup) {
        val base = _uiState.value.roleGroups.firstOrNull { it.id == group.id }
        enqueueRuleChange { mutateRoles("角色分组已保存") { RuleMutations.saveGroup(it, group, base) } }
    }

    fun deleteRoleGroup(group: RuleGroup) = enqueueRuleChange {
        mutateRoles("分组已删除，规则已移到默认分组") { current ->
            check(group.id != RuleGroup.DEFAULT_ID) { "默认分组不能删除" }
            current.copy(groups = current.groups.filterNot { it.id == group.id }, items = current.items.map {
                if (it.groupId == group.id) it.copy(groupId = RuleGroup.DEFAULT_ID) else it
            })
        }
    }

    fun saveReplacementGroup(group: RuleGroup) {
        val base = _uiState.value.replacementGroups.firstOrNull { it.id == group.id }
        enqueueRuleChange { mutateReplacements("替换分组已保存") { RuleMutations.saveGroup(it, group, base) } }
    }

    fun deleteReplacementGroup(group: RuleGroup) = enqueueRuleChange {
        mutateReplacements("分组已删除，规则已移到默认分组") { current ->
            check(group.id != RuleGroup.DEFAULT_ID) { "默认分组不能删除" }
            current.copy(groups = current.groups.filterNot { it.id == group.id }, items = current.items.map {
                if (it.groupId == group.id) it.copy(groupId = RuleGroup.DEFAULT_ID) else it
            })
        }
    }

    fun moveRole(ruleId: String, targetGroupId: String, targetIndex: Int) {
        val ordered = _uiState.value.roles.filter { it.groupId == targetGroupId }.sortedBy { it.sortIndex }
        val anchor = RuleMutations.anchor(ordered.map { it.id }, ruleId, targetIndex) ?: return
        enqueueRuleChange { mutateRoles("角色顺序已保存") { RuleMutations.move(it, ruleId, targetGroupId, anchor.id, anchor.after,
            RoleRule::id, RoleRule::groupId, RoleRule::sortIndex) { item, group, rank -> item.copy(groupId = group, sortIndex = rank) } } }
    }

    fun moveReplacement(ruleId: String, targetGroupId: String, targetIndex: Int) {
        val ordered = _uiState.value.replacements.filter { it.groupId == targetGroupId }.sortedBy { it.sortIndex }
        val anchor = RuleMutations.anchor(ordered.map { it.id }, ruleId, targetIndex) ?: return
        enqueueRuleChange { mutateReplacements("替换顺序已保存") { RuleMutations.move(it, ruleId, targetGroupId, anchor.id, anchor.after,
            ReplacementRule::id, ReplacementRule::groupId, ReplacementRule::sortIndex) { item, group, rank -> item.copy(groupId = group, sortIndex = rank) } } }
    }

    fun rulesExportJson(): String = RulesImport.exportRoles(RuleSet(_uiState.value.roleGroups, _uiState.value.roles))

    fun replacementsExportJson(): String =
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
                val text = readImportText(uri)
                rulesRepository.withConfigurationLock {
                    val current = rulesRepository.loadReplacements()
                    RulesImport.previewReplacements(text, current.groups, current.items)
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
        }
        result
    } }

    suspend fun applyReplacementImport(preview: RulesImportPreview<ReplacementRule>, strategy: RuleImportStrategy): Result<RulesImportApplyResult<ReplacementRule>> = withContext(Dispatchers.IO) { runCatching {
        val result = RuleMutations(rulesRepository).applyReplacements(preview, strategy)
        if (result is RulesImportApplyResult.Applied) {
            val saved = result.configuration
            _uiState.update { it.copy(replacementGroups = saved.groups, replacements = saved.items,
                statusMessage = "导入完成，当前共 ${saved.items.size} 条替换规则") }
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
        ).pipeline }
        if (result.segments.isEmpty()) return "没有可测试的片段。"
        val matched = result.segments.mapIndexed { index, segment ->
            "第 ${index + 1} 段「${segment.text.take(30)}」→ ${segment.roleName ?: if (segment.isDialogue) "默认对话" else "旁白"} · ${voiceName(segment.voiceId)}" +
                " · ${speakerExplanation(segment)}" + (if (segment.attribution?.uncertain == true) "（不确定）" else "") +
                (segment.fallbackReason?.let { "\n$it" } ?: "")
        }
        if (matched.isEmpty()) {
            return "没有命中角色规则，对话会使用「对话音色」。" +
                result.issues.joinToString("") { "\n${it.message}" }
        }
        return matched.joinToString("\n") + result.issues.joinToString("") { "\n${it.message}" }
    }

    private fun voiceName(voiceId: String?): String {
        if (voiceId.isNullOrBlank()) return "未选择音色"
        return _uiState.value.voices.firstOrNull { it.systemName == voiceId }?.displayName ?: voiceId
    }

    private companion object {
        const val TAG = "RuleOperations"
    }
}
