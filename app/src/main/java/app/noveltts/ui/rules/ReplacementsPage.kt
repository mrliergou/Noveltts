package app.noveltts.ui.rules

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noveltts.data.config.RulesKind
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.ReplacementScope
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.Badge
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ReplacementsPage(state: MainUiState, viewModel: MainViewModel) {
    var editor by remember {
        mutableStateOf<RuleEditorTarget?>(
            viewModel.replacementDraft()?.let {
                RuleEditorTarget.Replacement(it.rule, it.rule.groupId, it.newGroupName, true, it.fields, it.expected)
            },
        )
    }
    var pendingDelete by remember { mutableStateOf<ReplacementRule?>(null) }
    val groups = remember(state.replacementGroups) { sortedRuleGroups(state.replacementGroups) }
    val roleNames = remember(state.roles) { state.roles.associate { it.id to it.name } }

    ManagedRulesPage(
        kind = RulesKind.REPLACEMENT,
        title = "替换规则",
        showTitle = false,
        description = "朗读替换",
        emptyMessage = "暂无替换规则 · 朗读保留原文",
        emptyActionLabel = "新建替换规则",
        loadError = state.replacementsLoadError,
        rawGroups = state.replacementGroups,
        rules = state.replacements,
        viewModel = viewModel,
        idOf = ReplacementRule::id,
        nameOf = ReplacementRule::name,
        groupIdOf = ReplacementRule::groupId,
        sortIndexOf = ReplacementRule::sortIndex,
        enabledOf = ReplacementRule::enabled,
        sourceOf = ReplacementRule::importSourceName,
        matchesQuery = { rule, needle, groupNames ->
            rule.name.contains(needle, ignoreCase = true) ||
                (rule.scope == ReplacementScope.ROLE && roleNames[rule.targetRoleId]?.contains(needle, ignoreCase = true) == true) ||
                rule.find.contains(needle, ignoreCase = true) ||
                rule.replaceWith.contains(needle, ignoreCase = true) ||
                rule.importSourceName.contains(needle, ignoreCase = true) ||
                (groupNames[rule.groupId] ?: "").contains(needle, ignoreCase = true)
        },
        prepareImport = viewModel::prepareReplacementImport,
        applyImport = viewModel::applyReplacementImport,
        onCreate = { firstGroupId -> editor = RuleEditorTarget.Replacement(rule = null, groupId = firstGroupId) },
        onEdit = { rule, groupId -> editor = RuleEditorTarget.Replacement(rule, groupId) },
        onToggle = viewModel::toggleReplacement,
        onDelete = { pendingDelete = it },
        bannerContent = {
            if (state.replacementsLoadError == null) item(key = "replacement-scope") {
                Text(
                    "纠音、跳读与角色台词替换 · 所有书共用，保留原文",
                    style = MaterialTheme.typography.bodySmall, color = Muted,
                )
            }
            if (state.replacementsLoadError == null && state.replacements.isEmpty()) {
                item(key = "replacement-example") {
                    InsetGroupedSection(
                        title = "示例 · 仅限全局角色「老周」",
                        contentPadding = PaddingValues(16.dp),
                    ) {
                        Text("原文　老周说：「我这就来。」", color = Muted, style = MaterialTheme.typography.bodyMedium)
                        Text("朗读　老周说：「俺这就来。」", color = Ink, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        },
    ) { rule ->
        ReplacementRowContent(
            rule = rule,
            targetName = roleNames[rule.targetRoleId],
        )
    }

    editor?.let { target ->
        RuleEditorSheet(
            target = target,
            groups = groups,
            voices = state.voices,
            roles = state.roles,
            onDismiss = { viewModel.stopPreview(); editor = null },
            onSaveRole = { _, _ -> false },
            onSaveReplacement = { rule, newGroup ->
                val saved = withContext(Dispatchers.IO) { viewModel.saveReplacement(rule, newGroup, (target as? RuleEditorTarget.Replacement)?.expected) }
                if (saved) { viewModel.clearRuleDraft(RulesKind.REPLACEMENT); viewModel.stopPreview(); editor = null }
                saved
            },
            onTestRole = { text, rule, all -> withContext(Dispatchers.Default) { viewModel.testRoleMatch(text, rule, all) } },
            onTestReplacement = { text, rule, all -> withContext(Dispatchers.Default) { viewModel.testReplacements(text, rule, all) } },
            onPreviewVoice = viewModel::previewVoice,
            onStopPreview = viewModel::stopPreview,
            onRoleDraftChange = { _, _, _, _ -> },
            onReplacementDraftChange = viewModel::rememberReplacementDraft,
            onDiscardDraft = { viewModel.clearRuleDraft(RulesKind.REPLACEMENT) },
        )
    }

    pendingDelete?.let { rule ->
        ConfirmDialog(
            title = "删除替换规则",
            message = "确定删除「${rule.name}」？此操作不可撤销。",
            dangerous = true,
            onConfirm = {
                viewModel.deleteReplacement(rule)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

@Composable
private fun ReplacementRowContent(rule: ReplacementRule, targetName: String?) {
    if (rule.scope == ReplacementScope.ROLE && targetName == null) {
        Badge(text = "目标角色缺失 · 已跳过", highlight = true)
        Text("原角色引用已保留，请编辑并重新绑定角色。", style = MaterialTheme.typography.labelSmall, color = Muted)
    } else {
        Text(
            text = replacementScopeLabel(rule.scope, targetName),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    Text(
        text = (if (rule.isRegex) "正则　" else "原文　") + rule.find,
        style = MaterialTheme.typography.bodySmall,
        color = Muted,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    Text(text = "朗读　" + rule.replaceWith.ifEmpty { "跳过这段文字" },
        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (rule.importSourceName.isNotBlank()) Text(
        text = "来源：" + rule.importSourceName,
        style = MaterialTheme.typography.bodySmall,
        color = Muted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

internal fun replacementScopeLabel(scope: ReplacementScope, targetName: String?): String = when (scope) {
    ReplacementScope.ALL -> "全文"
    ReplacementScope.NARRATION -> "仅旁白"
    ReplacementScope.DIALOGUE -> "仅对话"
    ReplacementScope.ROLE -> "全局角色 · ${targetName ?: "目标已失效"}"
}
