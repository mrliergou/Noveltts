package app.noveltts.ui.packs

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noveltts.data.online.OnlineService
import app.noveltts.data.online.ServiceVoice
import app.noveltts.data.voicepack.VoiceCurationPatch
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoiceHidePreset
import app.noveltts.data.voicepack.VoiceLocaleBucket
import app.noveltts.data.voicepack.VoiceLocaleCuration
import app.noveltts.data.voicepack.VoicePack
import app.noveltts.data.voicepack.sourceKey
import app.noveltts.engine.PackVoiceCheck
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.EmptyState
import app.noveltts.ui.common.FluidMotion
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.SearchField
import app.noveltts.ui.common.VoiceFilterControls
import app.noveltts.ui.common.WideContentContainer
import app.noveltts.ui.common.networkLabel
import app.noveltts.ui.common.rememberVoiceFilters
import app.noveltts.ui.common.voiceGenderLabel
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.LocalVisualPreferences
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.launch

private enum class PackVoiceVisibility { VISIBLE, HIDDEN, ALL }

/** 跨来源统一音色管理推送页：语音包与独立在线服务共用筛选、收藏、分类、语种清理与批量测试。 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun SourceVoicesPage(
    source: String,
    pack: VoicePack?,
    service: OnlineService?,
    state: MainUiState,
    viewModel: MainViewModel,
    onEditVoice: (ServiceVoice) -> Unit,
    onOpenVoiceCheck: (String) -> Unit,
) {
    DisposableEffect(source) { onDispose { viewModel.stopPreview() } }
    val scope = rememberCoroutineScope()
    val prefs = LocalVisualPreferences.current
    var query by rememberSaveable(source) { mutableStateOf("") }

    val filters = rememberVoiceFilters(shared = false)
    var editingId by rememberSaveable(source) { mutableStateOf<String?>(null) }
    var multiSelect by rememberSaveable(source) { mutableStateOf(false) }
    var selectedIds by rememberSaveable(source) { mutableStateOf(emptyList<String>()) }
    var batchBusy by remember { mutableStateOf(false) }
    var batchNotice by remember { mutableStateOf<String?>(null) }

    val voices = remember(state.voices, source) { state.voices.filter { it.sourceKey == source } }
    var visibility by rememberSaveable(source) {
        mutableStateOf(when {
            pack != null && voices.isEmpty() -> PackVoiceVisibility.ALL
            voices.isNotEmpty() && voices.none { it.userEnabled } -> PackVoiceVisibility.HIDDEN
            else -> PackVoiceVisibility.VISIBLE
        })
    }
    val ready = if (service == null) state.voiceOverridesError == null else true
    val editable = ready && !batchBusy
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
                .sortedWith(compareByDescending<VoiceDescriptor> { it.favorite }.thenByDescending { it.usable }.thenBy { it.displayName })
        }
    }
    val listState = rememberLazyListState()
    val declared = remember(pack, voices, visibility, filters.value, query) {
        if (pack == null || pack.voices.size == voices.size || visibility != PackVoiceVisibility.ALL) {
            emptyList()
        } else {
            val registered = voices.mapTo(HashSet()) { it.systemName }
            pack.voices.filter { voice ->
                app.noveltts.data.voicepack.VoiceRegistry.systemName(pack.id, voice.engineCode.orEmpty(), voice.code) !in registered &&
                    filters.value.matchesDeclared(voice, query)
            }
        }
    }

    fun applyBatch(ids: Collection<String>, patch: VoiceCurationPatch, action: String) {
        if (!editable || ids.isEmpty()) return
        val selected = ids.toSet()
        val targets = voices.filter { it.systemName in selected }
        batchBusy = true
        scope.launch {
            batchNotice = viewModel.curateVoices(targets, patch).fold(
                onSuccess = { count ->
                    if (multiSelect) selectedIds = emptyList()
                    "$action $count 个音色"
                },
                onFailure = { err -> "操作失败：${err.message ?: err.javaClass.simpleName}" },
            )
            batchBusy = false
        }
    }

    voices.firstOrNull { it.systemName == editingId }?.let { voice ->
        VoiceOverrideEditor(voice, state.voiceOverrides[voice.systemName], viewModel) { editingId = null }
    }

    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (service?.enabled == false) {
                item(key = "service-disabled") {
                    InsetGroupedSection(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
                        Text(
                            text = "当前服务已停用，音色暂不可用于朗读；隐藏、收藏与分类整理仍可正常保存。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
            }
            if (voices.any { it.isOnline }) {
                item(key = "online-note") {
                    Text(
                        text = "在线试听与音色测试会发起语音合成请求，可能消耗额度。",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                }
            }

            if (pack != null) {
                item(key = "pack-info") {
                    Text("可用 ${voices.count { it.usable }} / 共 ${pack.voices.size} 个音色",
                        style = MaterialTheme.typography.titleMedium, color = Ink)
                    PackTechnicalDetails(pack)
                }
            }
            item(key = "actions-top") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = { multiSelect = !multiSelect; selectedIds = emptyList() },
                        enabled = editable,
                    ) {
                        Text(if (multiSelect) "完成多选（${selectedIds.size}）" else "批量整理")
                    }
                    if (voices.any { it.isOnline }) {
                        TextButton(
                            enabled = editable && service?.enabled != false && visible.any(PackVoiceCheck::eligible),
                            onClick = {
                                val scopeKey = if (visibility == PackVoiceVisibility.ALL) "all" else ""
                                onOpenVoiceCheck(scopeKey)
                            },
                        ) {
                            Text("阅读前测试")
                        }
                    }
                    if (service != null && !multiSelect) {
                        TextButton(
                            enabled = editable && service.voices.size < 128,
                            onClick = {
                                onEditVoice(ServiceVoice(java.util.UUID.randomUUID().toString(), "", ""))
                            },
                        ) {
                            Text("＋ 添加音色")
                        }
                    }
                }
            }

            item(key = "search-and-vis") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SearchField(value = query, onValueChange = { query = it }, placeholder = "搜索音色或引擎")
                    val visOptions = listOf(
                        PackVoiceVisibility.VISIBLE to "显示中",
                        PackVoiceVisibility.HIDDEN to "已隐藏 (${hiddenVoices.size})",
                        PackVoiceVisibility.ALL to "全部",
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        visOptions.forEachIndexed { index, (target, label) ->
                            val selected = visibility == target
                            SegmentedButton(
                                selected = selected,
                                onClick = { visibility = target; selectedIds = emptyList() },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = visOptions.size),
                                colors = SegmentedButtonDefaults.colors(
                                    activeContainerColor = MaterialTheme.colorScheme.primary,
                                    activeContentColor = MaterialTheme.colorScheme.onPrimary,
                                    inactiveContainerColor = MaterialTheme.colorScheme.surface,
                                    inactiveContentColor = MaterialTheme.colorScheme.onSurface,
                                ),
                                label = {
                                    Text(
                                        text = label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    )
                                },
                            )
                        }
                    }
                    VoiceFilterControls(voices, filters, allowSource = false, scopeLabel = pack?.name ?: service?.name)
                }
            }

            if (visibility != PackVoiceVisibility.HIDDEN && presetTargets.isNotEmpty() && ready) {
                item(key = "locale-presets") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            presetTargets.forEach { (preset, targets) ->
                                FilterChip(
                                    selected = false,
                                    enabled = !batchBusy,
                                    onClick = { applyBatch(targets, VoiceCurationPatch(enabled = false), "已隐藏") },
                                    label = { Text("${preset.label} (${targets.size})") },
                                )
                            }
                        }
                        if (unknownLocaleCount > 0) {
                            Text(
                                text = "当前来源中 $unknownLocaleCount 个未标注语种的音色将安全保留，不会被快捷语种预设误隐藏。",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                    }
                }
            }

            if (visibility == PackVoiceVisibility.HIDDEN && hiddenVoices.isNotEmpty() && ready) {
                item(key = "restore-all") {
                    OutlinedButton(
                        onClick = { applyBatch(hiddenVoices.map { it.systemName }, VoiceCurationPatch(enabled = true), "已恢复显示") },
                        enabled = !batchBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("恢复全部已隐藏音色（${hiddenVoices.size}）")
                    }
                }
            }

            item(key = "batch-bar") {
                AnimatedVisibility(
                    visible = multiSelect && selectedIds.isNotEmpty() && ready,
                    enter = fadeIn(FluidMotion.standardSpring(prefs.reducedMotion)) +
                        expandVertically(FluidMotion.standardSpring(prefs.reducedMotion)),
                    exit = fadeOut(FluidMotion.standardSpring(prefs.reducedMotion)) +
                        shrinkVertically(FluidMotion.standardSpring(prefs.reducedMotion)),
                ) {
                    InsetGroupedSection(
                        title = "已选 ${selectedIds.size} 个音色",
                        contentPadding = PaddingValues(12.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(1 to "男声", 2 to "女声", -1 to "未标注").forEach { (gender, label) ->
                                    FilterChip(
                                        selected = false,
                                        enabled = editable,
                                        onClick = { applyBatch(selectedIds, VoiceCurationPatch(gender = gender), "已设为$label") },
                                        label = { Text("设为$label") },
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { applyBatch(selectedIds, VoiceCurationPatch(enabled = false), "已隐藏") },
                                    enabled = !batchBusy,
                                    modifier = Modifier.weight(1f),
                                ) { Text("隐藏已选") }
                                OutlinedButton(
                                    onClick = { applyBatch(selectedIds, VoiceCurationPatch(enabled = true), "已恢复显示") },
                                    enabled = !batchBusy,
                                    modifier = Modifier.weight(1f),
                                ) { Text("恢复已选") }
                            }
                        }
                    }
                }
            }

            batchNotice?.let { notice ->
                item(key = "batch-notice") {
                    Text(text = notice, style = MaterialTheme.typography.labelMedium, color = Accent)
                }
            }

            item(key = "summary") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val previewNotice = state.previewError ?: state.statusMessage.takeIf { state.previewVoiceId != null }
                    if (!previewNotice.isNullOrBlank()) {
                        Text(
                            text = previewNotice,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.previewError != null) MaterialTheme.colorScheme.error else Ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = "男声 ${voices.count { it.gender == 1 }} · 女声 ${voices.count { it.gender == 2 }} · 未标注 ${voices.count { it.gender !in 1..2 }}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Muted,
                    )
                    Text(
                        text = "可用 ${voices.count { it.usable }} / 已隐藏 ${hiddenVoices.size} / 共 ${pack?.voices?.size ?: voices.size} 个（当前显示 ${visible.size + declared.size} 个）",
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted,
                    )
                }
            }

            if (visible.isEmpty() && declared.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        when {
                            voices.isEmpty() && !pack?.voices.isNullOrEmpty() && visibility == PackVoiceVisibility.VISIBLE ->
                                "暂无已接入的音色，选择「全部」可查看包内声明。"
                            voices.isEmpty() && pack?.voices.isNullOrEmpty() -> "当前来源没有可列出的音色。"
                            visibility == PackVoiceVisibility.HIDDEN && hiddenVoices.isEmpty() -> "当前没有已隐藏的音色。"
                            else -> "没有匹配的音色，换个关键词或筛选条件试试。"
                        },
                    )
                }
            } else {
                groups.forEach { (engine, engineVoices) ->
                    item(key = "group:$engine") {
                        InsetGroupedSection(title = "$engine（${engineVoices.size}）") {
                            engineVoices.forEachIndexed { index, voice ->
                                if (index > 0) InsetDivider(startIndent = 16.dp)
                                val playing = state.previewVoiceId == voice.systemName
                                val isSelected = voice.systemName in selectedIds
                                SourceVoiceRow(
                                    voice = voice,
                                    multiSelect = multiSelect,
                                    selected = isSelected,
                                    playing = playing,
                                    editable = editable,
                                    canCheckOnline = voice.isOnline && service?.enabled != false && PackVoiceCheck.eligible(voice),
                                    onRowClick = {
                                        if (multiSelect) {
                                            selectedIds = if (isSelected) selectedIds - voice.systemName else selectedIds + voice.systemName
                                        } else if (service == null) {
                                            editingId = voice.systemName
                                        } else {
                                            service.voices.firstOrNull { it.id == voice.voiceCode }?.let(onEditVoice)
                                        }
                                    },
                                    onToggleFavorite = {
                                        applyBatch(
                                            listOf(voice.systemName),
                                            VoiceCurationPatch(favorite = !voice.favorite),
                                            if (voice.favorite) "已取消收藏" else "已收藏",
                                        )
                                    },
                                    onTogglePreview = {
                                        if (playing) viewModel.stopPreview() else viewModel.previewVoice(voice)
                                    },
                                    onToggleHidden = {
                                        applyBatch(
                                            listOf(voice.systemName),
                                            VoiceCurationPatch(enabled = !voice.userEnabled),
                                            if (voice.userEnabled) "已隐藏" else "已恢复显示",
                                        )
                                    },
                                    onCheckSingle = { onOpenVoiceCheck(voice.systemName) },
                                )
                            }
                        }
                    }
                }
            }

            if (declared.isNotEmpty()) {
                item(key = "unlisted") {
                    val reason = if (pack?.connection?.auth == "baidu-token") "百度音色映射待核对" else "暂未支持的音色"
                    InsetGroupedSection(title = "$reason（${declared.size}）") {
                        declared.forEachIndexed { index, v ->
                            if (index > 0) InsetDivider(startIndent = 16.dp)
                            Text(
                                text = "${v.name} · ${v.engineCode ?: "未知引擎"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceVoiceRow(
    voice: VoiceDescriptor,
    multiSelect: Boolean,
    selected: Boolean,
    playing: Boolean,
    editable: Boolean,
    canCheckOnline: Boolean,
    onRowClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onTogglePreview: () -> Unit,
    onToggleHidden: () -> Unit,
    onCheckSingle: () -> Unit,
) {
    var menu by remember(voice.systemName) { mutableStateOf(false) }
    val rowBg = if (multiSelect && selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
    } else {
        Color.Transparent
    }
    val meta = buildList {
        add(voice.networkLabel)
        add(voiceGenderLabel(voice.gender))
        voice.localeTag.takeIf { it.isNotBlank() && it != "und" }?.let { add(it) }
        if (!voice.userEnabled) add("已隐藏")
        else if (voice.isOnline && voice.usable) add(if (voice.onlineStatus == 200) "已通过测试" else "待测")
    }.joinToString(" · ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .clickable(enabled = editable, onClick = onRowClick)
            .heightIn(min = 60.dp)
            .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .alpha(if (voice.usable || multiSelect) 1f else 0.65f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = voice.displayName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (voice.usable) Ink else Muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            voice.unusableReason?.takeIf { it.isNotBlank() && voice.userEnabled }?.let { reason ->
                Text(
                    text = reason,
                    style = MaterialTheme.typography.labelSmall,
                    color = Accent,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (multiSelect) {
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier.padding(end = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                AppIconGlyph(
                    icon = if (selected) AppIcon.CHECK else AppIcon.ADD,
                    size = 18.dp,
                    tint = if (selected) MaterialTheme.colorScheme.primary else Muted.copy(alpha = 0.45f),
                    contentDescription = if (selected) "已选中 ${voice.displayName}" else "未选中 ${voice.displayName}",
                )
            }
        } else {
            IconButton(
                onClick = onToggleFavorite,
                enabled = editable,
                modifier = Modifier.semantics {
                    contentDescription = if (voice.favorite) "取消收藏 ${voice.displayName}" else "收藏 ${voice.displayName}"
                },
            ) {
                AppIconGlyph(
                    icon = if (voice.favorite) AppIcon.STAR_FILLED else AppIcon.STAR,
                    size = 19.dp,
                    tint = if (voice.favorite) MaterialTheme.colorScheme.primary else Muted,
                )
            }
            if (voice.usable) {
                IconButton(
                    onClick = onTogglePreview,
                    modifier = Modifier.semantics {
                        contentDescription = if (playing) "停止试听 ${voice.displayName}" else "试听 ${voice.displayName}"
                    },
                ) {
                    AppIconGlyph(
                        icon = if (playing) AppIcon.STOP else AppIcon.PLAY,
                        size = 18.dp,
                        tint = if (playing) MaterialTheme.colorScheme.primary else Ink,
                    )
                }
            }
            Box {
                IconButton(
                    onClick = { menu = true },
                    enabled = editable,
                    modifier = Modifier.semantics { contentDescription = "${voice.displayName}更多操作" },
                ) {
                    AppIconGlyph(AppIcon.MORE, size = 19.dp, tint = Muted)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (voice.userEnabled) "隐藏音色" else "恢复显示") },
                        onClick = { menu = false; onToggleHidden() },
                    )
                    if (voice.isOnline) {
                        DropdownMenuItem(
                            text = { Text("测试此音色") },
                            enabled = canCheckOnline,
                            onClick = { menu = false; onCheckSingle() },
                        )
                    }
                }
            }
        }
    }
}
