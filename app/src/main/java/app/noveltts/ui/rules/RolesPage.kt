package app.noveltts.ui.rules

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.noveltts.data.config.RulesKind
import app.noveltts.domain.ReplacementScope
import app.noveltts.domain.RoleAliases
import app.noveltts.domain.RoleRule
import app.noveltts.domain.VoiceSelectionMode
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.Badge
import app.noveltts.ui.common.effectiveVoicePreference
import app.noveltts.ui.common.roleVoiceSummary
import app.noveltts.ui.common.voicePreferenceLabel
import app.noveltts.ui.common.voicePreferenceStatus
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.domain.GenderHintMatch
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.InsetListRow
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun RolesPage(
    state: MainUiState,
    viewModel: MainViewModel,
    onOpenGenderRules: (() -> Unit)? = null,
) {
    val editable = state.rolesLoadError == null
    var editor by remember {
        mutableStateOf<RuleEditorTarget?>(
            viewModel.roleDraft()?.let {
                RuleEditorTarget.Role(it.rule, it.rule.groupId, it.newGroupName, true, it.fields, it.expected)
            },
        )
    }
    var pendingDelete by remember { mutableStateOf<RoleRule?>(null) }
    var confirmMigrate by remember { mutableStateOf(false) }
    val legacyCount = state.roles.count(RoleAliases::canSwitchToAuto)
    val groups = remember(state.roleGroups) { sortedRuleGroups(state.roleGroups) }
    val voiceNames = remember(state.voices) { state.voices.associate { it.systemName to it.displayName } }

    ManagedRulesPage(
        kind = RulesKind.ROLE,
        title = "全局角色",
        description = "对所有小说生效；同名角色优先使用当前「配音规则」中的人物绑定。",
        emptyMessage = "还没有全局角色。未命中的对话会使用「默认对话音色」。",
        emptyActionLabel = "新建全局角色",
        loadError = state.rolesLoadError,
        rawGroups = state.roleGroups,
        rules = state.roles,
        viewModel = viewModel,
        idOf = RoleRule::id,
        nameOf = RoleRule::name,
        groupIdOf = RoleRule::groupId,
        sortIndexOf = RoleRule::sortIndex,
        enabledOf = RoleRule::enabled,
        matchesQuery = { rule, needle, groupNames ->
            rule.name.contains(needle, ignoreCase = true) ||
                rule.pattern.contains(needle, ignoreCase = true) ||
                rule.voiceIds.any { (voiceNames[it] ?: "").contains(needle, ignoreCase = true) } ||
                (groupNames[rule.groupId] ?: "").contains(needle, ignoreCase = true)
        },
        prepareImport = viewModel::prepareRoleImport,
        applyImport = viewModel::applyRoleImport,
        onCreate = { firstGroupId -> editor = RuleEditorTarget.Role(null, firstGroupId) },
        onEdit = { rule, groupId -> editor = RuleEditorTarget.Role(rule, groupId) },
        onToggle = viewModel::toggleRole,
        onDelete = { pendingDelete = it },
        bannerContent = {
            if (onOpenGenderRules != null) {
                item(key = "gender-hints-entry") {
                    val activeCustom = state.genderHints.rules.count { it.enabled }
                    val summary = when {
                        state.genderHintsLoadError != null -> "读取异常"
                        activeCustom > 0 && state.genderHints.builtinEnabled -> "自定义 $activeCustom 条 + 内置"
                        activeCustom > 0 -> "自定义 $activeCustom 条"
                        state.genderHints.builtinEnabled -> "内置兜底"
                        else -> "已停用"
                    }
                    InsetGroupedSection {
                        InsetListRow(
                            leadingIcon = AppIcon.PERSON,
                            title = "性别提示规则",
                            subtitle = "全局共用，为未指定偏好的角色提供选声建议",
                            trailingText = summary,
                            onClick = onOpenGenderRules,
                        )
                    }
                }
            }
            if (editable && legacyCount > 0) {
                item(key = "migrate-auto") {
                    InsetGroupedSection(contentPadding = PaddingValues(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AppIconGlyph(AppIcon.INFO, size = 18.dp, tint = Accent)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "$legacyCount 个角色仍用旧式匹配，长段落里容易读错人",
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        TextButton(onClick = { confirmMigrate = true }) { Text("全部改用自动") }
                    }
                }
            }
        },
    ) { rule ->
        RoleRowContent(rule = rule, voices = state.voices, hint = state.globalRoleHints[rule.id])
    }

    editor?.let { target ->
        RuleEditorSheet(
            target = target,
            groups = groups,
            voices = state.voices,
            roles = state.roles,
            genderHints = state.genderHints,
            onDismiss = { viewModel.stopPreview(); editor = null },
            onSaveRole = { rule, newGroup ->
                val saved = withContext(Dispatchers.IO) { viewModel.saveRole(rule, newGroup, (target as? RuleEditorTarget.Role)?.expected) }
                if (saved) { viewModel.clearRuleDraft(RulesKind.ROLE); viewModel.stopPreview(); editor = null }
                saved
            },
            onSaveReplacement = { _, _ -> false },
            onTestRole = { text, rule, all -> withContext(Dispatchers.Default) { viewModel.testRoleMatch(text, rule, all) } },
            onTestReplacement = { text, rule, all -> withContext(Dispatchers.Default) { viewModel.testReplacements(text, rule, all) } },
            onPreviewVoice = viewModel::previewVoice,
            onStopPreview = viewModel::stopPreview,
            onRoleDraftChange = viewModel::rememberRoleDraft,
            onReplacementDraftChange = { _, _, _, _ -> },
            onDiscardDraft = { viewModel.clearRuleDraft(RulesKind.ROLE) },
        )
    }

    if (confirmMigrate) {
        ConfirmDialog(
            title = "全部改用自动判断？",
            message = "将把 $legacyCount 个角色改为自动识别引号前后的说话人，保留原有音色与称呼。" +
                "依赖「老夫」「本座」等台词内自称的角色，可在编辑页单独改回「当前片段」。",
            confirmLabel = "改用自动",
            dangerous = false,
            onConfirm = {
                confirmMigrate = false
                viewModel.migrateRolesToAuto()
            },
            onDismiss = { confirmMigrate = false },
        )
    }

    pendingDelete?.let { rule ->
        val linkedCount = state.replacements.count { it.scope == ReplacementScope.ROLE && it.targetRoleId == rule.id }
        ConfirmDialog(
            title = "删除全局角色",
            message = if (linkedCount > 0) {
                "确定删除「${rule.name}」？关联的 $linkedCount 条角色专属替换规则将暂停生效，重新指定角色后恢复。"
            } else {
                "确定删除「${rule.name}」？此操作不可撤销。"
            },
            dangerous = true,
            onConfirm = {
                viewModel.deleteRole(rule)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

@Composable
private fun RoleRowContent(rule: RoleRule, voices: List<VoiceDescriptor>, hint: GenderHintMatch? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text = rule.name, fontWeight = FontWeight.SemiBold, color = Ink)
        Spacer(Modifier.width(6.dp))
        Badge(text = rule.matchMode.label, highlight = true)
        if (rule.voiceSelectionMode == VoiceSelectionMode.ROUND_ROBIN) {
            Spacer(Modifier.width(6.dp))
            Badge(text = "轮转")
        }
    }
    Text("当前声音：" + roleVoiceSummary(rule.voiceIds, rule.voiceSelectionMode, voices), style = MaterialTheme.typography.bodySmall)
    val effectivePreference = effectiveVoicePreference(rule.voicePreference, hint)
    Text(voicePreferenceLabel(rule.voicePreference, hint), style = MaterialTheme.typography.bodySmall, color = Muted)
    val active = if (rule.voiceSelectionMode == VoiceSelectionMode.ROUND_ROBIN) rule.voiceIds else rule.voiceIds.take(1)
    voicePreferenceStatus(effectivePreference, active, voices, includeNormal = false)?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = Muted)
    }
    Text("匹配：" + rule.pattern, style = MaterialTheme.typography.labelSmall, color = Muted)
}
