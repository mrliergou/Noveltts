package app.noveltts.ui.rules

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
import app.noveltts.data.config.RulesKind
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.ReplacementScope
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.Badge
import app.noveltts.ui.common.ConfirmDialog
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

    ManagedRulesPage(
        kind = RulesKind.REPLACEMENT,
        title = "替换规则",
        showTitle = false,
        description = "标点与多音字替换 · 支持 YAML / ZIP / JSON",
        emptyMessage = "还没有替换规则\n导入 YAML、ZIP 或 JSON，批量调整标点与多音字；也可以点「新增」手动添加。",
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
    ) { rule ->
        ReplacementRowContent(
            rule = rule,
            targetMissing = rule.scope == ReplacementScope.ROLE && state.roles.none { it.id == rule.targetRoleId },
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
private fun ReplacementRowContent(rule: ReplacementRule, targetMissing: Boolean) {
    if (targetMissing) {
        Badge(text = "目标角色缺失 · 已跳过", highlight = true)
        Text("原角色引用已保留，请编辑并重新绑定角色。", style = MaterialTheme.typography.labelSmall, color = Muted)
    }
    Text(
        text = (if (rule.isRegex) "查找（正则）  " else "查找  ") + rule.find,
        style = MaterialTheme.typography.bodySmall,
        color = Muted,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    Text(text = "替换  " + rule.replaceWith.ifEmpty { "（删除匹配内容）" },
        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (rule.importSourceName.isNotBlank()) Text(
        text = "来源：" + rule.importSourceName,
        style = MaterialTheme.typography.bodySmall,
        color = Muted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
