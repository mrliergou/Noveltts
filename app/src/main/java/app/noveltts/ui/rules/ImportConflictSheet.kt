package app.noveltts.ui.rules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.noveltts.data.config.RuleImportConflict
import app.noveltts.data.config.RuleImportEntry
import app.noveltts.data.config.RuleImportFailure
import app.noveltts.data.config.RuleImportStrategy
import app.noveltts.data.config.RulesImportPreview
import app.noveltts.data.config.RulesImportReport
import app.noveltts.ui.common.AppModalBottomSheet
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.FilterChipRow
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.launch

internal enum class ReplacementImportChoice(
    val label: String,
    val summary: String,
    val explanation: String,
    val strategy: RuleImportStrategy,
    val keepBoth: Boolean = false,
) {
    KEEP_EXISTING(
        "保留已有", "已有规则不变，本次冲突项跳过",
        "同一文件内部按分组和组内顺序处理，先保留下来的规则优先，后续冲突项跳过。",
        RuleImportStrategy.SKIP,
    ),
    USE_INCOMING(
        "使用本次", "用本次规则替换匹配的已有规则",
        "采用本次内容和条目启停状态；匹配多条旧规则时一并替换，沿用首个旧条目的分组与位置，分组开关不变。文件内部后处理的冲突项覆盖前项。",
        RuleImportStrategy.OVERWRITE,
    ),
    KEEP_ALL(
        "全部保留", "已有与本次都留下，按列表顺序执行",
        "保留各条目的启停状态，按保存后的分组和组内顺序依次替换；后面的规则处理前面替换后的文本，不保证最后导入的一定生效。",
        RuleImportStrategy.SKIP, keepBoth = true,
    );

    fun comparisonExplanation(sourceName: String, internal: Boolean): String = when (this) {
        KEEP_EXISTING -> if (internal) "文件内部先保留的规则优先，后续冲突项跳过。"
            else "保留「$sourceName」中的关联规则，跳过本次与其冲突的条目。"
        USE_INCOMING -> "优先使用本次内容替换匹配的关联规则；若本次文件还有后续冲突，后处理的内容会继续覆盖。"
        KEEP_ALL -> "这两侧规则都保留，按分组和组内顺序执行；后面的规则处理前面替换后的文本。"
    }
}

/** Only a successful write is called imported; the commit button stays reachable with thousands of rows. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> ImportConflictSheet(
    kindLabel: String,
    preview: RulesImportPreview<T>,
    nameOf: (T) -> String,
    onApply: suspend (RulesImportPreview<T>, RuleImportStrategy) -> Unit,
    onDismiss: () -> Unit,
) {
    var applying by remember { mutableStateOf(false) }
    var confirmReplace by remember { mutableStateOf(false) }
    var strategy by remember(preview) { mutableStateOf(preview.suggestedStrategy?.takeIf { it != RuleImportStrategy.REPLACE_ALL } ?: RuleImportStrategy.SKIP) }
    var keepBoth by remember(preview) { mutableStateOf(preview.keepBoth) }
    val replacementChoice = when {
        keepBoth -> ReplacementImportChoice.KEEP_ALL
        strategy == RuleImportStrategy.OVERWRITE -> ReplacementImportChoice.USE_INCOMING
        else -> ReplacementImportChoice.KEEP_EXISTING
    }
    var tab by remember(preview) { mutableStateOf(
        if (preview.compareReplacementContent) "overview"
        else if (preview.failures.isNotEmpty()) "failed" else if (preview.conflictCount > 0) "conflict" else "valid",
    ) }
    var expanded by remember(preview) { mutableStateOf(emptySet<String>()) }
    val conflictSources = remember(preview) { importConflictSources(preview.entries) }
    val busy = rememberUpdatedState(applying)
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !busy.value })
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    fun apply(selected: RuleImportStrategy) {
        if (applying) return
        applying = true
        scope.launch { try { onApply(preview.copy(keepBoth = keepBoth), selected) } finally { applying = false } }
    }
    if (confirmReplace) ConfirmDialog(
        title = "全部覆盖当前规则？",
        message = "当前全部${kindLabel}和分组将被替换，只保留本次 ${preview.entries.size} 条有效规则。${preview.failures.size} 条无效规则不会写入。",
        confirmLabel = "全部覆盖", dangerous = true,
        onConfirm = { confirmReplace = false; apply(RuleImportStrategy.REPLACE_ALL) },
        onDismiss = { confirmReplace = false },
    )
    AppModalBottomSheet(onDismissRequest = { if (!applying) onDismiss() }, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("导入$kindLabel", style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(vertical = 12.dp))
                IconButton(onClick = onDismiss, enabled = !applying) {
                    AppIconGlyph(AppIcon.CLOSE, size = 22.dp, contentDescription = "关闭导入预览")
                }
            }
            LazyColumn(Modifier.weight(1f), state = listState, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    ImportSummary("检测到 ${preview.detectedCount} 条规则",
                        "有效 ${preview.entries.size} 条 · 失败 ${preview.failures.size} 条\n${preview.sourceFormat} · 确认后保存")
                }
                if (preview.conflictCount > 0) item {
                    Text("${preview.conflictCount} 条规则存在重复或冲突", style = MaterialTheme.typography.bodyMedium)
                    if (preview.compareReplacementContent) {
                        Text("以下选择应用于本次所有重复与冲突；未冲突的有效规则照常导入。",
                            style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(vertical = 8.dp))
                        ReplacementImportChoices(replacementChoice, enabled = !applying) { choice ->
                            strategy = choice.strategy
                            keepBoth = choice.keepBoth
                        }
                    } else {
                        FilterChipRow(options = listOf(RuleImportStrategy.SKIP to "跳过冲突", RuleImportStrategy.OVERWRITE to "覆盖冲突"),
                            selected = strategy, enabled = !applying, onSelect = { strategy = it })
                        Text(if (strategy == RuleImportStrategy.OVERWRITE) "冲突的已有规则会被本次内容替换。" else "保留已有规则，只导入未冲突的条目。",
                            style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
                items(preview.warnings) { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
                item {
                    FilterChipRow(
                        options = buildList {
                            if (preview.compareReplacementContent) add("overview" to "概览")
                            add("conflict" to "重复/冲突 ${preview.conflictCount}")
                            add("failed" to "失败 ${preview.failures.size}")
                            add("valid" to "有效 ${preview.entries.size}")
                        },
                        selected = tab, onSelect = { tab = it },
                    )
                }
                when (tab) {
                    "overview" -> item {
                        Text(when {
                            preview.entries.isEmpty() -> "没有有效规则，当前配置不会改变。可在「失败」中查看原因。"
                            preview.conflictCount > 0 -> "可在「重复/冲突」中按来源查看明细与当前处理原则。选好后点击底部按钮保存；关闭预览不会导入。"
                            else -> "未发现重复或冲突。确认导入后，新朗读请求会按规则的启停状态使用。"
                        }, style = MaterialTheme.typography.bodyMedium, color = Muted)
                    }
                    "failed" -> failureItems(preview.failures, expanded, { expanded = expanded.toggle(it) })
                    "conflict" -> {
                        val conflicts = preview.entries.filter { it.conflict != RuleImportConflict.NONE }
                        if (conflictSources.size > 1) item { Text("按本次条目统计，一条可涉及多个来源；来源数不能直接相加。", style = MaterialTheme.typography.bodySmall, color = Muted) }
                        conflictSources.forEachIndexed { sourceIndex, source ->
                            val sourceKey = "source:$sourceIndex"
                            item(key = sourceKey) {
                                ImportDisclosure(source.name, "内容重复 ${source.duplicateCount} 条 · 内容不同 ${source.changedCount} 条",
                                    sourceKey in expanded, onToggle = { expanded = expanded.toggle(sourceKey) })
                            }
                            if (sourceKey in expanded) source.entries.forEachIndexed { index, entry ->
                                val entryKey = "$sourceKey:entry:$index"
                                val changed = entry.matches.any { it.conflict != RuleImportConflict.SAME_CONTENT }
                                item(key = entryKey) {
                                    ImportDisclosure("第 ${entry.position} 条 · ${nameOf(entry.rule)}",
                                        "${entry.groupName} · ${if (changed) "内容不同" else "内容重复"}", entryKey in expanded,
                                        onToggle = { expanded = expanded.toggle(entryKey) }, nested = true)
                                }
                                if (entryKey in expanded) {
                                    item(key = "$entryKey:choice") {
                                        Text("当前处理原则：" + replacementChoice.comparisonExplanation(source.name,
                                            entry.matches.all { it.sourceId == "incoming" }),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 8.dp))
                                    }
                                    (entry.rule as? app.noveltts.domain.ReplacementRule)?.let { rule -> item(key = "$entryKey:new") {
                                        ImportDetail("本次导入 · ${if (rule.enabled) "条目启用" else "条目停用"}",
                                            "查找：${rule.find}\n替换：${rule.replaceWith.ifEmpty { "（删除匹配内容）" }}")
                                    } }
                                    items(entry.matches.size, key = { "$entryKey:old:$it" }) { matchIndex ->
                                        val match = entry.matches[matchIndex]
                                        ImportDetail("${match.ruleName} · ${if (match.enabled) "条目启用" else "条目停用"}",
                                            "${if (match.sourceId == "incoming") "本次文件前面的条目" else "已有规则"} · ${match.conflict.label}\n查找：${match.find}\n替换：${match.replacement.ifEmpty { "（删除匹配内容）" }}")
                                    }
                                }
                            }
                        }
                        if (conflicts.isEmpty()) item { Text("没有重复或冲突规则", color = Muted) }
                        // Role imports have no replacement source matches and keep their original conflict list.
                        items(conflicts.filter { it.matches.isEmpty() }) { entry ->
                            ImportDetail((if (entry.position > 0) "第 ${entry.position} 条 · " else "") + nameOf(entry.rule), "${entry.groupName} · ${entry.conflict.label}")
                        }
                    }
                    else -> {
                        if (preview.entries.isEmpty()) item { Text("没有有效规则，当前配置不会改变。", color = Muted) }
                        items(preview.entries) { entry -> ImportDetail(nameOf(entry.rule), "${entry.groupName} · ${entry.conflict.label}") }
                    }
                }
                if ((!preview.compareReplacementContent || tab == "overview") && preview.entries.isNotEmpty()) {
                    if (preview.compareReplacementContent) item {
                        TextButton(onClick = { expanded = expanded.toggle("advanced") }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("高级选项")
                            AppIconGlyph(if ("advanced" in expanded) AppIcon.CHEVRON_DOWN else AppIcon.CHEVRON_RIGHT, size = 18.dp)
                        }
                    }
                    if (!preview.compareReplacementContent || "advanced" in expanded) item {
                        TextButton(onClick = { confirmReplace = true }, enabled = !applying, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("全部覆盖当前规则…", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            if (preview.conflictCount > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("冲突处理：" + if (preview.compareReplacementContent) replacementChoice.label else strategy.label,
                    style = MaterialTheme.typography.bodySmall, color = Muted,
                    modifier = Modifier.weight(1f).padding(top = 8.dp))
                TextButton(onClick = { scope.launch { listState.animateScrollToItem(0) } }, enabled = !applying) { Text("更改") }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDismiss, enabled = !applying) { Text("取消") }
                Button(onClick = { apply(strategy) }, enabled = !applying && preview.entries.isNotEmpty(), modifier = Modifier.weight(1f)) {
                    Text(if (applying) "正在保存…" else "导入有效规则")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RulesImportResultSheet(report: RulesImportReport, onDismiss: () -> Unit) {
    var tab by remember(report) { mutableStateOf(if (report.failures.isNotEmpty()) "failed" else "skipped") }
    var expanded by remember(report) { mutableStateOf(emptySet<String>()) }
    val hasDetails = report.failures.isNotEmpty() || report.skipped.isNotEmpty()
    AppModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(if (hasDetails) 0.8f else 0.55f).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("导入结果", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).padding(vertical = 12.dp))
                IconButton(onClick = onDismiss) {
                    AppIconGlyph(AppIcon.CLOSE, size = 22.dp, contentDescription = "关闭导入结果")
                }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item { ImportSummary("已导入 ${report.imported} 条有效规则",
                    "检测到 ${report.detected} 条 · 失败 ${report.failures.size} 条 · 跳过 ${report.skipped.size} 条" +
                        if (report.overwritten > 0) "\n替换了 ${report.overwritten} 条已有规则" else "") }
                item {
                    Text(if (report.imported == 0) "未新增或覆盖规则，当前配置保持原样。" else "已保留导入条目的启停状态，新朗读请求自动使用。", style = MaterialTheme.typography.bodySmall, color = Muted)
                    if (hasDetails) FilterChipRow(options = listOf("failed" to "失败 ${report.failures.size}", "skipped" to "跳过 ${report.skipped.size}"),
                        selected = tab, onSelect = { tab = it })
                }
                if (hasDetails) failureItems(if (tab == "failed") report.failures else report.skipped, expanded,
                    { expanded = expanded.toggle(it) }, if (tab == "failed") "没有导入失败的规则" else "没有跳过的规则")
            }
            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) { Text("完成") }
        }
    }
}

private fun Set<String>.toggle(value: String) = if (value in this) this - value else this + value

@Composable
private fun ReplacementImportChoices(selected: ReplacementImportChoice, enabled: Boolean, onSelect: (ReplacementImportChoice) -> Unit) {
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ReplacementImportChoice.entries.forEach { choice ->
            val checked = selected == choice
            Surface(shape = RoundedCornerShape(12.dp),
                color = if (checked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth().selectable(selected = checked, enabled = enabled, role = Role.RadioButton,
                    onClick = { onSelect(choice) })) {
                Row(Modifier.heightIn(min = 64.dp).padding(10.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RadioButton(selected = checked, onClick = null, enabled = enabled)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(choice.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(choice.summary, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        Text(selected.explanation, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(top = 6.dp))
    }
}

internal data class ImportConflictSource<T>(
    val name: String,
    val entries: List<RuleImportEntry<T>>,
    val duplicateCount: Int,
    val changedCount: Int,
)

/** Count incoming entries once per source, even when several stored rules match one entry. */
internal fun <T> importConflictSources(entries: List<RuleImportEntry<T>>): List<ImportConflictSource<T>> {
    val bySource = linkedMapOf<Pair<String, String>, MutableList<RuleImportEntry<T>>>()
    entries.forEach { entry ->
        entry.matches.groupBy { it.sourceId to it.sourceName }.forEach { (source, matches) ->
            bySource.getOrPut(source) { mutableListOf() }.add(entry.copy(matches = matches))
        }
    }
    return bySource.map { (source, incoming) ->
        val changed = incoming.count { entry -> entry.matches.any { it.conflict != RuleImportConflict.SAME_CONTENT } }
        ImportConflictSource(source.second, incoming, incoming.size - changed, changed)
    }
}

private fun LazyListScope.failureItems(
    failures: List<RuleImportFailure>, expanded: Set<String>, onToggle: (String) -> Unit,
    emptyText: String = "没有导入失败的规则",
) {
    if (failures.isEmpty()) item { Text(emptyText, color = Muted) }
    failures.groupBy { it.reason }.forEach { (reason, entries) ->
        item {
            ImportDisclosure("${entries.size} 条 · $reason", "查看具体条目", reason in expanded, onToggle = { onToggle(reason) })
        }
        if (reason in expanded) items(entries) { entry -> ImportDetail("第 ${entry.position} 条 · ${entry.name}", entry.reason) }
    }
}

@Composable
private fun ImportDisclosure(title: String, detail: String, expanded: Boolean, onToggle: () -> Unit, nested: Boolean = false) {
    Surface(shape = RoundedCornerShape(12.dp),
        color = if (nested) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            .clickable(onClickLabel = if (expanded) "收起明细" else "展开明细", onClick = onToggle)) {
        Row(Modifier.heightIn(min = 64.dp).padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            AppIconGlyph(if (expanded) AppIcon.CHEVRON_DOWN else AppIcon.CHEVRON_RIGHT, size = 20.dp, tint = Muted)
        }
    }
}

@Composable
private fun ImportSummary(title: String, detail: String) {
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ImportDetail(title: String, detail: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = Ink)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = Muted)
    }
}
