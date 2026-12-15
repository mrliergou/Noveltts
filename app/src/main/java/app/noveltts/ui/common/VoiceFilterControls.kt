package app.noveltts.ui.common

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noveltts.data.voicepack.UNKNOWN_VOICE_LOCALE
import app.noveltts.data.voicepack.VoiceConnectivity
import app.noveltts.data.voicepack.VoiceCostFilter
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoiceFilters
import app.noveltts.data.voicepack.VoiceSourceKind
import app.noveltts.data.voicepack.voiceSources
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class VoiceFilterState(initial: VoiceFilters = VoiceFilters(), val save: ((VoiceFilters) -> Unit)? = null) {
    var value by mutableStateOf(initial)
        private set
    var ready by mutableStateOf(save == null)
    fun update(next: VoiceFilters) { value = next; save?.invoke(next) }
}

private val LocalSharedVoiceFilters = staticCompositionLocalOf<VoiceFilterState?> { null }

@Composable
internal fun ProvideVoiceFilters(sourceKeys: Set<String>, catalogComplete: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val preferences = remember(context) { context.getSharedPreferences("noveltts.voice.filters", Context.MODE_PRIVATE) }
    val filters = remember(preferences) {
        VoiceFilterState(save = { value ->
            preferences.edit().putString("selection", value.encode().joinToString("\n")).apply()
        })
    }
    LaunchedEffect(filters) {
        val saved = withContext(Dispatchers.IO) {
            runCatching { preferences.getString("selection", "").orEmpty().split('\n') }.getOrDefault(emptyList())
        }
        filters.update(VoiceFilters.decode(saved))
        filters.ready = true
    }
    LaunchedEffect(filters.ready, sourceKeys, catalogComplete) {
        if (filters.ready) {
            val next = filters.value.reconcile(sourceKeys, catalogComplete)
            if (next != filters.value) filters.update(next)
        }
    }
    CompositionLocalProvider(LocalSharedVoiceFilters provides filters, content = content)
}

@Composable
internal fun rememberVoiceFilters(shared: Boolean = true): VoiceFilterState {
    val common = LocalSharedVoiceFilters.current
    val local = rememberSaveable(saver = listSaver(
        save = { it.value.encode() }, restore = { VoiceFilterState(VoiceFilters.decode(it)) },
    )) { VoiceFilterState() }
    return if (shared) common ?: local else local
}

@Composable
internal fun VoiceConnectivityFilter(
    selected: VoiceConnectivity,
    enabled: Boolean = true,
    onSelect: (VoiceConnectivity) -> Unit,
) {
    FilterChipRow(VoiceConnectivity.entries.map { it to it.label }, selected, onSelect, enabled = enabled)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceFilterControls(
    voices: List<VoiceDescriptor>,
    filters: VoiceFilterState,
    allowSource: Boolean = true,
    enabled: Boolean = true,
    scopeLabel: String? = null,
) {
    var showSources by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val sources = remember(voices) { voiceSources(voices) }
    val value = filters.value
    val active = enabled && filters.ready
    val packVoiceCount = remember(voices) { voices.count { it.serviceId == null } }
    val serviceVoiceCount = remember(voices) { voices.count { it.serviceId != null } }
    val scopedSources = remember(sources, value.sourceKind) {
        when (value.sourceKind) {
            VoiceSourceKind.ALL -> sources
            VoiceSourceKind.PACK -> sources.filter { it.key.startsWith("pack:") }
            VoiceSourceKind.SERVICE -> sources.filter { it.key.startsWith("service:") }
        }
    }
    val selectedSource = sources.firstOrNull { it.key == value.source }
    val hasMixedConnectivity = selectedSource?.network?.mixed ?: (
        scopedSources.any { it.network.offline > 0 } && scopedSources.any { it.network.online > 0 }
    )
    val detailCount = value.activeDetailCount()
    val hasAnyFilter = value != VoiceFilters()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        scopeLabel?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Muted) }
        if (allowSource) {
            val kindOptions = listOf(
                Triple(VoiceSourceKind.ALL, "全部", voices.size),
                Triple(VoiceSourceKind.PACK, "语音包", packVoiceCount),
                Triple(VoiceSourceKind.SERVICE, "在线服务", serviceVoiceCount),
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                kindOptions.forEachIndexed { index, (kind, label, count) ->
                    val selected = value.sourceKind == kind
                    SegmentedButton(
                        selected = selected,
                        enabled = active,
                        onClick = { filters.update(value.withSourceKind(kind)) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = kindOptions.size),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = MaterialTheme.colorScheme.primary,
                            activeContentColor = MaterialTheme.colorScheme.onPrimary,
                            inactiveContainerColor = MaterialTheme.colorScheme.surface,
                            inactiveContentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        label = { Text("$label($count)", maxLines = 1, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) },
                    )
                }
            }
            val trailingSummary = when {
                selectedSource != null -> "${selectedSource.name}（${selectedSource.count}）"
                value.source.isNotEmpty() -> "暂不可用"
                value.sourceKind == VoiceSourceKind.PACK -> "全部 ${scopedSources.size} 个包"
                value.sourceKind == VoiceSourceKind.SERVICE -> "全部 ${scopedSources.size} 个服务"
                else -> "全部 ${sources.size} 项"
            }
            InsetGroupedSection {
                InsetListRow(
                    title = "指定来源",
                    trailingText = trailingSummary,
                    enabled = active,
                    onClick = { showSources = true },
                )
            }
        }
        // 切换来源后即使只剩一种合成方式，也要能直接取消之前的联网限制。
        if (hasMixedConnectivity || value.connectivity != VoiceConnectivity.ALL) {
            VoiceConnectivityFilter(value.connectivity, enabled = active) {
                filters.update(value.copy(connectivity = it))
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = value.favorites,
                onClick = { filters.update(value.copy(favorites = !value.favorites)) },
                enabled = active,
                label = { Text("仅收藏") },
            )
            FilterChip(
                selected = expanded || detailCount > 0,
                onClick = { expanded = !expanded },
                enabled = active,
                label = {
                    Text(
                        when {
                            expanded -> "收起细节"
                            detailCount > 0 -> "细节筛选 ($detailCount)"
                            else -> "细节筛选"
                        },
                    )
                },
            )
            if (hasAnyFilter) {
                TextButton({ filters.update(VoiceFilters()) }, enabled = active) { Text("清空筛选") }
            }
        }
        if (!expanded && detailCount > 0) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (value.cost != VoiceCostFilter.ALL) {
                    InputChip(selected = true, onClick = { filters.update(value.copy(cost = VoiceCostFilter.ALL)) },
                        enabled = active, label = { Text("${value.cost.label} ×") })
                }
                if (value.locale.isNotEmpty()) {
                    val label = if (value.locale == UNKNOWN_VOICE_LOCALE) "未知语言" else value.locale
                    InputChip(selected = true, onClick = { filters.update(value.copy(locale = "")) },
                        enabled = active, label = { Text("$label ×") })
                }
                if (value.gender != -2) {
                    val label = when (value.gender) { 1 -> "男声"; 2 -> "女声"; else -> "未标注" }
                    InputChip(selected = true, onClick = { filters.update(value.copy(gender = -2)) },
                        enabled = active, label = { Text("$label ×") })
                }
            }
        }
        if (expanded) {
            FilterChipRow(VoiceCostFilter.entries.map { it to it.label }, value.cost,
                { filters.update(value.copy(cost = it)) }, enabled = active)
            FilterChipRow(listOf("" to "全部语言") + voices.map { it.localeTag }.distinct().sorted().map { it.ifBlank { UNKNOWN_VOICE_LOCALE } to it.ifBlank { "未知" } },
                value.locale, { filters.update(value.copy(locale = it)) }, enabled = active)
            FilterChipRow(listOf(-2 to "全部分类", 1 to "男声", 2 to "女声", -1 to "未标注"), value.gender,
                { filters.update(value.copy(gender = it)) }, enabled = active)
        }
        if (value.cost != VoiceCostFilter.ALL) Text("${value.cost.label} · 以提供方公布的价格与授权说明为准", style = MaterialTheme.typography.labelSmall, color = Muted)
    }

    if (showSources) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var query by rememberSaveable { mutableStateOf("") }
        val matching = scopedSources.filter { it.name.contains(query.trim(), true) || it.key.contains(query.trim(), true) || it.kind.contains(query.trim()) }
        val serviceItems = matching.filter { it.key.startsWith("service:") }
        val packItems = matching.filter { it.key.startsWith("pack:") }
        val sheetTitle = when (value.sourceKind) {
            VoiceSourceKind.PACK -> "选择语音包"
            VoiceSourceKind.SERVICE -> "选择在线服务"
            VoiceSourceKind.ALL -> "选择来源"
        }
        AppModalBottomSheet(onDismissRequest = { showSources = false }, sheetState = sheetState) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(sheetTitle, style = MaterialTheme.typography.titleLarge, color = Ink, modifier = Modifier.weight(1f))
                    IconButton(onClick = { showSources = false }) {
                        AppIconGlyph(AppIcon.CLOSE, size = 20.dp, tint = Muted, contentDescription = "关闭来源选择")
                    }
                }
                SearchField(query, { query = it }, "搜索来源名称")
                InsetGroupedSection {
                    SourceOptionRow(
                        title = when (value.sourceKind) {
                            VoiceSourceKind.PACK -> "全部语音包"
                            VoiceSourceKind.SERVICE -> "全部在线服务"
                            VoiceSourceKind.ALL -> "全部来源"
                        },
                        subtitle = "${when (value.sourceKind) { VoiceSourceKind.PACK -> packVoiceCount; VoiceSourceKind.SERVICE -> serviceVoiceCount; VoiceSourceKind.ALL -> voices.size }} 个音色",
                        selected = value.source.isEmpty(),
                        onClick = { filters.update(value.withSource(null)); showSources = false },
                    )
                }
                if (serviceItems.isNotEmpty()) {
                    InsetGroupedSection(title = "在线服务（${serviceItems.size}）") {
                        serviceItems.forEachIndexed { idx, source ->
                            if (idx > 0) InsetDivider(startIndent = 16.dp)
                            SourceOptionRow(
                                title = source.label(sources.count { it.name == source.name } > 1),
                                subtitle = source.network.summary,
                                selected = source.key == value.source,
                                onClick = { filters.update(value.withSource(source)); showSources = false },
                            )
                        }
                    }
                }
                if (packItems.isNotEmpty()) {
                    InsetGroupedSection(title = "语音包（${packItems.size}）") {
                        packItems.forEachIndexed { idx, source ->
                            if (idx > 0) InsetDivider(startIndent = 16.dp)
                            SourceOptionRow(
                                title = source.label(sources.count { it.name == source.name } > 1),
                                subtitle = source.network.summary,
                                selected = source.key == value.source,
                                onClick = { filters.update(value.withSource(source)); showSources = false },
                            )
                        }
                    }
                }
                if (matching.isEmpty()) {
                    EmptyState("没有匹配的语音包或在线服务。")
                }
            }
        }
    }
}

@Composable
private fun SourceOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = Muted)
        }
        if (selected) {
            AppIconGlyph(AppIcon.CHECK, size = 18.dp, tint = MaterialTheme.colorScheme.primary)
        }
    }
}
