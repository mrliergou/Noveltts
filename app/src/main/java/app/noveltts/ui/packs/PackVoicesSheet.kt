package app.noveltts.ui.packs

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import app.noveltts.ui.common.AppModalBottomSheet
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
import app.noveltts.data.voicepack.VoicePack
import app.noveltts.data.voicepack.VoiceConnectivity
import app.noveltts.data.voicepack.UNKNOWN_VOICE_LOCALE
import app.noveltts.data.voicepack.VoiceCostInfo
import app.noveltts.ui.PacksUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.EmptyState
import app.noveltts.ui.common.PackHeader
import app.noveltts.ui.common.SearchField
import app.noveltts.ui.common.VoiceFilterControls
import app.noveltts.ui.common.rememberVoiceFilters
import app.noveltts.ui.common.VoiceOptionCard
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.launch

/**
 * 语音包的全部音色浏览弹窗：可搜索、按在线/离线筛选、按引擎分组（吸顶组头）。
 * 只浏览与试听，不做选择；不可用音色保留在列表里并显示原因。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun PackVoicesSheet(
    pack: VoicePack,
    state: PacksUiState,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
) {
    DisposableEffect(Unit) { onDispose { viewModel.stopPreview() } }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    val filters = rememberVoiceFilters(shared = false)
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }

    val voices = remember(state.voices, pack.id) { state.voices.filter { it.packId == pack.id } }
    val visible = remember(voices, query, filters.value) { voices.filter { filters.value.matches(it, query) } }
    // 按引擎分组：组顺序取音色原始出现顺序，组内可用优先、再按名称。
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
            if (voices.any { it.isOnline }) item(key = "online-check") {
                TextButton(onClick = { checking = true }) { Text("阅读前测试音色") }
            }
            item(key = "search") {
                SearchField(value = query, onValueChange = { query = it }, placeholder = "搜索音色或引擎")
            }
            item(key = "filter") {
                VoiceFilterControls(voices, filters, allowSource = false, scopeLabel = "仅浏览：${pack.name}")
            }
            item(key = "count") {
                // 试听状态固定占一行：出现或消失时不让整个列表上下错位。
                Text(
                    text = state.previewError ?: state.statusMessage.takeIf { state.previewVoiceId != null }.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink,
                    minLines = 1,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Text(
                    text = "${visible.size} / ${voices.size} 个音色" +
                        if (unlisted > 0) "，另有 $unlisted 个声明待接入" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                )
            }
            if (unlisted > 0) {
                val registered = voices.mapTo(HashSet()) { it.systemName }
                val declared = pack.voices.filter { voice ->
                    app.noveltts.data.voicepack.VoiceRegistry.systemName(pack.id, voice.engineCode.orEmpty(), voice.code) !in registered &&
                        (voice.name.contains(query, true) || voice.code.contains(query, true)) &&
                        (filters.value.locale.isEmpty() || filters.value.locale == voice.locale || (filters.value.locale == UNKNOWN_VOICE_LOCALE && voice.locale.isBlank())) &&
                        (filters.value.gender == -2 || if (filters.value.gender == -1) voice.gender !in 1..2 else voice.gender == filters.value.gender) &&
                        !filters.value.favorites &&
                        VoiceCostInfo("费用未确认", "声明尚未接入，费用需核实").matches(filters.value.cost) &&
                        (filters.value.connectivity == VoiceConnectivity.ALL || voice.isOnline == (filters.value.connectivity == VoiceConnectivity.ONLINE))
                }
                items(declared.size) { i ->
                    val v = declared[i]
                    val reason = if (pack.connection?.auth == "baidu-token") "百度发音人映射待核对" else "后端未接入"
                    Text("${v.name} · ${v.engineCode ?: v.engine ?: "旧格式"} · $reason", color = Muted)
                }
            }
            if (visible.isEmpty() && unlisted == 0) {
                item(key = "empty") {
                    EmptyState(
                        if (voices.isEmpty()) {
                            "这个语音包里没有可列出的音色。"
                        } else {
                            "没有匹配的音色，换个关键词或筛选条件试试。"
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
                        val togglePreview: () -> Unit = {
                            if (playing) viewModel.stopPreview() else viewModel.previewVoice(voice)
                        }
                        // 仅浏览：点整行与点「试听」等效，不产生选中状态；不可用音色整行不可点。
                        VoiceOptionCard(
                            voice = voice,
                            selected = false,
                            onClick = togglePreview,
                            onPreview = togglePreview.takeIf { voice.usable },
                            playing = playing,
                        )
                        if (voice.isOnline && voice.usable) Text(
                            if (voice.onlineStatus == 200) "本次运行已成功合成" else "尚待音色测试",
                            style = MaterialTheme.typography.labelSmall, color = Muted)
                        TextButton(onClick = { editingId = voice.systemName }, enabled = state.voiceOverridesError == null) {
                            Text((if (voice.favorite) "已收藏 · " else "") + "配置别名、启停和默认倍率")
                        }
                    }
                }
            }
        }
    }
}
