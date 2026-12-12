package app.noveltts.ui.rules

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import app.noveltts.ui.common.*
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

internal val GenderHintMatchMode.label: String
    get() = when (this) {
        GenderHintMatchMode.CONTAINS -> "名称包含"
        GenderHintMatchMode.LITERAL_EXACT -> "完整名称"
        GenderHintMatchMode.PREFIX -> "前缀"
        GenderHintMatchMode.SUFFIX -> "后缀"
        GenderHintMatchMode.REGEX -> "正则表达式"
    }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun GenderHintRulesSheet(
    state: MainUiState,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
) {
    var editing by remember { mutableStateOf<GenderHintRule?>(null) }
    var isNew by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<GenderHintRule?>(null) }
    var testInput by rememberSaveable { mutableStateOf("") }
    var testResult by remember { mutableStateOf<GenderHintMatch?>(null) }
    var testError by remember { mutableStateOf<String?>(null) }
    var builtinExpanded by rememberSaveable { mutableStateOf(false) }

    if (editing != null) {
        GenderHintRuleEditorContent(
            original = if (isNew) null else editing,
            viewModel = viewModel,
            onBack = { editing = null; isNew = false },
            onSaved = { editing = null; isNew = false },
        )
        return
    }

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

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val ordered = remember(state.genderHints.rules) { state.genderHints.rules.sortedBy { it.sortIndex } }
    val editable = state.genderHintsLoadError == null

    AppModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).imePadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("性别提示规则", style = MaterialTheme.typography.titleLarge, color = Ink)
                    Text("全局共用，按顺序首条命中；仅建议未手动设置偏好的人物，不改变已绑定声音。",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                IconButton(onClick = onDismiss) {
                    AppIconGlyph(AppIcon.CLOSE, contentDescription = "关闭性别提示规则")
                }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                state.genderHintsLoadError?.let { error ->
                    item(key = "load-error") {
                        SectionCard {
                            Text(error, color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = viewModel::resetCorruptGenderHints) {
                                Text("重置为默认规则")
                            }
                        }
                    }
                }
                item(key = "test") {
                    SectionCard {
                        Text("测试人物名称", style = MaterialTheme.typography.titleSmall)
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
                        Text(resultText, style = MaterialTheme.typography.bodySmall,
                            color = if (testError != null) MaterialTheme.colorScheme.error else Muted)
                    }
                }
                item(key = "custom-header") {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("自定义规则 · ${ordered.size}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (!state.genderHints.builtinEnabled && editable) {
                            TextButton(onClick = viewModel::restoreDefaultGenderHints) { Text("恢复默认") }
                        }
                        Button(
                            onClick = {
                                isNew = true
                                editing = GenderHintRule(
                                    id = UUID.randomUUID().toString(),
                                    name = "",
                                    pattern = "",
                                    preference = VoicePreference.FEMALE,
                                )
                            },
                            enabled = editable,
                        ) { Text("新增规则") }
                    }
                }
                if (ordered.isEmpty()) {
                    item(key = "custom-empty") {
                        Text("暂无自定义规则。自定义规则优先于下方默认兜底规则；普通用法无需编写正则。",
                            style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
                itemsIndexed(ordered, key = { _, rule -> "gender-rule:${rule.id}" }) { index, rule ->
                    SectionCard {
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
                                onClick = { isNew = false; editing = rule },
                                enabled = editable,
                            ) { Text("编辑") }
                            TextButton(
                                onClick = { pendingDelete = rule },
                                enabled = editable,
                            ) { Text("删除") }
                        }
                    }
                }
                item(key = "builtin-fallback") {
                    SectionCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(GenderHintBuiltin.RULE_NAME, fontWeight = FontWeight.SemiBold, color = Ink)
                                    Badge(text = "兜底", highlight = true)
                                }
                                Text("先匹配男/女显性称谓（女性复合称谓优先），未命中时剥离单/复姓匹配强特征名部用字，双边冲突不猜测。",
                                    style = MaterialTheme.typography.bodySmall, color = Muted)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GenderHintRuleEditorContent(
    original: GenderHintRule?,
    viewModel: MainViewModel,
    onBack: () -> Unit,
    onSaved: () -> Unit,
) {
    val base = remember(original) {
        original ?: GenderHintRule(name = "", pattern = "", preference = VoicePreference.FEMALE)
    }
    var name by rememberSaveable { mutableStateOf(base.name) }
    var pattern by rememberSaveable { mutableStateOf(base.pattern) }
    var preference by rememberSaveable { mutableStateOf(base.preference) }
    var matchMode by rememberSaveable { mutableStateOf(base.matchMode) }
    var enabled by rememberSaveable { mutableStateOf(base.enabled) }
    var advancedRegex by rememberSaveable { mutableStateOf(base.matchMode == GenderHintMatchMode.REGEX) }
    var testName by rememberSaveable { mutableStateOf("") }
    var testResult by remember { mutableStateOf<GenderHintMatch?>(null) }
    var validationError by remember { mutableStateOf<String?>("正在校验…") }
    var saving by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val draft = base.copy(
        name = name.trim(),
        pattern = pattern.trim(),
        preference = preference,
        matchMode = matchMode,
        enabled = enabled,
    )
    val dirty = draft != base

    LaunchedEffect(draft) {
        validationError = "正在校验…"
        delay(120)
        validationError = withContext(Dispatchers.Default) { RuleValidation.genderRuleError(draft) }
    }

    LaunchedEffect(testName, draft, validationError) {
        val names = testName.split('\n', '、', ',', '，').map { it.trim() }.filter { it.isNotEmpty() }
        if (names.isEmpty() || validationError != null) {
            testResult = null
        } else {
            delay(100)
            testResult = withContext(Dispatchers.Default) {
                runCatching { viewModel.testGenderHint(names, draft) }.getOrNull()
            }
        }
    }

    val currentRequestExit by androidx.compose.runtime.rememberUpdatedState {
        if (!saving) {
            if (dirty) confirmDiscard = true else onBack()
        }
    }
    val requestExit = { currentRequestExit() }
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { if (it == SheetValue.Hidden) { currentRequestExit(); false } else true },
    )

    AppModalBottomSheet(onDismissRequest = requestExit, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = requestExit, enabled = !saving) {
                    AppIconGlyph(AppIcon.ARROW_BACK, contentDescription = "返回规则列表")
                }
                Text(if (original == null) "新增性别提示规则" else "编辑性别提示规则",
                    style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(60) },
                    label = { Text("规则名称") },
                    singleLine = true,
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("提示结果", style = MaterialTheme.typography.labelMedium, color = Muted)
                FilterChipRow(
                    options = listOf(VoicePreference.FEMALE to "女声", VoicePreference.MALE to "男声"),
                    selected = preference,
                    onSelect = { preference = it },
                    enabled = !saving,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("匹配方式", style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        advancedRegex = !advancedRegex
                        matchMode = if (advancedRegex) GenderHintMatchMode.REGEX else GenderHintMatchMode.CONTAINS
                    }, enabled = !saving) {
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
                        selected = if (matchMode == GenderHintMatchMode.REGEX) GenderHintMatchMode.CONTAINS else matchMode,
                        onSelect = { matchMode = it },
                        enabled = !saving,
                    )
                }
                OutlinedTextField(
                    value = pattern,
                    onValueChange = { pattern = it.take(500) },
                    label = { Text(if (matchMode == GenderHintMatchMode.REGEX) "正则表达式" else "关键词（多个可用 | 分隔）") },
                    supportingText = {
                        Text(validationError ?: if (matchMode == GenderHintMatchMode.REGEX) "在独立规则进程中校验和执行" else "例如 皎|婉")
                    },
                    isError = validationError != null && validationError != "正在校验…" && pattern.isNotBlank(),
                    singleLine = false,
                    maxLines = 3,
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("启用此规则", modifier = Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = { enabled = it }, enabled = !saving)
                }
                OutlinedTextField(
                    value = testName,
                    onValueChange = { testName = it.take(60) },
                    label = { Text("测试当前草稿（输入人名）") },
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
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = requestExit, enabled = !saving, modifier = Modifier.weight(1f)) { Text("取消") }
                Button(
                    onClick = {
                        saving = true
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { viewModel.saveGenderHintRule(draft, original) }
                            saving = false
                            if (ok) onSaved()
                        }
                    },
                    enabled = !saving && validationError == null,
                    modifier = Modifier.weight(1f),
                ) { Text("保存") }
            }
        }
    }

    if (confirmDiscard) {
        ConfirmDialog(
            title = "放弃未保存的规则？",
            message = "当前编辑尚未保存。",
            confirmLabel = "放弃修改",
            dangerous = true,
            onConfirm = { confirmDiscard = false; onBack() },
            onDismiss = { confirmDiscard = false },
        )
    }
}
