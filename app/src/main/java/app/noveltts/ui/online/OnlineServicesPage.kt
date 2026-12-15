package app.noveltts.ui.online

import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noveltts.data.online.KeyHealthKind
import app.noveltts.data.online.KeySelectionStrategy
import app.noveltts.data.online.MimoDefaults
import app.noveltts.data.online.ModelTier
import app.noveltts.data.online.OnlineModelAdvisor
import app.noveltts.data.online.OnlineService
import app.noveltts.data.online.SavedKeyIdentity
import app.noveltts.data.online.ServiceDailyUsage
import app.noveltts.data.online.ServiceKeySlot
import app.noveltts.data.online.ServiceVoice
import app.noveltts.engine.online.DiscoveredModel
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.AppModalBottomSheet
import app.noveltts.ui.common.Badge
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.EmptyState
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.LocalTabReselectTick
import app.noveltts.ui.common.SearchField
import app.noveltts.ui.common.WideContentContainer
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlin.math.roundToInt

@Composable
fun OnlineServicesPage(
    mainState: MainUiState,
    state: OnlineServicesState,
    servicesViewModel: OnlineServicesViewModel,
    onSettings: (OnlineService?) -> Unit,
    onOpenVoices: (String) -> Unit,
) {
    val listState = rememberLazyListState()
    val reselectTick = LocalTabReselectTick.current
    LaunchedEffect(reselectTick) {
        if (reselectTick > 0) listState.animateScrollToItem(0)
    }

    var deleting by remember { mutableStateOf<OnlineService?>(null) }
    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "actions") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { onSettings(null) },
                            enabled = !state.loading && !state.busy && state.loadError == null,
                        ) {
                            AppIconGlyph(AppIcon.ADD, size = 18.dp)
                            Spacer(Modifier.width(6.dp))
                            Text("添加在线服务")
                        }
                    }
                    Text(
                        "获取模型和音色目录不会合成语音；连接成功不代表模型能合成。试听和朗读会发起语音请求，可能消耗额度，实际计费以提供方和兼容网关为准。",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                }
            }
            if (state.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            state.loadError?.let { error ->
                item {
                    InsetGroupedSection(contentPadding = PaddingValues(14.dp)) {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = servicesViewModel::reload) { Text("重新读取") }
                    }
                }
            }
            if (state.message.isNotBlank()) item { Text(state.message, style = MaterialTheme.typography.bodySmall, color = Muted) }
            if (state.error != null) item { Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

            val sorted = state.services
            if (!state.loading && sorted.isEmpty()) {
                item(key = "empty") {
                    EmptyState("尚未连接在线服务。点击「添加在线服务」配置地址与 API Key。", icon = AppIcon.GLOBE)
                }
            } else if (sorted.isNotEmpty()) {
                item(key = "services-list") {
                    InsetGroupedSection(title = "已连接服务（${sorted.size}）") {
                        sorted.forEachIndexed { index, service ->
                            if (index > 0) InsetDivider(startIndent = 16.dp)
                            OnlineServiceItem(
                                service = service,
                                state = state,
                                mainState = mainState,
                                servicesViewModel = servicesViewModel,
                                onOpenVoices = { onOpenVoices("service:${service.id}") },
                                onSettings = { onSettings(service) },
                                onRequestDelete = { deleting = service },
                            )
                        }
                    }
                }
            }
        }
    }

    deleting?.let { service ->
        ConfirmDialog(
            title = "删除在线服务？",
            message = "删除「${service.name}」的连接、已保存的 API Key 和音色预设。已有角色引用会保留，朗读时按现有规则回落。可改用停用来保留配置。",
            confirmLabel = "删除",
            dangerous = true,
            onConfirm = { servicesViewModel.delete(service); deleting = null },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun OnlineServiceItem(
    service: OnlineService,
    state: OnlineServicesState,
    mainState: MainUiState,
    servicesViewModel: OnlineServicesViewModel,
    onOpenVoices: () -> Unit,
    onSettings: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    var showMore by remember(service.id) { mutableStateOf(false) }
    val configuredKeys = state.configuredKeyCounts[service.id]
        ?: if (mainState.voices.any { it.serviceId == service.id && it.accountStamp != null }) 1 else 0
    val strategyNote = if (service.effectiveKeySlots.size > 1) "（${service.keyStrategy.shortLabel}）" else ""

    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(service.name, style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(
                    "${service.model} · $configuredKeys 个 Key$strategyNote",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                    maxLines = 2,
                )
            }
            Switch(checked = service.enabled, onCheckedChange = { servicesViewModel.setEnabled(service, it) }, enabled = !state.busy)
            Box {
                IconButton(onClick = { showMore = true }, enabled = !state.busy) {
                    AppIconGlyph(AppIcon.MORE, size = 20.dp, contentDescription = "${service.name}更多操作")
                }
                DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                    DropdownMenuItem(
                        text = { Text("删除服务", color = MaterialTheme.colorScheme.error) },
                        onClick = { showMore = false; onRequestDelete() },
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onOpenVoices, enabled = !state.busy) { Text("音色（${service.voices.size}）") }
            TextButton(onClick = onSettings, enabled = !state.busy && state.loadError == null) { Text("设置") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun ServiceEditorPage(
    draft: OnlineService,
    state: OnlineServicesState,
    vm: OnlineServicesViewModel,
    main: MainUiState,
    playback: MainViewModel,
) {
    var advanced by rememberSaveable(draft.id) { mutableStateOf(false) }
    var showModelPicker by rememberSaveable(draft.id) { mutableStateOf(false) }
    var confirmModelPreview by remember { mutableStateOf(false) }
    var modelPreviewError by remember { mutableStateOf<String?>(null) }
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
    val modelAdvice = remember(draft.model, draft.provider, draft.endpoint) {
        OnlineModelAdvisor.advise(draft.model, draft.provider, draft.endpoint)
    }
    val playing = main.isPreview && main.previewVoiceId != null

    LaunchedEffect(draft.id) { playback.stopPreview() }
    DisposableEffect(draft.id) { onDispose { playback.stopPreview() } }

    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            InsetGroupedSection(
                title = "基本信息",
                footnote = "当前协议：小米 MiMo。获取模型列表与测试连接只读目录，绝不发起语音合成；右上角「保存」仅本地落盘。",
                contentPadding = PaddingValues(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(draft.name, { vm.updateDraft { d -> d.copy(name = it.take(80)) } }, label = { Text("服务名称") }, enabled = !state.busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        draft.endpoint,
                        { vm.updateDraft { d -> d.copy(endpoint = it.take(2048)) } },
                        label = { Text("接口 URL") },
                        enabled = !state.busy,
                        supportingText = { Text("可填域名、/v1 基地址或完整 chat/completions 地址") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        draft.model,
                        { vm.updateDraft { d -> d.copy(model = it.take(128)) }; modelPreviewError = null },
                        label = { Text("语音模型") },
                        enabled = !state.busy,
                        supportingText = {
                            Text(
                                text = modelAdvice.note,
                                color = when (modelAdvice.tier) {
                                    ModelTier.CAUTION -> MaterialTheme.colorScheme.tertiary
                                    ModelTier.NEUTRAL, ModelTier.RECOMMENDED -> Muted
                                },
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        OutlinedButton(
                            enabled = !state.busy,
                            onClick = {
                                showModelPicker = true
                                if (state.discoveredModels.isEmpty() && !state.modelsLoading) vm.fetchModels()
                            },
                        ) {
                            Text(if (state.modelsLoading) "正在获取模型…" else "获取模型列表")
                        }
                        OutlinedButton(
                            enabled = !state.busy && !state.connectionTesting && draft.model.isNotBlank(),
                            onClick = vm::testConnection,
                        ) {
                            Text(if (state.connectionTesting) "正在测试连接…" else "测试连接")
                        }
                        if (modelAdvice.tier != ModelTier.RECOMMENDED && sameSource && state.keyDraft.isBlank()) {
                            TextButton(
                                enabled = !state.busy,
                                onClick = {
                                    if (playing) playback.stopPreview() else confirmModelPreview = true
                                },
                            ) {
                                Text(if (playing) "停止试听" else "试听验证（可能计费）")
                            }
                        }
                    }
                    if (state.connectionTesting) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.connectionTestMessage?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    (modelPreviewError ?: main.previewError)?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            val slots = draft.effectiveKeySlots
            val isMultiKey = slots.size > 1
            var expandedSlotId by rememberSaveable(draft.id) { mutableStateOf<String?>(null) }

            InsetGroupedSection(
                title = if (isMultiKey) "API Key 池与调度（${slots.size}/${ServiceKeySlot.MAX_KEYS}）" else "账号与用量",
                footnote = if (isMultiKey) {
                    "多个 Key 可分摊请求压力并在 401/402/429 时自动切至健康 Key；同账号多 Key 可能共享上游额度。试听与朗读可能消耗额度。"
                } else {
                    "试听和语音合成可能消耗额度；本地日限与余额检查不能保证实时账单上限。"
                },
                contentPadding = PaddingValues(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val savedService = saved?.takeIf { sameSource }
                    val usage = state.dailyUsage[draft.id] ?: ServiceDailyUsage()

                    if (!isMultiKey) {
                        val sole = slots.first()
                        val soleIdentity = runCatching { saved?.let { SavedKeyIdentity.from(it, keyId = sole.id) } }.getOrNull()
                        val soleSameSource = soleIdentity != null && vm.ownsSavedKey(soleIdentity)
                        if (state.expectedRevision != null && !state.busy) {
                            if (soleSameSource) key(soleIdentity, state.generation) { SavedKeyControls(soleIdentity, vm) }
                            else Text("来源或服务已变化：返回原服务可查看原 Key；新来源须填写新 Key。", style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                        if (state.expectedRevision == null) Text("尚未保存 API Key", style = MaterialTheme.typography.bodySmall, color = Muted)
                        OutlinedTextField(
                            value = state.keyDrafts[sole.id] ?: state.keyDraft,
                            onValueChange = { vm.updateSlotKey(sole.id, it.take(8192)) },
                            label = { Text(if (state.expectedRevision == null) "API Key" else "替换 API Key（不改请留空）") },
                            singleLine = true,
                            enabled = !state.busy,
                            visualTransformation = PasswordVisualTransformation(),
                            supportingText = if (state.expectedRevision == null) ({ Text("请填写服务提供的普通 API Key") }) else null,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (state.expectedRevision != null && (state.keyDrafts[sole.id] ?: state.keyDraft).isNotEmpty()) {
                            TextButton(enabled = !state.busy, onClick = { vm.updateSlotKey(sole.id, "") }) { Text("取消更换 Key") }
                        }
                        TextButton(
                            enabled = !state.busy,
                            onClick = {
                                vm.addKeySlot()
                                expandedSlotId = null
                            },
                        ) { Text("＋ 添加备用 / 轮询 Key") }
                    } else {
                        Text("调度策略", style = MaterialTheme.typography.labelMedium, color = Muted)
                        val strategies = KeySelectionStrategy.entries
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            strategies.forEachIndexed { index, strat ->
                                val selected = draft.keyStrategy == strat
                                SegmentedButton(
                                    selected = selected,
                                    enabled = !state.busy,
                                    onClick = {
                                        val nextFixed = if (strat == KeySelectionStrategy.FIXED && draft.fixedKeyId.isEmpty()) {
                                            slots.first().id
                                        } else draft.fixedKeyId
                                        vm.updateDraft { it.copy(keyStrategy = strat, fixedKeyId = nextFixed) }
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(index = index, count = strategies.size),
                                    colors = SegmentedButtonDefaults.colors(
                                        activeContainerColor = MaterialTheme.colorScheme.primary,
                                        activeContentColor = MaterialTheme.colorScheme.onPrimary,
                                        inactiveContainerColor = MaterialTheme.colorScheme.surface,
                                        inactiveContentColor = MaterialTheme.colorScheme.onSurface,
                                    ),
                                    label = { Text(strat.shortLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                )
                            }
                        }

                        slots.forEachIndexed { index, slot ->
                            if (index > 0) InsetDivider(startIndent = 0.dp)
                            val slotId = slot.id
                            val slotKey = "${draft.id}:$slotId"
                            val slotUsage = usage.forKey(slotId)
                            val slotBalance = state.slotBalances[slotKey]
                            val slotBalanceError = state.slotBalanceErrors[slotKey]
                            val slotIdentity = runCatching { saved?.let { SavedKeyIdentity.from(it, keyId = slotId) } }.getOrNull()
                            val slotSameSource = slotIdentity != null && vm.ownsSavedKey(slotIdentity)
                            val runtimeStatus = if (savedService != null && slotSameSource) {
                                vm.slotRuntimeStatus(savedService, slot)
                            } else null
                            val typedSecret = state.keyDrafts[slotId].orEmpty()
                            val expanded = expandedSlotId == slotId || (!slotSameSource && typedSecret.isEmpty())
                            var slotMenu by remember(slotId) { mutableStateOf(false) }

                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable { expandedSlotId = if (expandedSlotId == slotId) null else slotId },
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = slot.displayLabel(index),
                                                style = MaterialTheme.typography.titleSmall,
                                                color = Ink,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (draft.keyStrategy == KeySelectionStrategy.FIXED && (draft.fixedKeyId == slotId || (draft.fixedKeyId.isEmpty() && index == 0))) {
                                                Badge(text = "固定项", highlight = true)
                                            }
                                            runtimeStatus?.let { st ->
                                                Badge(
                                                    text = st.label,
                                                    highlight = st.kind == KeyHealthKind.HEALTHY,
                                                )
                                            } ?: if (typedSecret.isNotEmpty()) {
                                                Badge(text = "待保存", highlight = true)
                                            } else {
                                                Badge(text = "待填 Key", highlight = false)
                                            }
                                        }
                                        Text(
                                            text = "今日 ${slotUsage.chars} 字 · ${slotUsage.tokens} Token · ${slotUsage.requests} 次",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Muted,
                                        )
                                    }
                                    Switch(
                                        checked = slot.enabled,
                                        enabled = !state.busy,
                                        onCheckedChange = { enabled -> vm.updateKeySlot(slotId) { it.copy(enabled = enabled) } },
                                    )
                                    Box {
                                        IconButton(enabled = !state.busy, onClick = { slotMenu = true }) {
                                            AppIconGlyph(AppIcon.MORE, size = 18.dp, tint = Muted, contentDescription = "${slot.displayLabel(index)}更多操作")
                                        }
                                        DropdownMenu(expanded = slotMenu, onDismissRequest = { slotMenu = false }) {
                                            DropdownMenuItem(
                                                text = { Text(if (expanded) "收起详情" else "编辑备注 / Key / 上限") },
                                                onClick = { slotMenu = false; expandedSlotId = if (expanded) null else slotId },
                                            )
                                            if (draft.keyStrategy == KeySelectionStrategy.FIXED) {
                                                DropdownMenuItem(
                                                    text = { Text("设为固定使用项") },
                                                    onClick = { slotMenu = false; vm.updateDraft { it.copy(fixedKeyId = slotId) } },
                                                )
                                            }
                                            if (savedService != null && slotSameSource) {
                                                DropdownMenuItem(
                                                    text = { Text("查询此 Key 余额") },
                                                    enabled = state.checkingBalanceId == null,
                                                    onClick = { slotMenu = false; vm.checkBalance(savedService, slotId) },
                                                )
                                                if (slotUsage.chars > 0 || slotUsage.tokens > 0) {
                                                    DropdownMenuItem(
                                                        text = { Text("清零此 Key 今日用量") },
                                                        onClick = { slotMenu = false; vm.resetDailyUsage(savedService, slotId) },
                                                    )
                                                }
                                            }
                                            if (index > 0) {
                                                DropdownMenuItem(
                                                    text = { Text("上移") },
                                                    onClick = { slotMenu = false; vm.moveKeySlot(slotId, -1) },
                                                )
                                            }
                                            if (index < slots.lastIndex) {
                                                DropdownMenuItem(
                                                    text = { Text("下移") },
                                                    onClick = { slotMenu = false; vm.moveKeySlot(slotId, 1) },
                                                )
                                            }
                                            DropdownMenuItem(
                                                text = { Text("移除此 Key", color = MaterialTheme.colorScheme.error) },
                                                onClick = { slotMenu = false; vm.removeKeySlot(slotId) },
                                            )
                                        }
                                    }
                                }
                                slotBalance?.let {
                                    Text(it.summary(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                                slotBalanceError?.let {
                                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                                }
                                if (expanded) {
                                    OutlinedTextField(
                                        value = slot.label,
                                        onValueChange = { v -> vm.updateKeySlot(slotId) { it.copy(label = v.take(40)) } },
                                        label = { Text("备注（如：主账号 / 备用 2）") },
                                        singleLine = true,
                                        enabled = !state.busy,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    if (slotSameSource && !state.busy) {
                                        key(slotIdentity, state.generation) { SavedKeyControls(slotIdentity, vm) }
                                    }
                                    OutlinedTextField(
                                        value = typedSecret,
                                        onValueChange = { vm.updateSlotKey(slotId, it.take(8192)) },
                                        label = { Text(if (slotSameSource) "更换此项 API Key（不改留空）" else "填写此项 API Key") },
                                        singleLine = true,
                                        enabled = !state.busy,
                                        visualTransformation = PasswordVisualTransformation(),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    OutlinedTextField(
                                        value = if (slot.dailyCharLimit > 0) slot.dailyCharLimit.toString() else "",
                                        onValueChange = { input ->
                                            val cleaned = input.filter(Char::isDigit).take(8)
                                            vm.updateKeySlot(slotId) {
                                                it.copy(dailyCharLimit = cleaned.toIntOrNull()?.coerceIn(0, 10_000_000) ?: 0)
                                            }
                                        },
                                        label = { Text("此 Key 每日字符上限（0 或留空为不限）") },
                                        singleLine = true,
                                        enabled = !state.busy,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }

                        if (slots.size < ServiceKeySlot.MAX_KEYS) {
                            OutlinedButton(
                                enabled = !state.busy,
                                onClick = vm::addKeySlot,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("＋ 添加 Key（${slots.size}/${ServiceKeySlot.MAX_KEYS}）") }
                        }
                    }

                    InsetDivider(startIndent = 0.dp)
                    Text(if (isMultiKey) "服务总用量与总上限" else "余额与用量", style = MaterialTheme.typography.titleSmall)
                    val balance = state.balances[draft.id]
                    if (savedService != null) {
                        Text("今日总计 ${usage.chars} 字 · ${usage.tokens} Token · ${usage.requests} 次请求", style = MaterialTheme.typography.bodySmall, color = Muted)
                        if (!isMultiKey && balance != null) {
                            Text(
                                "${balance.summary()} · 更新于 ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(balance.checkedAtMillis))}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (!isMultiKey) state.balanceErrors[draft.id]?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!isMultiKey) {
                                OutlinedButton(
                                    onClick = { vm.checkBalance(savedService, slots.first().id) },
                                    enabled = state.checkingBalanceId == null && !state.busy,
                                ) {
                                    Text(if (state.checkingBalanceId == "${draft.id}:${slots.first().id}") "正在查询…" else "查询余额")
                                }
                            }
                            if (usage.chars > 0 || usage.tokens > 0) {
                                TextButton(onClick = { vm.resetDailyUsage(savedService, null) }, enabled = !state.busy) {
                                    Text(if (isMultiKey) "清零服务今日总用量" else "清零今日用量")
                                }
                            }
                        }
                    }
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
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(if (isMultiKey) "服务每日总字符上限（所有 Key 合计）" else "每日字符上限（推荐防超用）", style = MaterialTheme.typography.labelMedium, color = Muted)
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
                        modifier = Modifier.fillMaxWidth(),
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
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            InsetGroupedSection(title = "高级设置", contentPadding = PaddingValues(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = { advanced = !advanced }) {
                        Text(if (advanced) "收起高级参数" else "展开高级参数")
                    }
                    if (advanced) {
                        Text("请求超时：${draft.timeoutSec} 秒", style = MaterialTheme.typography.bodyMedium)
                        Slider(draft.timeoutSec.toFloat(), { vm.updateDraft { d -> d.copy(timeoutSec = it.roundToInt()) } }, valueRange = 10f..300f, enabled = !state.busy)
                        OutlinedTextField(
                            draft.catalogPath,
                            { vm.updateDraft { d -> d.copy(catalogPath = it.take(512)) } },
                            enabled = !state.busy,
                            label = { Text("自定义音色目录路径（可选）") },
                            supportingText = { Text("官方 MiMo 留空即可。兼容服务可填写 /voices，返回 voices 数组，各项含 id、name、locale。") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("输出为 WAV。测试连接后保存只补充新音色，不覆盖已改过的参数。", style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
            }

            if (state.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (state.message.isNotBlank()) {
                Text(
                    text = state.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.busy) Muted else MaterialTheme.colorScheme.primary,
                )
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }

    if (showModelPicker) {
        ModelPickerSheet(
            selectedModel = draft.model,
            models = state.discoveredModels,
            loading = state.modelsLoading,
            error = state.modelsError,
            onRefresh = vm::fetchModels,
            onSelect = { chosen ->
                vm.updateDraft { d -> d.copy(model = chosen) }
                modelPreviewError = null
                showModelPicker = false
            },
            onDismiss = { showModelPicker = false },
        )
    }

    if (confirmModelPreview) {
        ConfirmDialog(
            title = "发送短句试听验证模型？",
            message = "将使用「${draft.model}」向当前服务发送一句短文（约 15 字），可能消耗额度；即使未返回有效音频也可能产生上游计费。",
            confirmLabel = "开始试听",
            dangerous = false,
            onConfirm = {
                confirmModelPreview = false
                runCatching { vm.previewModelDraft(main.voices, main.onlineServiceSpeedMultiplier) }.fold(
                    onSuccess = { modelPreviewError = null; playback.previewVoice(it) },
                    onFailure = { modelPreviewError = it.message ?: "无法发起试听验证" },
                )
            },
            onDismiss = { confirmModelPreview = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelPickerSheet(
    selectedModel: String,
    models: List<DiscoveredModel>,
    loading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by rememberSaveable { mutableStateOf("") }
    var showAllTab by rememberSaveable { mutableStateOf(false) }

    val recommendedCount = remember(models) { models.count { it.tier == ModelTier.RECOMMENDED } }
    val effectiveShowAll = showAllTab || recommendedCount == 0 || query.isNotBlank()
    val visible = remember(models, query, effectiveShowAll) {
        val q = query.trim().lowercase(java.util.Locale.US)
        val base = if (effectiveShowAll) models else models.filter { it.tier == ModelTier.RECOMMENDED }
        if (q.isEmpty()) base else base.filter { it.id.lowercase(java.util.Locale.US).contains(q) }
    }

    AppModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "选择语音模型",
                    style = MaterialTheme.typography.titleLarge,
                    color = Ink,
                    modifier = Modifier.weight(1f),
                )
                TextButton(enabled = !loading, onClick = onRefresh) {
                    Text(if (loading) "刷新中…" else "刷新")
                }
                IconButton(onClick = onDismiss) {
                    AppIconGlyph(AppIcon.CLOSE, size = 20.dp, tint = Muted, contentDescription = "关闭模型列表")
                }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            SearchField(value = query, onValueChange = { query = it }, placeholder = "搜索全部模型 ID")

            if (models.isNotEmpty() && recommendedCount > 0 && query.isBlank()) {
                val tabOptions = listOf(false to "推荐语音 ($recommendedCount)", true to "全部模型 (${models.size})")
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    tabOptions.forEachIndexed { idx, (all, label) ->
                        val selected = showAllTab == all
                        SegmentedButton(
                            selected = selected,
                            onClick = { showAllTab = all },
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = tabOptions.size),
                            colors = SegmentedButtonDefaults.colors(
                                activeContainerColor = MaterialTheme.colorScheme.primary,
                                activeContentColor = MaterialTheme.colorScheme.onPrimary,
                                inactiveContainerColor = MaterialTheme.colorScheme.surface,
                                inactiveContentColor = MaterialTheme.colorScheme.onSurface,
                            ),
                            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }

            if (!loading && visible.isEmpty() && error == null) {
                EmptyState(
                    message = if (models.isEmpty()) "尚未获取到模型列表，请检查接口地址与 API Key 后点「刷新」，或返回手动填写。"
                    else "没有匹配的模型，可更换关键词或返回手动输入。",
                )
            } else if (visible.isNotEmpty()) {
                InsetGroupedSection(
                    title = if (effectiveShowAll) "全部模型（${visible.size}）" else "推荐语音模型（${visible.size}）",
                    footnote = "所有返回模型均可选用；若所选模型不输出音频，首段合成会立即停止并提示更换。",
                ) {
                    visible.forEachIndexed { index, item ->
                        if (index > 0) InsetDivider(startIndent = 16.dp)
                        val isSelected = item.id == selectedModel.trim()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(item.id) }
                                .heightIn(min = 54.dp)
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = item.id,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = Ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    when (item.tier) {
                                        ModelTier.RECOMMENDED -> Badge(text = "推荐", highlight = true)
                                        ModelTier.CAUTION -> Badge(text = "注意", highlight = false)
                                        ModelTier.NEUTRAL -> Unit
                                    }
                                }
                                Text(
                                    text = item.note,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (item.tier == ModelTier.CAUTION) MaterialTheme.colorScheme.tertiary else Muted,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isSelected) {
                                AppIconGlyph(AppIcon.CHECK, size = 18.dp, tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun VoiceEditorPage(
    draft: ServiceVoiceDraft,
    online: OnlineServicesState,
    vm: OnlineServicesViewModel,
    main: MainUiState,
    playback: MainViewModel,
) {
    val voice = draft.voice
    val busy = online.busy
    val playing = main.isPreview && main.previewVoiceId != null
    val current = main.voices.firstOrNull { it.serviceId == draft.service.id }
    val isNewVoice = draft.service.voices.none { it.id == voice.id } || voice.remoteId.isBlank()
    var previewError by remember { mutableStateOf<String?>(null) }
    var advanced by rememberSaveable(draft.voice.id) { mutableStateOf(false) }
    LaunchedEffect(draft.service.id, draft.voice.id) {
        playback.stopPreview()
    }
    DisposableEffect(current?.contentRevision, current?.accountStamp) {
        onDispose { playback.stopPreview() }
    }
    fun update(transform: (ServiceVoice) -> ServiceVoice) {
        if (playing || main.previewError != null) playback.stopPreview()
        previewError = null
        vm.updateVoice(transform)
    }
    val stylePresets = listOf(
        "平稳旁白" to "平稳自然地朗读，咬字清晰，保持同一种声音。",
        "生动对白" to "自然地朗读人物对白，语气随内容变化，保持同一种声音。",
        "低沉稳重" to "用低沉稳重、略带磁性的语气朗读，节奏从容。",
        "轻声低语" to "用轻柔低语的语气缓慢朗读，情绪细腻。",
        "活泼明快" to "用轻快明亮、富有活力的语气朗读。",
    )


    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            InsetGroupedSection(title = "试听与播放", contentPadding = PaddingValues(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("使用当前参数合成一句短文，可能计费。取消编辑不会退回用量。", style = MaterialTheme.typography.bodySmall, color = Muted)
                    Button(enabled = !busy, onClick = {
                        if (playing) playback.stopPreview()
                        else runCatching { draft.preview(main.voices, main.onlineServiceSpeedMultiplier) }.fold(
                            onSuccess = { previewError = null; playback.previewVoice(it) },
                            onFailure = { previewError = it.message ?: "请检查音色参数" },
                        )
                    }) { Text(if (playing) "停止试听" else "试听当前参数") }
                    (online.error ?: previewError ?: main.previewError)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Text("默认语速：${String.format(java.util.Locale.US, "%.2fx", voice.speed)}（保持原声音调）", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        voice.speed,
                        { value -> update { it.copy(speed = ((value * 20f).roundToInt() / 20f).coerceIn(0.5f, 2f)) } },
                        valueRange = 0.5f..2.0f,
                        steps = 29,
                        enabled = !busy,
                    )
                    Text("音量：${(voice.volume * 100).roundToInt()}%", style = MaterialTheme.typography.bodyMedium)
                    Slider(voice.volume, { value -> update { it.copy(volume = value) } }, valueRange = 0f..1f, enabled = !busy)
                    MimoDefaults.voices.firstOrNull { it.remoteId == voice.remoteId }?.let { defaults ->
                        TextButton(
                            enabled = !busy,
                            onClick = { update { it.copy(instruction = defaults.instruction, volume = defaults.volume, speed = defaults.speed, pitch = defaults.pitch) } },
                        ) { Text("恢复推荐参数") }
                    }
                }
            }

            InsetGroupedSection(title = "风格指令", contentPadding = PaddingValues(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("常用风格预设（点按快速填入指令）", style = MaterialTheme.typography.labelMedium, color = Muted)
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
                    OutlinedTextField(
                        voice.instruction,
                        { text -> update { it.copy(instruction = text.take(2000)) } },
                        label = { Text("风格指令（可空）") },
                        enabled = !busy,
                        minLines = 3,
                        supportingText = { Text("控制情绪与表达风格；指令不会作为正文朗读。") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            InsetGroupedSection(title = "音色信息", contentPadding = PaddingValues(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(voice.name, { text -> update { it.copy(name = text.take(80)) } }, label = { Text("显示名称") }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                    if (isNewVoice) {
                        OutlinedTextField(
                            voice.remoteId,
                            { text -> update { it.copy(remoteId = text.take(128)) } },
                            label = { Text("服务音色 ID（必填）") },
                            supportingText = { Text("填写服务商接口对应的音色标识，如 白桦、mimo_default") },
                            enabled = !busy,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            voice.locale,
                            { text -> update { it.copy(locale = text.take(32)) } },
                            label = { Text("语言代码") },
                            supportingText = { Text("例如 zh-CN、en-US 或 und") },
                            enabled = !busy,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Text("声音分类", style = MaterialTheme.typography.labelMedium, color = Muted)
                    app.noveltts.ui.common.FilterChipRow(
                        listOf(1 to "男声", 2 to "女声", -1 to "未标注"),
                        voice.gender,
                        { gender -> update { it.copy(gender = gender) } },
                        enabled = !busy,
                    )
                }
            }

            if (!isNewVoice) {
                InsetGroupedSection(title = "高级参数", contentPadding = PaddingValues(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "收起" else "服务音色 ID 与语言") }
                        if (advanced) {
                            OutlinedTextField(voice.remoteId, { text -> update { it.copy(remoteId = text.take(128)) } }, label = { Text("服务音色 ID") }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(voice.locale, { text -> update { it.copy(locale = text.take(32)) } }, label = { Text("语言") }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }
}
