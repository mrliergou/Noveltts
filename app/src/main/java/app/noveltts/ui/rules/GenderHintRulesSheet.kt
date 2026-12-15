package app.noveltts.ui.rules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.noveltts.domain.GenderHintBuiltin
import app.noveltts.domain.GenderHintMatch
import app.noveltts.domain.GenderHintMatchMode
import app.noveltts.domain.GenderHintRule
import app.noveltts.domain.RuleValidation
import app.noveltts.domain.VoicePreference
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.Badge
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.FilterChipRow
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.WideContentContainer
import app.noveltts.ui.common.label
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val GenderHintMatchMode.label: String
    get() = when (this) {
        GenderHintMatchMode.CONTAINS -> "名称包含"
        GenderHintMatchMode.LITERAL_EXACT -> "完整名称"
        GenderHintMatchMode.PREFIX -> "前缀"
        GenderHintMatchMode.SUFFIX -> "后缀"
        GenderHintMatchMode.REGEX -> "正则表达式"
    }

/**
 * 性别提示规则页面内容（无抽屉载体，直接作为「高级识别规则」L2 推送页的「性别提示」分段呈现）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GenderHintRulesPageContent(
    state: MainUiState,
    viewModel: MainViewModel,
) {
    var pendingDelete by remember { mutableStateOf<GenderHintRule?>(null) }
    var testInput by rememberSaveable { mutableStateOf("") }
    var testResult by remember { mutableStateOf<GenderHintMatch?>(null) }
    var testError by remember { mutableStateOf<String?>(null) }
    var builtinExpanded by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(testInput, state.genderHints) {
        val names = testInput.split('\n', '、', ',', '，').map { it.trim() }.filter { it.isNotEmpty() }
        if (names.isEmpty()) {
            testResult = null
            testError = null
        } else {
            delay(100)
            val evaluated = withContext(Dispatchers.Default) {
                runCatching { viewModel.testGenderHint(names) }
            }
            testResult = evaluated.getOrNull()
            testError = evaluated.exceptionOrNull()?.message
        }
    }

    val ordered = remember(state.genderHints.rules) { state.genderHints.rules.sortedBy { it.sortIndex } }
    val editable = state.genderHintsLoadError == null

    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            state.genderHintsLoadError?.let { error ->
                item(key = "load-error") {
                    InsetGroupedSection(contentPadding = PaddingValues(14.dp)) {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = viewModel::resetCorruptGenderHints) {
                            Text("重置为默认规则")
                        }
                    }
                }
            }

            item(key = "test") {
                InsetGroupedSection(
                    title = "实时测试",
                    footnote = "全局共用，按顺序首条命中；仅建议未手动设置偏好的人物，不改写已有声音绑定。",
                    contentPadding = PaddingValues(16.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = testInput,
                            onValueChange = { testInput = it.take(120) },
                            label = { Text("输入人名或别名（多个可用逗号或换行分隔）") },
                            singleLine = false,
                            maxLines = 2,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val resultText = when {
                            testInput.isBlank() -> "输入名称后即时查看规则建议，不修改人物或正文。"
                            testError != null -> "测试失败：$testError"
                            testResult != null -> "建议：${testResult!!.preference.label} · ${testResult!!.detail}"
                            else -> "结果：未指定（未命中任何启用规则）"
                        }
                        Text(
                            resultText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (testError != null) MaterialTheme.colorScheme.error else Muted,
                        )
                    }
                }
            }

            item(key = "custom-header") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("自定义规则（${ordered.size}）", style = MaterialTheme.typography.titleMedium, color = Ink, modifier = Modifier.weight(1f))
                    if (!state.genderHints.builtinEnabled && editable) {
                        TextButton(onClick = viewModel::restoreDefaultGenderHints) { Text("恢复默认") }
                    }
                    Button(
                        onClick = { viewModel.openGenderHintEditor(null) },
                        enabled = editable,
                    ) { Text("新增规则") }
                }
            }

            if (ordered.isEmpty()) {
                item(key = "custom-empty") {
                    Text(
                        "暂无自定义规则。自定义规则优先于下方内置兜底规则；内置规则已覆盖常见称谓与名部用字。",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                }
            }

            itemsIndexed(ordered, key = { _, rule -> "gender-rule:${rule.id}" }) { index, rule ->
                InsetGroupedSection(contentPadding = PaddingValues(14.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(rule.name, fontWeight = FontWeight.SemiBold, color = Ink)
                                    Badge(text = rule.preference.label, highlight = true)
                                    Badge(text = rule.matchMode.label)
                                }
                                Text("匹配：${rule.pattern}", style = MaterialTheme.typography.bodySmall, color = Muted)
                            }
                            Switch(
                                checked = rule.enabled,
                                onCheckedChange = { viewModel.toggleGenderHintRule(rule.id, it) },
                                enabled = editable,
                            )
                        }
                        InsetDivider(startIndent = 0.dp)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { viewModel.moveGenderHintRule(rule.id, -1) },
                                enabled = editable && index > 0,
                            ) { AppIconGlyph(AppIcon.CHEVRON_UP, size = 18.dp, contentDescription = "上移") }
                            IconButton(
                                onClick = { viewModel.moveGenderHintRule(rule.id, 1) },
                                enabled = editable && index < ordered.lastIndex,
                            ) { AppIconGlyph(AppIcon.CHEVRON_DOWN, size = 18.dp, contentDescription = "下移") }
                            Spacer(Modifier.weight(1f))
                            TextButton(
                                onClick = { viewModel.openGenderHintEditor(rule) },
                                enabled = editable,
                            ) { Text("编辑") }
                            TextButton(
                                onClick = { pendingDelete = rule },
                                enabled = editable,
                            ) { Text("删除", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }

            item(key = "builtin-fallback") {
                InsetGroupedSection(title = "默认兜底", contentPadding = PaddingValues(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(GenderHintBuiltin.RULE_NAME, fontWeight = FontWeight.SemiBold, color = Ink)
                                    Badge(text = "兜底", highlight = true)
                                }
                                Text(
                                    "先匹配男/女显性称谓（女性复合称谓优先），未命中时剥离单/复姓匹配强特征名部用字，双边冲突不猜测。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Muted,
                                )
                            }
                            Switch(
                                checked = state.genderHints.builtinEnabled,
                                onCheckedChange = viewModel::setBuiltinGenderHintEnabled,
                                enabled = editable,
                            )
                        }
                        TextButton(onClick = { builtinExpanded = !builtinExpanded }) {
                            Text(if (builtinExpanded) "收起内置范围" else "查看内置范围")
                        }
                        if (builtinExpanded) {
                            Text(
                                "1. 显性称谓：覆盖亲属、师门、古今常见称呼与前后缀（如 先生/公子/师兄/舅父/大叔，公主/王妃/小姐/姑娘/师姐/嬷嬷；中性头衔如 老师/宗主/队长 不硬猜）。\n" +
                                    "2. 强名部用字（仅 2–4 字纯中文名，剥离首字单姓或常见双字复姓后检查）：\n" +
                                    "· 男声强字：刚强伟勇猛威武雄豪杰毅彪霸魁壮硕钢栋梁锋勋俊朗磊鹏涛虎豹鹰狼龙军兵将帅\n" +
                                    "· 女声强字：婷娜莉娟娇媚娥妮媛娴婉嫣妍婵妩妤婕婧姝妃娆黛绮璐璇璃珊姗茜萱蓉荷莺蝶蕊薇蕾琳瑶芳翠梅莲萍",
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted,
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        ConfirmDialog(
            title = "删除性别提示规则",
            message = "确定删除「${target.name}」？已手动设定的偏好与已绑定声音不受影响。",
            confirmLabel = "删除",
            dangerous = true,
            onConfirm = {
                viewModel.deleteGenderHintRule(target.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

/** 性别提示规则 L2 推送编辑页（单顶栏统一返回与未保存确认，零底部抽屉）。 */
@Composable
internal fun GenderHintRuleEditorPage(
    state: MainUiState,
    viewModel: MainViewModel,
) {
    val draft = state.genderHintEditorDraft
    if (draft == null) {
        LaunchedEffect(Unit) { viewModel.navigateBack() }
        return
    }
    var advancedRegex by rememberSaveable(draft.id) { mutableStateOf(draft.matchMode == GenderHintMatchMode.REGEX) }
    var testName by rememberSaveable(draft.id) { mutableStateOf("") }
    var testResult by remember { mutableStateOf<GenderHintMatch?>(null) }
    var validationError by remember { mutableStateOf<String?>("正在校验…") }
    val scope = rememberCoroutineScope()
    val candidateRule = draft.toRule()

    LaunchedEffect(candidateRule) {
        validationError = "正在校验…"
        delay(120)
        validationError = withContext(Dispatchers.Default) { RuleValidation.genderRuleError(candidateRule) }
    }

    LaunchedEffect(testName, candidateRule, validationError) {
        val names = testName.split('\n', '、', ',', '，').map { it.trim() }.filter { it.isNotEmpty() }
        if (names.isEmpty() || validationError != null) {
            testResult = null
        } else {
            delay(100)
            testResult = withContext(Dispatchers.Default) {
                runCatching { viewModel.testGenderHint(names, candidateRule) }.getOrNull()
            }
        }
    }

    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            InsetGroupedSection(title = "规则定义", contentPadding = PaddingValues(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = draft.name,
                        onValueChange = { v -> viewModel.updateGenderHintDraft { it.copy(name = v.take(60)) } },
                        label = { Text("规则名称") },
                        singleLine = true,
                        enabled = !draft.saving,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("提示结果", style = MaterialTheme.typography.labelMedium, color = Muted)
                    FilterChipRow(
                        options = listOf(VoicePreference.FEMALE to "女声", VoicePreference.MALE to "男声"),
                        selected = draft.preference,
                        onSelect = { p -> viewModel.updateGenderHintDraft { it.copy(preference = p) } },
                        enabled = !draft.saving,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("匹配方式", style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.weight(1f))
                        TextButton(
                            onClick = {
                                advancedRegex = !advancedRegex
                                val nextMode = if (advancedRegex) GenderHintMatchMode.REGEX else GenderHintMatchMode.CONTAINS
                                viewModel.updateGenderHintDraft { it.copy(matchMode = nextMode) }
                            },
                            enabled = !draft.saving,
                        ) {
                            Text(if (advancedRegex) "切回关键词模式" else "高级：使用正则")
                        }
                    }
                    if (!advancedRegex) {
                        FilterChipRow(
                            options = listOf(
                                GenderHintMatchMode.CONTAINS,
                                GenderHintMatchMode.LITERAL_EXACT,
                                GenderHintMatchMode.PREFIX,
                                GenderHintMatchMode.SUFFIX,
                            ).map { it to it.label },
                            selected = if (draft.matchMode == GenderHintMatchMode.REGEX) GenderHintMatchMode.CONTAINS else draft.matchMode,
                            onSelect = { m -> viewModel.updateGenderHintDraft { it.copy(matchMode = m) } },
                            enabled = !draft.saving,
                        )
                    }
                    OutlinedTextField(
                        value = draft.pattern,
                        onValueChange = { v -> viewModel.updateGenderHintDraft { it.copy(pattern = v.take(500)) } },
                        label = { Text(if (draft.matchMode == GenderHintMatchMode.REGEX) "正则表达式" else "关键词（多个可用 | 分隔）") },
                        supportingText = {
                            Text(validationError ?: if (draft.matchMode == GenderHintMatchMode.REGEX) "在独立规则进程中校验和执行" else "例如 皎|婉")
                        },
                        isError = validationError != null && validationError != "正在校验…" && draft.pattern.isNotBlank(),
                        singleLine = false,
                        maxLines = 3,
                        enabled = !draft.saving,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("启用此规则", color = Ink, modifier = Modifier.weight(1f))
                        Switch(
                            checked = draft.enabled,
                            onCheckedChange = { e -> viewModel.updateGenderHintDraft { it.copy(enabled = e) } },
                            enabled = !draft.saving,
                        )
                    }
                }
            }

            InsetGroupedSection(title = "草稿试测", contentPadding = PaddingValues(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = testName,
                        onValueChange = { testName = it.take(60) },
                        label = { Text("输入测试人名") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (testName.isNotBlank()) {
                        Text(
                            text = when {
                                validationError == "正在校验…" -> "正在校验规则…"
                                validationError != null -> "请先修正规则后再测试"
                                testResult != null -> "结果：${testResult!!.preference.label} · ${testResult!!.detail}"
                                else -> "结果：未指定"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                        )
                    }
                }
            }

            Button(
                onClick = {
                    viewModel.updateGenderHintDraft { it.copy(saving = true) }
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { viewModel.saveGenderHintRule(candidateRule, draft.original) }
                        if (ok) viewModel.closeGenderHintEditor()
                        else viewModel.updateGenderHintDraft { it.copy(saving = false) }
                    }
                },
                enabled = !draft.saving && validationError == null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (draft.saving) "正在保存…" else "保存规则")
            }
        }
    }
}
