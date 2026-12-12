package app.noveltts.ui.packs

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoiceHidePreset
import app.noveltts.data.voicepack.VoiceLocaleBucket
import app.noveltts.data.voicepack.VoiceLocaleCuration
import app.noveltts.data.voicepack.VoicePack
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.AppModalBottomSheet
import app.noveltts.ui.common.EmptyState
import app.noveltts.ui.common.FilterChipRow
import app.noveltts.ui.common.PackHeader
import app.noveltts.ui.common.SearchField
import app.noveltts.ui.common.VoiceFilterControls
import app.noveltts.ui.common.VoiceOptionCard
import app.noveltts.ui.common.rememberVoiceFilters
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.launch

private enum class PackVoiceVisibility { VISIBLE, HIDDEN, ALL }

/**
 * 语音包的全部音色浏览弹窗：支持搜索、按语种快捷批量隐藏、多选批量隐藏/恢复、试听与发音人设置。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun PackVoicesSheet(
    pack: VoicePack,
    state: MainUiState,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
) {
    DisposableEffect(Unit) { onDispose { viewModel.stopPreview() } }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var visibility by rememberSaveable { mutableStateOf(PackVoiceVisibility.VISIBLE) }
    val filters = rememberVoiceFilters(shared = false)
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var multiSelect by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var batchBusy by remember { mutableStateOf(false) }
    var batchNotice by remember { mutableStateOf<String?>(null) }

    val voices = remember(state.voices, pack.id) { state.voices.filter { it.packId == pack.id } }
    val hiddenVoices = remember(voices) { voices.filter { !it.userEnabled } }
    val unknownLocaleCount = remember(voices) {
        voices.count { it.userEnabled && VoiceLocaleCuration.classifyLocale(it.localeTag) == VoiceLocaleBucket.UNKNOWN }
    }
    val presetTargets = remember(voices) {
        VoiceHidePreset.entries.mapNotNull { preset ->
            val targets = VoiceLocaleCuration.targetsForPreset(voices, preset)
            if (targets.isEmpty()) null else preset to targets
        }
    }
    val visible = remember(voices, query, filters.value, visibility) {
        voices.filter { voice ->
            val matchesVis = when (visibility) {
                PackVoiceVisibility.VISIBLE -> voice.userEnabled
                PackVoiceVisibility.HIDDEN -> !voice.userEnabled
                PackVoiceVisibility.ALL -> true
            }
            matchesVis && filters.value.matches(voice, query)
        }
    }
    val groups: List<Pair<String, List<VoiceDescriptor>>> = remember(visible) {
        visible.map { it.engineCode }.distinct().map { engine ->
            engine to visible
                .filter { it.engineCode == engine }
                .sortedWith(compareByDescending<VoiceDescriptor> { it.usable }.thenBy { it.displayName })
        }
    }
    var checking by rememberSaveable(pack.id) { mutableStateOf(false) }
    if (checking) androidx.compose.runtime.key(pack.id, pack.contentRevision, voices.firstOrNull()?.accountStamp) {
        PackVoiceCheckDialog(visible, viewModel::checkPackVoice) { checking = false; viewModel.refreshAll() }
    }
    val unlisted = pack.voices.size - voices.size
    val hideThenDismiss: () -> Unit = {
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }
    val applyBatch: (Collection<String>, Boolean, String) -> Unit = { ids, show, successPrefix ->
        if (!batchBusy && ids.isNotEmpty()) {
            scope.launch {
                batchBusy = true
                val res = viewModel.setVoicesVisible(ids, show)
                batchNotice = res.fold(
                    onSuccess = { count -> "$successPrefix $count 个音色" },
                    onFailure = { err -> "操作失败：${err.message ?: err.javaClass.simpleName}" },
                )
                selectedIds = emptyList()
                batchBusy = false
            }
        }
    }

    voices.firstOrNull { it.systemName == editingId }?.let { voice ->
        VoiceOverrideEditor(voice, state.voiceOverrides[voice.systemName], viewModel) { editingId = null }
    }
    AppModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "header") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${pack.name} 的音色",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Ink,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = hideThenDismiss) {
                        AppIconGlyph(icon = AppIcon.CLOSE, size = 18.dp, modifier = Modifier.padding(end = 4.dp))
                        Text("关闭")
                    }
                }
            }
            item(key = "actions-top") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (voices.any { it.isOnline }) {
                        TextButton(onClick = { checking = true }) { Text("阅读前测试音色") }
                    }
                    TextButton(
                        onClick = {
                            multiSelect = !multiSelect
                            selectedIds = emptyList()
                        },
                        enabled = state.voiceOverridesError == null && !batchBusy,
                    ) {
                        Text(if (multiSelect) "退出批量选择" else "批量选择")
                    }
                }
            }
            item(key = "search") {
                SearchField(value = query, onValueChange = { query = it }, placeholder = "搜索音色或引擎")
            }
            item(key = "filter") {
                FilterChipRow(
                    options = listOf(
                        PackVoiceVisibility.VISIBLE to "显示中",
                        PackVoiceVisibility.HIDDEN to "已隐藏 (${hiddenVoices.size})",
                        PackVoiceVisibility.ALL to "全部",
                    ),
                    selected = visibility,
                    onSelect = {
                        visibility = it
                        selectedIds = emptyList()
                    },
                )
                VoiceFilterControls(voices, filters, allowSource = false, scopeLabel = "当前包：${pack.name}")
            }
            if (visibility != PackVoiceVisibility.HIDDEN && presetTargets.isNotEmpty() && state.voiceOverridesError == null) {
                item(key = "locale-presets") {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        presetTargets.forEach { (preset, targets) ->
                            FilterChip(
                                selected = false,
                                enabled = !batchBusy,
                                onClick = { applyBatch(targets, false, "已隐藏") },
                                label = { Text("${preset.label} (${targets.size})") },
                            )
                        }
                    }
                    if (unknownLocaleCount > 0) {
                        Text(
                            text = "包内 $unknownLocaleCount 个未标注语种的音色将安全保留，不会被快捷语种预设误隐藏。",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                        )
                    }
                }
            }
            if (visibility == PackVoiceVisibility.HIDDEN && hiddenVoices.isNotEmpty() && state.voiceOverridesError == null) {
                item(key = "restore-all") {
                    OutlinedButton(
                        onClick = { applyBatch(hiddenVoices.map { it.systemName }, true, "已恢复显示") },
                        enabled = !batchBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("恢复全部已隐藏音色（${hiddenVoices.size}）")
                    }
                }
            }
            if (multiSelect && selectedIds.isNotEmpty() && state.voiceOverridesError == null) {
                item(key = "batch-bar") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { applyBatch(selectedIds, false, "已隐藏") },
                            enabled = !batchBusy,
                            modifier = Modifier.weight(1f),
                        ) { Text("隐藏已选 (${selectedIds.size})") }
                        OutlinedButton(
                            onClick = { applyBatch(selectedIds, true, "已恢复显示") },
                            enabled = !batchBusy,
                            modifier = Modifier.weight(1f),
                        ) { Text("恢复已选 (${selectedIds.size})") }
                    }
                }
            }
            batchNotice?.let { notice ->
                item(key = "batch-notice") {
                    Text(text = notice, style = MaterialTheme.typography.labelMedium, color = Accent)
                }
            }
            item(key = "classification") {
                Text(
                    "男声 ${voices.count { it.gender == 1 }} · 女声 ${voices.count { it.gender == 2 }} · 未标注 ${voices.count { it.gender !in 1..2 }}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Muted,
                )
            }
            item(key = "count") {
                Text(
                    text = state.previewError ?: state.statusMessage.takeIf { state.previewVoiceId != null }.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink,
                    minLines = 1,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Text(
                    text = "可用 ${voices.count { it.usable }} / 已隐藏 ${hiddenVoices.size} / 共 ${pack.voices.size} 个音色（当前显示 ${visible.size} 个）",
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                )
            }
            if (unlisted > 0 && visibility == PackVoiceVisibility.ALL) {
                val registered = voices.mapTo(HashSet()) { it.systemName }
                val declared = pack.voices.filter { voice ->
                    app.noveltts.data.voicepack.VoiceRegistry.systemName(pack.id, voice.engineCode.orEmpty(), voice.code) !in registered &&
                        filters.value.matchesDeclared(voice, query)
                }
                items(declared.size) { i ->
                    val v = declared[i]
                    val reason = if (pack.connection?.auth == "baidu-token") "百度音色映射待核对" else "暂未支持此引擎"
                    Text("${v.name} · ${v.engineCode ?: "未知引擎"} · $reason", color = Muted)
                }
            }
            if (visible.isEmpty() && (unlisted == 0 || visibility != PackVoiceVisibility.ALL)) {
                item(key = "empty") {
                    EmptyState(
                        when {
                            voices.isEmpty() -> "这个语音包里没有可列出的音色。"
                            visibility == PackVoiceVisibility.HIDDEN -> "当前没有已隐藏的音色。"
                            else -> "没有匹配的音色，换个关键词或筛选条件试试。"
                        },
                    )
                }
            } else {
                groups.forEach { (engine, engineVoices) ->
                    stickyHeader(key = "engine:$engine") {
                        PackHeader(name = engine, count = engineVoices.size)
                    }
                    items(engineVoices, key = { "voice:${it.systemName}" }) { voice ->
                        val playing = state.previewVoiceId == voice.systemName
                        val isSelected = voice.systemName in selectedIds
                        val togglePreview: () -> Unit = {
                            if (playing) viewModel.stopPreview() else viewModel.previewVoice(voice)
                        }
                        val onRowClick: () -> Unit = if (multiSelect) {
                            {
                                selectedIds = if (isSelected) selectedIds - voice.systemName else selectedIds + voice.systemName
                            }
                        } else {
                            togglePreview
                        }
                        VoiceOptionCard(
                            voice = voice,
                            selected = multiSelect && isSelected,
                            onClick = onRowClick,
                            onPreview = togglePreview.takeIf { voice.usable },
                            playing = playing,
                        )
                        if (voice.isOnline && voice.usable) Text(
                            if (voice.onlineStatus == 200) "本次运行已成功合成" else "尚待音色测试",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                onClick = {
                                    applyBatch(
                                        listOf(voice.systemName),
                                        !voice.userEnabled,
                                        if (voice.userEnabled) "已隐藏" else "已恢复显示",
                                    )
                                },
                                enabled = state.voiceOverridesError == null && !batchBusy,
                            ) {
                                Text(if (voice.userEnabled) "隐藏" else "恢复显示")
                            }
                            TextButton(
                                onClick = { editingId = voice.systemName },
                                enabled = state.voiceOverridesError == null,
                            ) {
                                Text((if (voice.favorite) "已收藏 · " else "") + "发音人设置")
                            }
                        }
                    }
                }
            }
        }
    }
}
