package app.noveltts.ui.common

import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.noveltts.data.voicepack.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class VoiceFilterState(initial: VoiceFilters = VoiceFilters(), val save: ((VoiceFilters) -> Unit)? = null) {
    var value by mutableStateOf(initial)
        private set
    var ready by mutableStateOf(save == null)
    var notice by mutableStateOf("")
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
            if (next != filters.value) { filters.update(next); filters.notice = "上次筛选的来源已移除，已恢复全部来源" }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceFilterControls(voices: List<VoiceDescriptor>, filters: VoiceFilterState, allowSource: Boolean = true,
    enabled: Boolean = true, scopeLabel: String? = null) {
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
    val hasMixedConnectivity = remember(voices, value.sourceKind) {
        val subset = when (value.sourceKind) {
            VoiceSourceKind.ALL -> voices
            VoiceSourceKind.PACK -> voices.filter { it.serviceId == null }
            VoiceSourceKind.SERVICE -> voices.filter { it.serviceId != null }
        }
        subset.any { it.isOnline } && subset.any { !it.isOnline }
    }
    val detailCount = value.activeDetailCount()
    val hasAnyFilter = value != VoiceFilters()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        scopeLabel?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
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
            val selectedSource = sources.firstOrNull { it.key == value.source }
            val sourceButtonLabel = when {
                selectedSource != null -> "${selectedSource.kind}：${selectedSource.name}（${selectedSource.count}）"
                value.source.isNotEmpty() -> "来源：暂不可用"
                value.sourceKind == VoiceSourceKind.PACK -> "指定语音包：全部（${scopedSources.size} 个包）"
                value.sourceKind == VoiceSourceKind.SERVICE -> "指定在线服务：全部（${scopedSources.size} 个服务）"
                else -> "指定来源：全部语音包与服务（${sources.size} 项）"
            }
            FilledTonalButton(
                onClick = { showSources = true },
                enabled = active,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(sourceButtonLabel, maxLines = 1, modifier = Modifier.weight(1f))
                Text(if (selectedSource != null) "更换" else "选择", fontWeight = FontWeight.SemiBold)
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
                TextButton({ filters.update(VoiceFilters()); filters.notice = "" }, enabled = active) { Text("清空筛选") }
            }
        }
        if (!expanded && detailCount > 0) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (value.connectivity != VoiceConnectivity.ALL) {
                    InputChip(selected = true, onClick = { filters.update(value.copy(connectivity = VoiceConnectivity.ALL)) },
                        enabled = active, label = { Text("${value.connectivity.label} ×") })
                }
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
                    val label = when (value.gender) { 1 -> "男声"; 2 -> "女声"; else -> "未知性别" }
                    InputChip(selected = true, onClick = { filters.update(value.copy(gender = -2)) },
                        enabled = active, label = { Text("$label ×") })
                }
            }
        }
        if (expanded) {
            if (hasMixedConnectivity) {
                FilterChipRow(VoiceConnectivity.entries.map { it to it.label }, value.connectivity,
                    { filters.update(value.copy(connectivity = it)) }, enabled = active)
            }
            FilterChipRow(VoiceCostFilter.entries.map { it to it.label }, value.cost,
                { filters.update(value.copy(cost = it)) }, enabled = active)
            FilterChipRow(listOf("" to "全部语言") + voices.map { it.localeTag }.distinct().sorted().map { it.ifBlank { UNKNOWN_VOICE_LOCALE } to it.ifBlank { "未知" } },
                value.locale, { filters.update(value.copy(locale = it)) }, enabled = active)
            FilterChipRow(listOf(-2 to "全部性别", 1 to "男声", 2 to "女声", -1 to "未知"), value.gender,
                { filters.update(value.copy(gender = it)) }, enabled = active)
        }
        if (value.cost != VoiceCostFilter.ALL) Text("${value.cost.label} · 以音源说明中的日期、额度与许可条件为准", style = MaterialTheme.typography.labelSmall)
        if (filters.notice.isNotEmpty()) Text(filters.notice, style = MaterialTheme.typography.bodySmall)
    }
    if (showSources) {
        var query by rememberSaveable { mutableStateOf("") }
        val matching = scopedSources.filter { it.name.contains(query.trim(), true) || it.key.contains(query.trim(), true) || it.kind.contains(query.trim()) }
        val serviceItems = matching.filter { it.key.startsWith("service:") }
        val packItems = matching.filter { it.key.startsWith("pack:") }
        val dialogTitle = when (value.sourceKind) {
            VoiceSourceKind.PACK -> "选择语音包"
            VoiceSourceKind.SERVICE -> "选择在线服务"
            VoiceSourceKind.ALL -> "选择语音包或在线服务"
        }
        AlertDialog(onDismissRequest = { showSources = false }, title = { Text(dialogTitle) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SearchField(query, { query = it }, "搜索来源名称或 ID")
                LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (value.source.isEmpty()) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth().selectable(
                                selected = value.source.isEmpty(), role = Role.RadioButton,
                                onClick = { filters.update(value.withSource("")); showSources = false },
                            ),
                        ) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    when (value.sourceKind) {
                                        VoiceSourceKind.PACK -> "全部语音包 · $packVoiceCount 个音色"
                                        VoiceSourceKind.SERVICE -> "全部在线服务 · $serviceVoiceCount 个音色"
                                        VoiceSourceKind.ALL -> "全部来源 · ${voices.size} 个音色"
                                    },
                                    fontWeight = if (value.source.isEmpty()) FontWeight.SemiBold else FontWeight.Normal,
                                    modifier = Modifier.weight(1f),
                                )
                                if (value.source.isEmpty()) Badge(text = "已选", highlight = true)
                            }
                        }
                    }
                    if (serviceItems.isNotEmpty()) {
                        item {
                            Text("在线服务（${serviceItems.size}）", style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
                        }
                        items(serviceItems, key = { it.key }) { source ->
                            SourceOptionRow(source, sources, source.key == value.source) {
                                filters.update(value.withSource(source.key)); showSources = false
                            }
                        }
                    }
                    if (packItems.isNotEmpty()) {
                        item {
                            Text("语音包（${packItems.size}）", style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
                        }
                        items(packItems, key = { it.key }) { source ->
                            SourceOptionRow(source, sources, source.key == value.source) {
                                filters.update(value.withSource(source.key)); showSources = false
                            }
                        }
                    }
                    if (matching.isEmpty()) item { Text("没有匹配的来源") }
                }
            }
        }, confirmButton = { TextButton({ showSources = false }) { Text("关闭") } })
    }
}

@Composable
private fun SourceOptionRow(source: VoiceSource, allSources: List<VoiceSource>, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(source.label(allSources.count { it.name == source.name } > 1), style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                Text("${source.count} 个音色", style = MaterialTheme.typography.labelSmall)
            }
            if (selected) Badge(text = "已选", highlight = true)
        }
    }
}
