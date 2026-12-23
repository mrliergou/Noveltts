package app.noveltts.ui.packs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.noveltts.data.voicepack.VoiceConnectivity
import app.noveltts.data.voicepack.VoiceCostInfo
import app.noveltts.data.voicepack.VoiceCosts
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoiceNetworkCounts
import app.noveltts.data.voicepack.VoicePack
import app.noveltts.data.voicepack.VoicePackFormat
import app.noveltts.data.voicepack.networkCounts
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.EmptyState
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.LocalTabReselectTick
import app.noveltts.ui.common.VoiceConnectivityFilter
import app.noveltts.ui.common.VoiceCostSummary
import app.noveltts.ui.common.WideContentContainer
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.LocalVisualPreferences
import app.noveltts.ui.theme.Muted

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PacksPage(state: MainUiState, viewModel: MainViewModel, onImport: () -> Unit, onInspectPack: (String) -> Unit) {
    val listState = rememberLazyListState()
    val reselectTick = LocalTabReselectTick.current
    var handledTick by rememberSaveable { mutableStateOf(reselectTick) }
    LaunchedEffect(reselectTick) {
        if (reselectTick != handledTick) listState.animateScrollToItem(0)
        handledTick = reselectTick
    }

    var resetOverrides by rememberSaveable { mutableStateOf(false) }
    var pendingRemoval by remember { mutableStateOf<VoicePack?>(null) }
    var onlinePackId by rememberSaveable { mutableStateOf<String?>(null) }
    var catalogExpanded by rememberSaveable { mutableStateOf(state.catalogUrl.isNotBlank() || state.catalog.isNotEmpty()) }
    state.packs.firstOrNull { it.id == onlinePackId }?.let { pack ->
        androidx.compose.runtime.key(pack.id, pack.contentRevision) {
            OnlinePackDialog(pack, state.voiceOverrides, viewModel::refreshAll) { onlinePackId = null }
        }
    }

    if (resetOverrides) ConfirmDialog(
        title = "重置音色配置？",
        message = "将恢复语音包默认设置。原配置文件会另存保留，角色和语音包不受影响。",
        confirmLabel = "重置",
        dangerous = true,
        onConfirm = { resetOverrides = false; viewModel.resetVoiceOverrides() },
        onDismiss = { resetOverrides = false },
    )

    var connectivity by rememberSaveable { mutableStateOf(VoiceConnectivity.ALL) }
    val voicesByPack = remember(state.voices) {
        state.voices.filter { it.serviceId == null }.groupBy { it.packId }
    }
    val networks = remember(state.packs, voicesByPack) {
        state.packs.associate { it.id to voicesByPack[it.id].orEmpty().networkCounts() }
    }
    val visiblePacks = remember(state.packs, networks, connectivity) {
        state.packs.filter { networks.getValue(it.id).includes(connectivity) }
    }
    val alerts = state.voiceOverridesError != null || state.packProblems.isNotEmpty()
    val imported = state.lastPackImport?.let { result -> state.packs.firstOrNull(result::matches) }
    var located by rememberSaveable { mutableStateOf<String?>(null) }
    val importKey = imported?.let { "${it.id}:${it.installedAt}:${it.contentRevision}" }
    val alternative = remember(state.packs, voicesByPack) {
        state.packs.firstOrNull { pack -> voicesByPack[pack.id].orEmpty().any { it.usable } }
    }
    val reducedMotion = LocalVisualPreferences.current.reducedMotion
    val compact = LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < 360f
    val target = imported?.let { pack -> visiblePacks.indexOfFirst { it.id == pack.id } } ?: -1
    LaunchedEffect(importKey, target, located, alerts) {
        if (importKey == null || located == importKey) return@LaunchedEffect
        if (target < 0) {
            connectivity = VoiceConnectivity.ALL
            return@LaunchedEffect
        }
        // 操作区、可选的配置错误区和列表标题排在已安装项之前。
        val index = target + if (alerts) 3 else 2
        if (reducedMotion) listState.scrollToItem(index) else listState.animateScrollToItem(index)
        located = importKey
    }

    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = if (compact) 12.dp else 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // 精简顶部操作栏：去掉原大动作卡片，首屏直接展示已安装语音包。
            item(key = "actions") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(onClick = onImport, enabled = state.packBusyId == null) {
                            AppIconGlyph(AppIcon.DOWNLOAD, size = 18.dp)
                            Spacer(Modifier.width(6.dp))
                            Text("导入 ZIP")
                        }
                        OutlinedButton(onClick = { catalogExpanded = !catalogExpanded }) {
                            AppIconGlyph(AppIcon.GLOBE, size = 18.dp)
                            Spacer(Modifier.width(6.dp))
                            Text(if (catalogExpanded) "收起目录" else "在线目录")
                        }
                        if (state.isImportingPack) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        }
                    }
                    if (catalogExpanded) {
                        InsetGroupedSection(contentPadding = PaddingValues(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = state.catalogUrl,
                                    onValueChange = viewModel::setCatalogUrl,
                                    label = { Text("在线目录地址") },
                                    placeholder = { Text("https://…/catalog.json") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                Button(onClick = { viewModel.refreshCatalog() }, enabled = state.packBusyId == null) {
                                    AppIconGlyph(AppIcon.REFRESH, size = 18.dp)
                                    Spacer(Modifier.width(4.dp))
                                    Text("刷新")
                                }
                            }
                        }
                    }
                    if (state.packProgress in 0..100) {
                        LinearProgressIndicator(
                            progress = { state.packProgress / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (imported != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val count = voicesByPack[imported.id].orEmpty().count { it.usable }
                            Text("已导入「${imported.name}」 · $count / ${imported.voices.size} 可用",
                                modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Ink)
                            TextButton(onClick = { located = null }) { Text("查看") }
                        }
                    } else state.packStatus?.let { message ->
                        Text(text = message, style = MaterialTheme.typography.bodySmall, color = Ink)
                    }
                }
            }

            if (alerts) {
                item(key = "alerts") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.voiceOverridesError?.let { error ->
                            InsetGroupedSection(contentPadding = PaddingValues(14.dp)) {
                                Text("音色配置无法读取：$error", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                Text("暂按语音包默认配置朗读；修复前无法保存音色设置。", style = MaterialTheme.typography.bodySmall, color = Muted)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = viewModel::recoverVoiceOverrides) { Text("恢复备份") }
                                    TextButton(onClick = { resetOverrides = true }) { Text("重置配置") }
                                }
                            }
                        }
                        state.packProblems.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }

            if (state.packs.isEmpty()) {
                item(key = "installed-empty") {
                    EmptyState("还没有语音包。可导入本地 zip，或打开在线目录刷新下载。", icon = AppIcon.FOLDER)
                }
            } else {
                item(key = "installed-title") {
                    Column {
                        Text(
                            text = "已安装语音包（${visiblePacks.size}）",
                            style = MaterialTheme.typography.labelMedium,
                            color = Muted,
                            modifier = Modifier.padding(start = 16.dp),
                        )
                        if (connectivity != VoiceConnectivity.ALL ||
                            networks.values.any { it.offline > 0 } && networks.values.any { it.online > 0 }
                        ) {
                            VoiceConnectivityFilter(connectivity) { connectivity = it }
                        }
                    }
                }
                if (visiblePacks.isEmpty()) {
                    item(key = "installed-filter-empty") {
                        EmptyState("没有含${connectivity.label}音色的语音包，选择「全部」查看所有包。")
                    }
                }
                items(visiblePacks, key = { "pack:${it.id}" }) { pack ->
                    val packVoices = voicesByPack[pack.id].orEmpty()
                    InsetGroupedSection {
                        PackListRow(
                            pack = pack,
                            compact = compact,
                            busy = state.packBusyId != null,
                            availableCount = remember(packVoices) { packVoices.count { it.usable } },
                            network = networks.getValue(pack.id),
                            voices = packVoices,
                            justImported = imported?.id == pack.id,
                            focusAfterImport = imported?.id == pack.id && located != importKey,
                            onAlternative = alternative?.takeIf { it.id != pack.id }?.let { other ->
                                { onInspectPack(other.id) }
                            },
                            onImport = onImport,
                            onLicense = { viewModel.openSettingsDetail(app.noveltts.ui.settings.SettingsDetailPage.INTEGRATION) },
                            costs = remember(packVoices) { packVoices.map { VoiceCosts.describe(it) }.distinct() },
                            unavailable = remember(packVoices) {
                                packVoices.filter { !it.usable }.groupingBy { it.unusableReason ?: "暂不可用" }.eachCount()
                            },
                            onOnline = { onlinePackId = pack.id },
                            onBrowse = {
                                if (packVoices.none { it.userEnabled }) onInspectPack(pack.id)
                                else viewModel.openPackVoices(pack.id)
                            },
                            onCheck = { viewModel.openPackVoices(pack.id, checkVoices = true) },
                            onRecheck = { viewModel.refreshVoices() },
                            onRemove = { pendingRemoval = pack },
                        )
                    }
                }
            }

            if (catalogExpanded || state.catalog.isNotEmpty()) {
                item(key = "catalog-title") {
                    Text(
                        text = "可下载的语音包（${state.catalog.size}）",
                        style = MaterialTheme.typography.labelMedium,
                        color = Muted,
                        modifier = Modifier.padding(start = 16.dp),
                    )
                }
                if (state.catalog.isEmpty()) {
                    item(key = "catalog-empty") {
                        EmptyState("填写目录地址后点「刷新」，这里会列出可下载的语音包。")
                    }
                } else {
                    items(state.catalog, key = { "catalog:${it.id}:${it.url}" }) { entry ->
                        CatalogRow(
                            entry = entry,
                            installState = entry.installState(state.packs),
                            busy = state.packBusyId == entry.id,
                            enabled = state.packBusyId == null,
                            onDownload = { viewModel.downloadPack(entry) },
                        )
                    }
                }
            }
        }
    }

    pendingRemoval?.let { pack ->
        ConfirmDialog(
            title = "删除语音包",
            message = "确定删除「${pack.name}」？其中 ${pack.voices.size} 个音色将不可用，引用它们的规则会回落到默认音色。",
            dangerous = true,
            onConfirm = {
                viewModel.removePack(pack)
                pendingRemoval = null
            },
            onDismiss = { pendingRemoval = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PackListRow(
    pack: VoicePack,
    compact: Boolean,
    busy: Boolean,
    availableCount: Int,
    network: VoiceNetworkCounts,
    voices: List<VoiceDescriptor>,
    justImported: Boolean,
    focusAfterImport: Boolean,
    onAlternative: (() -> Unit)?,
    onImport: () -> Unit,
    onLicense: () -> Unit,
    costs: List<VoiceCostInfo>,
    unavailable: Map<String, Int>,
    onOnline: () -> Unit,
    onBrowse: () -> Unit,
    onCheck: () -> Unit,
    onRecheck: () -> Unit,
    onRemove: () -> Unit,
) {
    var showMore by remember(pack.id) { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val hasOnlineConfig = pack.format == VoicePackFormat.ONLINE_YAML ||
        pack.allConnections().any { it.auth != "none" }
    val hasRecheck = pack.isOriginal && pack.allConnections().isNotEmpty()

    var expanded by rememberSaveable(pack.id, pack.contentRevision) { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(focusAfterImport) {
        if (focusAfterImport && pack.voices.isNotEmpty()) focus.requestFocus()
    }
    val unsupported = remember(pack) { pack.allEnginesUnsupported() }
    val action = remember(voices, hasOnlineConfig) { packAction(voices, hasOnlineConfig) }
    val symbol = when {
        network.total == 0 -> AppIcon.WARNING
        network.mixed -> AppIcon.SWAP
        network.online > 0 -> AppIcon.GLOBE
        else -> AppIcon.FOLDER
    }
    val tone = if (unsupported) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier.weight(1f).focusRequester(focus)
                    .clickable(enabled = pack.voices.isNotEmpty(), role = Role.Button,
                        onClickLabel = "浏览${pack.name}音色", onClick = onBrowse)
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppIconGlyph(symbol, size = if (compact) 24.dp else 30.dp, tint = tone)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (justImported) {
                        Text("刚刚导入", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    Text(pack.name, style = MaterialTheme.typography.titleMedium, color = Ink)
                    if (unsupported) {
                        Text("暂不支持此包的合成引擎", style = MaterialTheme.typography.bodyMedium, color = tone)
                    }
                    val count = "$availableCount / ${pack.voices.size} 可用"
                    Text(
                        text = if (unsupported || network.total == 0) count else "${network.label} · $count",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (availableCount == 0 && action != PackAction.HIDDEN) MaterialTheme.colorScheme.tertiary else Muted,
                    )
                }
                if (pack.voices.isNotEmpty()) {
                    AppIconGlyph(AppIcon.CHEVRON_RIGHT, size = 16.dp, tint = Muted)
                }
            }
            Box {
                IconButton(onClick = { showMore = true }, enabled = !busy) {
                    AppIconGlyph(AppIcon.MORE, size = 20.dp, contentDescription = "${pack.name}的更多操作")
                }
                DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                    if (hasOnlineConfig) {
                        DropdownMenuItem(
                            text = { Text("账号与参数") },
                            onClick = { showMore = false; onOnline() },
                        )
                    }
                    if (hasRecheck) {
                        DropdownMenuItem(
                            text = { Text("重新检查在线音色") },
                            onClick = {
                                showMore = false
                                app.noveltts.data.voicepack.OnlineVoiceAccess.clear(pack.id)
                                app.noveltts.data.voicepack.VoicePackEvents.notifyChanged(context)
                                onRecheck()
                                onBrowse()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("删除语音包", color = MaterialTheme.colorScheme.error) },
                        onClick = { showMore = false; onRemove() },
                    )
                }
            }
        }
        Column(modifier = Modifier.padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!unsupported && network.total < pack.voices.size) {
                val reason = pack.unlistedVoiceReason("发音人映射待核对", "尚未接入")
                Text("${pack.voices.size - network.total} 个音色$reason", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            unavailable.forEach { (reason, count) ->
                Text("$count 个音色 · $reason", style = MaterialTheme.typography.bodyMedium,
                    color = if (action == PackAction.HIDDEN) Muted else MaterialTheme.colorScheme.tertiary)
            }
            if (costs.isEmpty()) {
                Text("费用未确认", style = MaterialTheme.typography.labelSmall, color = Muted)
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    costs.forEach { VoiceCostSummary(it) }
                }
            }
        }
        InsetDivider(0.dp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (action) {
                PackAction.IMPORT -> if (onAlternative != null) {
                    TextButton(onClick = onAlternative) { Text("浏览其他可用音色") }
                } else TextButton(enabled = !busy, onClick = onImport) { Text("导入其他包") }
                PackAction.MODEL -> TextButton(enabled = !busy, onClick = onImport) { Text("导入完整包") }
                PackAction.LICENSE -> TextButton(onClick = onLicense) { Text("配置许可证") }
                PackAction.ACCOUNT -> TextButton(enabled = !busy, onClick = onOnline) { Text("账号与参数") }
                PackAction.HIDDEN -> TextButton(onClick = onBrowse) { Text("查看已隐藏") }
                PackAction.CHECK -> TextButton(onClick = onCheck) { Text("前往复测") }
                PackAction.BROWSE -> if (availableCount < pack.voices.size) {
                    TextButton(onClick = onBrowse) { Text("查看音色") }
                }
            }
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.semantics {
                stateDescription = if (expanded) "已展开" else "已收起"
            }) {
                Text(if (expanded) "收起详情" else "技术详情")
                AppIconGlyph(if (expanded) AppIcon.CHEVRON_UP else AppIcon.CHEVRON_DOWN, size = 16.dp)
            }
        }
        if (expanded) {
            PackTechnicalDetails(pack)
        }
    }
}

internal enum class PackAction { IMPORT, MODEL, LICENSE, ACCOUNT, HIDDEN, CHECK, BROWSE }

internal fun VoicePack.allEnginesUnsupported() = voices.isNotEmpty() && voices.all { voice ->
    engines.none { it.code == voice.engineCode && it.supported }
}

internal fun VoicePack.unlistedVoiceReason(baiduMapping: String, unsupported: String): String =
    if (engines.any { it.code == app.noveltts.data.voicepack.OnlinePack.BAIDU && it.supported } &&
        engines.none { !it.supported }) baiduMapping else unsupported

internal fun packAction(voices: List<VoiceDescriptor>, hasOnlineConfig: Boolean): PackAction {
    if (voices.isEmpty()) return PackAction.IMPORT
    val blocked = voices.filter { it.userEnabled && !it.usable }
    return when {
        voices.none { it.userEnabled } -> PackAction.HIDDEN
        hasOnlineConfig && blocked.any { it.requiresAccount && (it.accountStamp == null || it.onlineStatus in listOf(401, 403)) } ->
            PackAction.ACCOUNT
        blocked.any { it.licenseRequired && !it.modelMissing && it.licenseFile == null } -> PackAction.LICENSE
        blocked.any { it.modelMissing } -> PackAction.MODEL
        blocked.any(app.noveltts.engine.PackVoiceCheck::eligible) -> PackAction.CHECK
        else -> PackAction.BROWSE
    }
}

@Composable
internal fun PackTechnicalDetails(pack: VoicePack) {
    val author = pack.author.takeIf { it.isNotBlank() && it != "原版语音包" }
    val format = if (pack.isOriginal) "原版双 YAML" else "online.yaml"
    val counts = remember(pack) { pack.voices.groupingBy { it.engineCode }.eachCount() }
    Column(Modifier.fillMaxWidth().padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(listOfNotNull("v${pack.version}", format, author).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Muted)
        if (pack.description.isNotBlank()) {
            Text(pack.description, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        if (remember(pack) { pack.allEnginesUnsupported() }) {
            Text("当前版本未接入以下引擎，重复导入同一文件无效。", style = MaterialTheme.typography.bodyMedium, color = Ink)
        }
        counts.forEach { (code, count) ->
            val supported = pack.engines.any { it.code == code && it.supported }
            Text(
                "${code ?: "未知引擎"} · $count 个音色" + if (supported) "" else " · 暂不支持",
                style = MaterialTheme.typography.labelMedium,
                color = if (supported) Muted else MaterialTheme.colorScheme.tertiary,
            )
        }
    }
}
