package app.noveltts.ui.packs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noveltts.data.voicepack.VoicePack
import app.noveltts.data.voicepack.VoicePackFormat
import app.noveltts.data.voicepack.VoiceCosts
import app.noveltts.data.voicepack.VoiceCostInfo
import app.noveltts.ui.common.VoiceCostSummary
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.Badge
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.EmptyState
import app.noveltts.ui.common.SectionCard
import app.noveltts.ui.common.SectionTitle
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted

@Composable
fun PacksPage(state: MainUiState, viewModel: MainViewModel, onImport: () -> Unit, initialPackId: String? = null) {
    var resetOverrides by rememberSaveable { mutableStateOf(false) }
    var pendingRemoval by remember { mutableStateOf<VoicePack?>(null) }
    var onlinePackId by rememberSaveable { mutableStateOf<String?>(null) }
    var catalogExpanded by rememberSaveable { mutableStateOf(state.catalogUrl.isNotBlank() || state.catalog.isNotEmpty()) }
    state.packs.firstOrNull { it.id == onlinePackId }?.let { pack ->
        androidx.compose.runtime.key(pack.id, pack.contentRevision) {
            OnlinePackDialog(pack, state.voiceOverrides, viewModel::refreshAll) { onlinePackId = null }
        }
    }
    var browsingPackId by rememberSaveable { mutableStateOf(initialPackId) }

    if (resetOverrides) ConfirmDialog(
        title = "重置音色配置？",
        message = "将恢复语音包默认设置。原配置文件会另存保留，角色和语音包不受影响。",
        confirmLabel = "重置",
        dangerous = true,
        onConfirm = { resetOverrides = false; viewModel.resetVoiceOverrides() },
        onDismiss = { resetOverrides = false },
    )

    val unavailable = remember(state.voices) {
        state.voices.filter { !it.usable }.groupingBy { it.unusableReason ?: "未知原因" }.eachCount()
    }
    val voicesByPack = remember(state.voices) { state.voices.groupBy { it.packId } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "actions") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = onImport, enabled = state.packBusyId == null) {
                        AppIconGlyph(AppIcon.DOWNLOAD, size = 18.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("导入本地 zip")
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
                if (state.packProgress in 0..100) {
                    LinearProgressIndicator(
                        progress = { state.packProgress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                state.packStatus?.let { message ->
                    Text(text = message, style = MaterialTheme.typography.bodySmall, color = Ink)
                }
            }
        }

        if (state.voiceOverridesError != null || state.packProblems.isNotEmpty() || unavailable.isNotEmpty()) {
            item(key = "alerts") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.voiceOverridesError?.let { error ->
                        SectionCard {
                            Text("音色配置无法读取：$error", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            Text("暂按语音包默认配置朗读；修复前无法保存音色设置。", style = MaterialTheme.typography.bodySmall, color = Muted)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = viewModel::recoverVoiceOverrides) { Text("恢复备份") }
                                TextButton(onClick = { resetOverrides = true }) { Text("重置配置") }
                            }
                        }
                    }
                    state.packProblems.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    unavailable.forEach { (reason, count) ->
                        Text("$count 个音色不可用：$reason", style = MaterialTheme.typography.labelSmall, color = Muted)
                    }
                }
            }
        }

        item(key = "installed-title") { SectionTitle("已安装（${state.packs.size}）") }
        if (state.packs.isEmpty()) {
            item(key = "installed-empty") {
                EmptyState("还没有语音包。可导入本地 zip，或打开在线目录刷新下载。", icon = AppIcon.FOLDER)
            }
        } else {
            items(state.packs, key = { "pack:${it.id}" }) { pack ->
                val packVoices = voicesByPack[pack.id].orEmpty()
                val availableCount = remember(packVoices) { packVoices.count { it.usable } }
                val costs = remember(packVoices) { packVoices.map { VoiceCosts.describe(it) }.distinct() }
                PackCard(
                    pack = pack,
                    busy = state.packBusyId != null,
                    availableCount = availableCount,
                    costs = costs,
                    onOnline = { onlinePackId = pack.id },
                    onBrowse = { browsingPackId = pack.id },
                    onRecheck = { viewModel.refreshVoices() },
                    onRemove = { pendingRemoval = pack },
                )
            }
        }

        if (catalogExpanded || state.catalog.isNotEmpty()) {
            item(key = "catalog-title") { SectionTitle("在线语音包（${state.catalog.size}）") }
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

    // 按 id 取当前包：包被删除或重新导入后，弹窗随状态关闭或刷新。
    state.packs.firstOrNull { it.id == browsingPackId }?.let { pack ->
        PackVoicesSheet(
            pack = pack,
            state = state,
            viewModel = viewModel,
            onDismiss = { browsingPackId = null },
        )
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

@Composable
private fun PackCard(
    pack: VoicePack,
    busy: Boolean,
    availableCount: Int,
    costs: List<VoiceCostInfo>,
    onOnline: () -> Unit,
    onBrowse: () -> Unit,
    onRecheck: () -> Unit,
    onRemove: () -> Unit,
) {
    var showMore by remember(pack.id) { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val hasOnlineConfig = pack.format == VoicePackFormat.ONLINE_YAML || pack.connection?.auth == "baidu-token"
    val hasRecheck = pack.isOriginal && pack.connection != null

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                        .clickable(enabled = pack.voices.isNotEmpty(), role = Role.Button, onClickLabel = "浏览${pack.name}音色") {
                            onBrowse()
                        },
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "${pack.name}  v${pack.version}",
                            fontWeight = FontWeight.SemiBold,
                            color = Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Badge(
                            text = when (pack.format) {
                                VoicePackFormat.ONLINE_YAML -> "在线包"
                                VoicePackFormat.ORIGINAL_YAML -> "原版包"
                            },
                        )
                    }
                    val meta = buildString {
                        append("可用 $availableCount / 共 ${pack.voices.size} 个音色")
                        if (pack.author.isNotBlank()) append(" · ${pack.author}")
                    }
                    Text(text = meta, style = MaterialTheme.typography.labelSmall, color = Muted)
                }
                Box {
                    IconButton(onClick = { showMore = true }, enabled = !busy) {
                        AppIconGlyph(AppIcon.MORE, contentDescription = "${pack.name}的更多操作")
                    }
                    DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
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
            costs.forEach { VoiceCostSummary(it) }
            if (costs.isEmpty()) VoiceCostSummary(VoiceCostInfo("费用未确认", "请核对提供方的费用与授权条件。"))
            if (pack.description.isNotBlank()) {
                Text(
                    text = pack.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (pack.engines.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    pack.engines.forEach { engine ->
                        val count = pack.voices.count { it.engineCode == engine.code }
                        Badge(
                            text = "${engine.code} $count" + if (engine.supported) "" else " · 未支持",
                            highlight = engine.supported,
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (pack.voices.isNotEmpty()) {
                    OutlinedButton(onClick = onBrowse) {
                        Text("浏览音色")
                    }
                }
                if (hasOnlineConfig) {
                    TextButton(onClick = onOnline, enabled = !busy) {
                        Text("账号与参数")
                    }
                }
            }
        }
    }
}
