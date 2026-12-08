package app.noveltts.ui.online

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.noveltts.data.online.*
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.SectionCard
import app.noveltts.ui.common.VoiceCostSummary
import app.noveltts.data.voicepack.VoiceCosts
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import java.util.UUID
import kotlin.math.roundToInt

@Composable
fun OnlineServicesPage(mainState: MainUiState, mainViewModel: MainViewModel,
    servicesViewModel: OnlineServicesViewModel = viewModel(), initialServiceId: String? = null) {
    val state by servicesViewModel.uiState.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf(initialServiceId) }
    var deleting by remember { mutableStateOf<OnlineService?>(null) }
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf<String?>(null) }
    var checkJob by remember { mutableStateOf<Job?>(null) }
    var checkMessage by remember { mutableStateOf("") }
    LaunchedEffect(state.generation) { mainViewModel.refreshVoices() }
    LaunchedEffect(Unit) { servicesViewModel.reload() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            SectionCard {
                Text("在线服务", style = MaterialTheme.typography.titleLarge)
                Text("填写地址与 Key，自动载入音色和推荐参数。保存后可用于旁白、对话与书籍人物。")
                Button(onClick = { servicesViewModel.edit() }, enabled = !state.loading && !state.busy && state.loadError == null) {
                    AppIconGlyph(AppIcon.ADD)
                    Spacer(Modifier.width(8.dp))
                    Text("添加在线服务")
                }
                Text("费用按提供方、模型和账号档位区分。免费方案可能限时或限额度，试听和测试也可能消耗额度。", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (state.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        state.loadError?.let { error -> item {
            SectionCard { Text(error, color = MaterialTheme.colorScheme.error); TextButton(onClick = servicesViewModel::reload) { Text("重新读取") } }
        } }
        if (state.message.isNotBlank()) item { Text(state.message, style = MaterialTheme.typography.bodySmall) }
        if (state.error != null && state.draft == null && state.voiceDraft == null) item { Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error) }
        if (checkMessage.isNotBlank()) item { Text(checkMessage) }
        if (checking != null) item { TextButton(onClick = { checkJob?.cancel() }) { Text("停止音色测试") } }
        items(state.services.sortedBy { if (it.id == initialServiceId) 0 else 1 }, key = { it.id }) { service ->
            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(service.name, style = MaterialTheme.typography.titleMedium)
                        Text("${service.voices.size} 个音色 · ${if (service.enabled) "已启用" else "已停用"}", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = service.enabled, onCheckedChange = { servicesViewModel.setEnabled(service, it) }, enabled = !state.busy)
                }
                Text(service.endpoint, style = MaterialTheme.typography.bodySmall)
                VoiceCostSummary(VoiceCosts.describe(service.provider, service.connection()))
                val supportsBalance = MimoBalanceClient.isOfficialBalanceEndpoint(service.provider, service.connection())
                val balance = state.balances[service.id]
                val balanceError = state.balanceErrors[service.id]
                val usage = state.dailyUsage[service.id] ?: ServiceDailyUsage()
                val limitSummary = buildList {
                    service.minBalance?.takeIf { it > 0.0 }?.let { add("保底余额 ${String.format(java.util.Locale.US, "%.2f", it)}") }
                    if (service.dailyCharLimit > 0) add("日限 ${service.dailyCharLimit} 字")
                    if (service.dailyTokenLimit > 0) add("日限 ${service.dailyTokenLimit} Token")
                }.ifEmpty { listOf("未设上限") }.joinToString(" · ")
                Text("今日单 Key 用量：${usage.chars} 字 · ${usage.tokens} Token（保护：$limitSummary）", style = MaterialTheme.typography.bodySmall)
                if (balance != null) {
                    val timeText = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(balance.checkedAtMillis))
                    Text("${balance.summary()} · 更新于 $timeText", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                } else if (!supportsBalance) {
                    Text("自定义来源未确认余额接口，建议在「连接与设置」中配置单 Key 每日使用上限。", style = MaterialTheme.typography.bodySmall)
                }
                if (!balanceError.isNullOrBlank()) {
                    Text(balanceError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Text(if (service.catalogPath.isEmpty()) "音色来源：官方内置预设与手动添加；可逐项试听或测试。" else
                    "音色来源：服务目录与已保存预设；可逐项试听或测试。", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { servicesViewModel.edit(service) }, enabled = !state.busy) { Text("连接与设置") }
                    TextButton(onClick = { expanded = if (expanded == service.id) null else service.id }) { Text(if (expanded == service.id) "收起音色" else "音色与参数") }
                    TextButton(onClick = { servicesViewModel.checkBalance(service) }, enabled = !state.busy && state.checkingBalanceId == null) {
                        Text(if (state.checkingBalanceId == service.id) "查询中…" else "查询余额")
                    }
                    if (usage.chars > 0 || usage.tokens > 0) {
                        TextButton(onClick = { servicesViewModel.resetDailyUsage(service) }, enabled = !state.busy) { Text("清零今日用量") }
                    }
                    TextButton(onClick = { deleting = service }, enabled = !state.busy) { Text("删除") }
                }
                if (expanded == service.id) {
                    Text("语速与音量对应用内、系统 TTS 和 HTTP 均生效；语气与情绪可通过风格指令调整。", style = MaterialTheme.typography.bodySmall)
                    service.voices.forEach { voice ->
                        HorizontalDivider()
                        val descriptor = mainState.voices.firstOrNull { it.serviceId == service.id && it.voiceCode == voice.id }
                        Text(voice.name + " · " + app.noveltts.ui.common.voiceGenderLabel(voice.gender), style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${voice.remoteId} · ${voice.locale} · 语速 ${String.format(java.util.Locale.US, "%.2fx", voice.speed)} · 音量 ${(voice.volume * 100).roundToInt()}%" +
                                if (!voice.enabled) " · 已停用" else "",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        descriptor?.unusableReason?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        if (voice.instruction.isNotBlank()) Text(voice.instruction, style = MaterialTheme.typography.bodySmall)
                        Row {
                            val playing = mainState.isPreview && mainState.previewVoiceId == descriptor?.systemName
                            TextButton(enabled = descriptor?.usable == true, onClick = {
                                if (playing) mainViewModel.stopPreview() else descriptor?.let { mainViewModel.previewVoice(it) }
                            }) { Text(if (playing) "停止试听" else "试听") }
                            TextButton(enabled = !state.busy, onClick = { servicesViewModel.editVoice(service, voice) }) { Text("参数") }
                            TextButton(enabled = checking == null && descriptor != null && descriptor.accountStamp != null && service.enabled && voice.enabled,
                                onClick = {
                                    descriptor?.let { v ->
                                        checking = v.systemName
                                        checkJob = scope.launch {
                                            try { checkMessage = voice.name + "：" + mainViewModel.checkPackVoice(v).message }
                                            finally { checking = null; mainViewModel.refreshAll() }
                                        }
                                    }
                                }) { Text(if (checking == descriptor?.systemName && checking != null) "测试中…" else "测试音色") }
                        }
                    }
                    TextButton(enabled = !state.busy && service.voices.size < 128, onClick = {
                        servicesViewModel.editVoice(service, ServiceVoice(UUID.randomUUID().toString(), "", "新音色"))
                    }) { Text("手动添加音色") }
                }
            }
        }
    }

    state.draft?.let { draft -> ServiceEditor(draft, state, servicesViewModel) }
    state.voiceDraft?.let { draft ->
        VoiceEditor(draft.voice, state.busy, state.error, servicesViewModel::updateVoice,
            onDismiss = servicesViewModel::closeVoiceEditor, onSave = servicesViewModel::saveVoice)
    }
    deleting?.let { service ->
        ConfirmDialog(
            title = "删除在线服务？",
            message = "删除「${service.name}」的连接和音色预设。已有角色引用会保留，朗读时按现有规则回落。可改用停用来保留配置。",
            confirmLabel = "删除",
            dangerous = true,
            onConfirm = { servicesViewModel.delete(service); deleting = null },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun ServiceEditor(draft: OnlineService, state: OnlineServicesState, vm: OnlineServicesViewModel) {
    var advanced by rememberSaveable(draft.id) { mutableStateOf(false) }
    var minBalanceText by rememberSaveable(draft.id, state.expectedRevision) {
        mutableStateOf(draft.minBalance?.takeIf { it > 0.0 }?.toString().orEmpty())
    }
    var dailyCharText by rememberSaveable(draft.id, state.expectedRevision) {
        mutableStateOf(if (draft.dailyCharLimit > 0) draft.dailyCharLimit.toString() else "")
    }
    var dailyTokenText by rememberSaveable(draft.id, state.expectedRevision) {
        mutableStateOf(if (draft.dailyTokenLimit > 0) draft.dailyTokenLimit.toString() else "")
    }
    val saved = state.services.firstOrNull { it.id == draft.id && it.revision == state.expectedRevision }
    val identity = runCatching { saved?.let { SavedKeyIdentity.from(it) } }.getOrNull()
    val sameSource = identity != null && vm.ownsSavedKey(identity)
    BackHandler { vm.closeEditor() }
    AlertDialog(onDismissRequest = vm::closeEditor, title = { Text(if (state.expectedRevision == null) "添加在线服务" else "连接与设置") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("当前协议：小米 MiMo（已预填官方地址、模型与 ${MimoDefaults.voices.size} 个音色；通常只需填写 Key，点一次连接即可）。")
                OutlinedTextField(draft.name, { vm.updateDraft { d -> d.copy(name = it.take(80)) } }, label = { Text("服务名称") }, enabled = !state.busy, singleLine = true)
                OutlinedTextField(draft.endpoint, { vm.updateDraft { d -> d.copy(endpoint = it.take(2048)) } }, label = { Text("接口 URL") }, enabled = !state.busy,
                    supportingText = { Text("可填域名、/v1 基地址或完整 chat/completions 地址") })
                if (state.expectedRevision != null && !state.busy) {
                    if (sameSource) key(identity, state.generation) { SavedKeyControls(identity, vm) }
                    else Text("来源或服务已变化：返回原服务可查看原 Key；新来源须填写新 Key。", style = MaterialTheme.typography.bodySmall)
                }
                if (state.expectedRevision == null) Text("尚未保存 API Key", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = state.keyDraft,
                    onValueChange = { vm.updateKey(it.take(8192)) },
                    label = { Text(if (state.expectedRevision == null) "API Key" else "替换 API Key（不改请留空）") },
                    singleLine = true,
                    enabled = !state.busy,
                    visualTransformation = PasswordVisualTransformation(),
                    supportingText = if (state.expectedRevision == null) ({ Text("请填写服务提供的普通 API Key") }) else null,
                )
                if (state.expectedRevision != null && state.keyDraft.isNotEmpty()) TextButton(enabled = !state.busy, onClick = { vm.updateKey("") }) { Text("取消更换 Key") }
                HorizontalDivider()
                Text("额度保护", style = MaterialTheme.typography.titleSmall)
                Text(
                    "支持低于保留余额时自动停播，也可设置单日字数或 Token 上限。",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = minBalanceText,
                    onValueChange = { input ->
                        val cleaned = input.filter { it.isDigit() || it == '.' }.take(12)
                        minBalanceText = cleaned
                        val parsed = cleaned.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
                        vm.updateDraft { d -> d.copy(minBalance = parsed) }
                    },
                    label = { Text("账号最低保留余额（留空不限）") },
                    supportingText = { Text("可用余额低于此值时自动停止朗读（按段/间隔复查，受云端结算延迟影响）") },
                    enabled = !state.busy,
                    singleLine = true,
                )
                Text("单 Key 每日字符上限（推荐防超用）", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to "不限", 50_000 to "5 万字", 100_000 to "10 万字", 300_000 to "30 万字").forEach { (limit, label) ->
                        FilterChip(
                            selected = draft.dailyCharLimit == limit,
                            enabled = !state.busy,
                            onClick = {
                                dailyCharText = if (limit > 0) limit.toString() else ""
                                vm.updateDraft { d -> d.copy(dailyCharLimit = limit) }
                            },
                            label = { Text(label) },
                        )
                    }
                }
                OutlinedTextField(
                    value = dailyCharText,
                    onValueChange = { input ->
                        val cleaned = input.filter(Char::isDigit).take(8)
                        dailyCharText = cleaned
                        vm.updateDraft { d -> d.copy(dailyCharLimit = cleaned.toIntOrNull()?.coerceIn(0, 10_000_000) ?: 0) }
                    },
                    label = { Text("自定义每日字符上限（0 或留空为不限）") },
                    enabled = !state.busy,
                    singleLine = true,
                )
                OutlinedTextField(
                    value = dailyTokenText,
                    onValueChange = { input ->
                        val cleaned = input.filter(Char::isDigit).take(9)
                        dailyTokenText = cleaned
                        vm.updateDraft { d -> d.copy(dailyTokenLimit = cleaned.toIntOrNull()?.coerceIn(0, 100_000_000) ?: 0) }
                    },
                    label = { Text("每日 Token 上限（0 或留空为不限）") },
                    enabled = !state.busy,
                    singleLine = true,
                )
                TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "收起高级设置" else "高级设置") }
                if (advanced) {
                    OutlinedTextField(draft.model, { vm.updateDraft { d -> d.copy(model = it.take(128)) } }, label = { Text("模型") }, enabled = !state.busy, singleLine = true)
                    Text("请求超时：${draft.timeoutSec} 秒")
                    Slider(draft.timeoutSec.toFloat(), { vm.updateDraft { d -> d.copy(timeoutSec = it.roundToInt()) } }, valueRange = 10f..300f, enabled = !state.busy)
                    OutlinedTextField(draft.catalogPath, { vm.updateDraft { d -> d.copy(catalogPath = it.take(512)) } }, enabled = !state.busy,
                        label = { Text("自定义音色目录路径（可选）") },
                        supportingText = { Text("官方 MiMo 留空即可。兼容服务可填写 /voices，返回 voices 数组，各项含 id、name、locale。") })
                    Text("输出为 WAV。刷新只补充新音色，不覆盖已改过的参数。", style = MaterialTheme.typography.bodySmall)
                    if (state.expectedRevision == null) {
                        Text("兼容服务未提供模型目录时，可先保存内置预设，再手动调整音色并测试。", style = MaterialTheme.typography.bodySmall)
                        TextButton(enabled = !state.busy, onClick = { vm.save(connect = false) }) { Text("先保存，稍后测试") }
                    }
                }
                if (state.busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(state.message) }
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!state.busy && state.expectedRevision != null) TextButton(onClick = { vm.save(connect = false) }) { Text("直接保存") }
            }
        }, confirmButton = { Button(onClick = { vm.save(connect = true) }, enabled = !state.busy) { Text("测试并保存") } },
        dismissButton = { TextButton(onClick = vm::closeEditor, enabled = !state.saving) { Text(if (state.busy) "取消连接" else "取消") } })
}

@Composable
private fun VoiceEditor(voice: ServiceVoice, busy: Boolean, error: String?, update: ((ServiceVoice) -> ServiceVoice) -> Unit,
    onDismiss: () -> Unit, onSave: () -> Unit) {
    val stylePresets = listOf(
        "平稳旁白" to "平稳自然地朗读，咬字清晰，保持同一种声音。",
        "生动对白" to "自然地朗读人物对白，语气随内容变化，保持同一种声音。",
        "低沉稳重" to "用低沉稳重、略带磁性的语气朗读，节奏从容。",
        "轻声低语" to "用轻柔低语的语气缓慢朗读，情绪细腻。",
        "活泼明快" to "用轻快明亮、富有活力的语气朗读。",
    )
    AlertDialog(onDismissRequest = onDismiss, title = { Text("音色参数") }, text = {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(voice.name, { text -> update { it.copy(name = text.take(80)) } }, label = { Text("显示名称") }, enabled = !busy, singleLine = true)
            OutlinedTextField(voice.remoteId, { text -> update { it.copy(remoteId = text.take(128)) } }, label = { Text("服务音色 ID") }, enabled = !busy, singleLine = true)
            OutlinedTextField(voice.locale, { text -> update { it.copy(locale = text.take(32)) } }, label = { Text("语言") }, enabled = !busy, singleLine = true)
            Text("声音分类", style = MaterialTheme.typography.titleSmall)
            app.noveltts.ui.common.FilterChipRow(listOf(1 to "男声", 2 to "女声", -1 to "未标注"),
                voice.gender, { gender -> update { it.copy(gender = gender) } }, enabled = !busy)
            Text("常用风格预设（点按快速填入指令）", style = MaterialTheme.typography.labelMedium)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                stylePresets.forEach { (label, prompt) ->
                    FilterChip(
                        selected = voice.instruction.trim() == prompt,
                        enabled = !busy,
                        onClick = { update { it.copy(instruction = prompt) } },
                        label = { Text(label) },
                    )
                }
            }
            OutlinedTextField(voice.instruction, { text -> update { it.copy(instruction = text.take(2000)) } }, label = { Text("风格指令（可空）") }, enabled = !busy, minLines = 3,
                supportingText = { Text("控制情绪与表达风格；指令不会作为正文朗读。") })
            Text("默认语速：${String.format(java.util.Locale.US, "%.2fx", voice.speed)}（保持原声音调）")
            Slider(voice.speed, { value -> update { it.copy(speed = ((value * 20f).roundToInt() / 20f).coerceIn(0.5f, 2f)) } },
                valueRange = 0.5f..2.0f, steps = 29, enabled = !busy)
            Text("音量：${(voice.volume * 100).roundToInt()}%")
            Slider(voice.volume, { value -> update { it.copy(volume = value) } }, valueRange = 0f..1f, enabled = !busy)
            Row { Checkbox(voice.enabled, { value -> update { it.copy(enabled = value) } }, enabled = !busy); Text("启用此音色") }
            MimoDefaults.voices.firstOrNull { it.remoteId == voice.remoteId }?.let { defaults ->
                TextButton(enabled = !busy, onClick = { update { it.copy(instruction = defaults.instruction, volume = defaults.volume, speed = defaults.speed, pitch = defaults.pitch) } }) { Text("恢复推荐参数") }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { Button(enabled = !busy && voice.name.isNotBlank() && voice.remoteId.isNotBlank(), onClick = onSave) {
        Text(if (busy) "保存中…" else "保存") } }, dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") } })
}
