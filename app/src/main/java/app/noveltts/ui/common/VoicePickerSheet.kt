package app.noveltts.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noveltts.data.voicepack.VoiceCosts
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.networkCounts
import app.noveltts.data.voicepack.sourceKey
import app.noveltts.data.voicepack.voiceSources
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.launch

/**
 * 音色选择底部轻弹层：去卡片胶囊，按来源（语音包 / 在线服务）以紧凑 InsetGroupedSection 分组呈现；
 * 每组仅在组尾展示一次费用提示，单行直接点选、行尾紧凑试听。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoicePickerSheet(
    title: String,
    voices: List<VoiceDescriptor>,
    selectedId: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    onPreview: ((VoiceDescriptor) -> Unit)? = null,
    onStopPreview: (() -> Unit)? = null,
    previewVoiceId: String? = null,
    previewStatus: String = "",
    previewError: String? = null,
    sharedFilters: Boolean = true,
    preferredGender: Int? = null,
) {
    DisposableEffect(Unit) { onDispose { onStopPreview?.invoke() } }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    val filters = rememberVoiceFilters(sharedFilters)
    val visible = remember(voices, query, filters.value) { voices.filter { filters.value.matches(it, query) } }
    val groups: List<Pair<String, List<VoiceDescriptor>>> = remember(visible, selectedId, preferredGender) {
        visible.map { it.sourceKey }.distinct().map { pack ->
            pack to visible
                .filter { it.sourceKey == pack }
                .sortedWith(
                    compareByDescending<VoiceDescriptor> { it.systemName == selectedId }
                        .thenByDescending { it.usable }
                        .thenByDescending { preferredGender != null && it.gender == preferredGender }
                        .thenByDescending { it.favorite }
                        .thenBy { it.displayName },
                )
        }
    }
    val sources = remember(voices) { voiceSources(voices) }
    val hideThenDismiss: () -> Unit = {
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }

    AppModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "header") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        color = Ink,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = hideThenDismiss) {
                        AppIconGlyph(icon = AppIcon.CLOSE, size = 20.dp, tint = Muted, contentDescription = "关闭音色选择")
                    }
                }
            }
            item(key = "search-and-filters") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SearchField(value = query, onValueChange = { query = it }, placeholder = "搜索音色、语音包或引擎")
                    VoiceFilterControls(voices, filters, scopeLabel = if (sharedFilters) null else "当前限定范围")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${visible.size} / ${voices.size} 个音色" +
                                if (previewVoiceId != null || previewError != null) " · ${previewError ?: previewStatus}" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (previewError != null) MaterialTheme.colorScheme.error else Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ManageSoundsButton(filters.value.source) { onStopPreview?.invoke() }
                    }
                }
            }

            if (visible.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        if (voices.isEmpty()) {
                            "还没有可用音色，点击「管理声音」导入语音包或添加在线服务。"
                        } else {
                            "没有匹配的音色，换个关键词或筛选条件试试。"
                        },
                    )
                }
            } else {
                groups.forEach { (packKey, packVoices) ->
                    val source = sources.firstOrNull { it.key == packKey }
                    val sourceTitle = source?.label(sources.count { it.name == source.name } > 1) ?: packVoices.first().packName
                    voiceSourceHeader(packKey, sourceTitle, packVoices)
                    item(key = "group:$packKey") {
                        VoiceSourceSection(packVoices) {
                            packVoices.forEachIndexed { index, voice ->
                                if (index > 0) InsetDivider(startIndent = 16.dp)
                                VoiceSelectRow(
                                    voice = voice,
                                    selected = voice.systemName == selectedId,
                                    onClick = {
                                        onSelect(voice.systemName)
                                        hideThenDismiss()
                                    },
                                    onPreview = onPreview?.takeIf { voice.usable }?.let { preview ->
                                        { if (previewVoiceId == voice.systemName) onStopPreview?.invoke() else preview(voice) }
                                    },
                                    playing = previewVoiceId == voice.systemName,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 标题与费用只统计本组筛选命中的音色。混合包不能用第一个音色代表整组。 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun LazyListScope.voiceSourceHeader(key: String, title: String, voices: List<VoiceDescriptor>) {
    stickyHeader(key = "heading:$key") {
        val network = remember(voices) { voices.networkCounts() }
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
                .semantics(mergeDescendants = true) { heading() }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val icon = when {
                network.mixed -> AppIcon.SWAP
                network.online > 0 -> AppIcon.GLOBE
                else -> AppIcon.FOLDER
            }
            AppIconGlyph(icon, size = 20.dp, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(network.summary, style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }
}

@Composable
internal fun VoiceSourceSection(voices: List<VoiceDescriptor>, content: @Composable () -> Unit) {
    val costs = remember(voices) {
        voices.map { VoiceCosts.describe(it) }.distinct().joinToString("\n") { "${it.label} · ${it.conditions}" }
    }
    InsetGroupedSection(footnote = costs) { content() }
}

/** 紧凑无胶囊音色选择行，供音色选择器与声音池共用。 */
@Composable
internal fun VoiceSelectRow(
    voice: VoiceDescriptor,
    selected: Boolean,
    onClick: () -> Unit,
    onPreview: (() -> Unit)? = null,
    playing: Boolean = false,
    clickable: Boolean = voice.usable,
    multiSelect: Boolean = false,
) {
    val rowBg = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.09f)
    } else {
        Color.Transparent
    }
    val meta = buildList {
        add(voiceStatusLabel(voice))
        add(voiceGenderLabel(voice.gender))
        voice.localeTag.takeIf { it.isNotBlank() && it != "und" }?.let { add(it) }
    }.joinToString(" · ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .clickable(enabled = clickable, onClick = onClick)
            .heightIn(min = 54.dp)
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .alpha(if (voice.usable) 1f else 0.58f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = voice.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (voice.usable) Ink else Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (voice.favorite) {
                    AppIconGlyph(AppIcon.STAR_FILLED, size = 13.dp, tint = MaterialTheme.colorScheme.primary)
                }
            }
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            voice.unusableReason?.takeIf { it.isNotBlank() }?.let { reason ->
                Text(
                    text = reason,
                    style = MaterialTheme.typography.labelSmall,
                    color = Accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onPreview != null) {
            IconButton(
                onClick = onPreview,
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
        if (selected || multiSelect) {
            Spacer(Modifier.width(2.dp))
            Box(
                modifier = Modifier.padding(end = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                AppIconGlyph(
                    icon = if (selected) AppIcon.CHECK else AppIcon.ADD,
                    size = 18.dp,
                    tint = if (selected) MaterialTheme.colorScheme.primary else Muted.copy(alpha = 0.45f),
                    contentDescription = if (selected) "已选 ${voice.displayName}" else "加入 ${voice.displayName}",
                )
            }
        }
    }
}
