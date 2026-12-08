package app.noveltts.ui.rules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import app.noveltts.ui.common.AppModalBottomSheet
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.addVisibleVoices
import app.noveltts.data.voicepack.removeVisibleVoices
import app.noveltts.ui.common.VoiceFilterControls
import app.noveltts.ui.common.rememberVoiceFilters
import app.noveltts.ui.common.ManageSoundsButton
import app.noveltts.ui.common.VoiceCostSummary
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.Badge
import app.noveltts.ui.common.BatchVoiceSelectionRow
import app.noveltts.ui.common.SearchField
import app.noveltts.ui.common.SelectedVoiceReorderRow
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.launch

/**
 * 规则编辑用的音色多选弹窗：勾选顺序即轮转顺序，已选音色排在列表最前并标出序号。
 * 不可用音色灰显、不可勾选，但保留在列表里说明它存在、缺什么。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RuleVoicePickerSheet(
    title: String,
    voices: List<VoiceDescriptor>,
    selectedIds: List<String>,
    onConfirm: (List<String>) -> Unit,
    onDismiss: () -> Unit,
    onPreview: ((VoiceDescriptor) -> Unit)? = null,
    onStopPreview: (() -> Unit)? = null,
    preferredGender: Int? = null,
) {
    DisposableEffect(Unit) { onDispose { onStopPreview?.invoke() } }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var savedDraft by rememberSaveable { mutableStateOf(selectedIds.joinToString("\n")) }
    val draft = remember(savedDraft) { savedDraft.lines().filter { it.isNotBlank() } }
    val filters = rememberVoiceFilters()
    var showSelected by rememberSaveable { mutableStateOf(false) }
    val hideThenDismiss: () -> Unit = {
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }
    val ordered = remember(voices, draft, preferredGender) {
        val pickedIndex = draft.withIndex().associate { it.value to it.index }
        voices.sortedWith(
            compareBy<VoiceDescriptor> { pickedIndex[it.systemName] ?: Int.MAX_VALUE }
                .thenByDescending { it.usable }
                .thenByDescending { preferredGender != null && it.gender == preferredGender }
                .thenBy { it.displayName },
        )
    }
    val visible = remember(ordered, query, filters.value) { ordered.filter { filters.value.matches(it, query) } }

    AppModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "header") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Ink,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = hideThenDismiss) {
                        AppIconGlyph(AppIcon.CLOSE, size = 18.dp)
                        Spacer(Modifier.width(4.dp))
                        Text("关闭")
                    }
                }
            }
            item(key = "search") {
                SearchField(value = query, onValueChange = { query = it }, placeholder = "搜索音色、语音包或引擎")
            }
            item(key = "filters") {
                VoiceFilterControls(voices, filters)
                ManageSoundsButton(filters.value.source) { onStopPreview?.invoke() }
            }
            item(key = "selection-actions") {
                val addition = addVisibleVoices(draft, visible)
                BatchVoiceSelectionRow(
                    selectedIds = draft,
                    addition = addition,
                    canRemoveVisible = visible.any { it.systemName in draft },
                    onAddVisible = { savedDraft = addition.ids.joinToString("\n") },
                    onRemoveVisible = { savedDraft = removeVisibleVoices(draft, visible).joinToString("\n") },
                    expanded = showSelected,
                    onToggleExpanded = { showSelected = !showSelected },
                )
            }
            if (showSelected) itemsIndexed(draft, key = { _, id -> "selected:$id" }) { index, id ->
                SelectedVoiceReorderRow(
                    index = index,
                    totalCount = draft.size,
                    voice = voices.firstOrNull { it.systemName == id },
                    ids = draft,
                    onChange = { savedDraft = it.joinToString("\n") },
                )
            }
            item(key = "count") {
                Text(
                    text = "匹配 ${visible.size} 个 · 已选 ${draft.size} 个，勾选顺序即轮转顺序",
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                )
            }
            if (visible.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = if (voices.isEmpty()) "还没有可用音色，点击「管理声音」导入包或添加在线服务。" else "没有匹配的音色。",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                }
            }
            items(visible, key = { "pick:" + it.systemName }) { voice ->
                val order = draft.indexOf(voice.systemName)
                val selectable = voice.usable || order >= 0
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (order >= 0) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = selectable) {
                            savedDraft = (if (order >= 0) draft - voice.systemName else draft + voice.systemName).joinToString("\n")
                        },
                ) {
                    Row(
                        modifier = Modifier
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .alpha(if (voice.usable) 1f else 0.6f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = voice.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (voice.usable) Ink else Muted,
                                )
                                if (order >= 0) {
                                    Spacer(Modifier.width(6.dp))
                                    Badge(text = "第 " + (order + 1) + " 个", highlight = true)
                                }
                            }
                            Text(
                                text = app.noveltts.ui.common.voiceSubtitle(voice),
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                            voice.unusableReason?.takeIf { it.isNotBlank() }?.let { reason ->
                                Spacer(Modifier.height(2.dp))
                                Text(text = reason, style = MaterialTheme.typography.labelSmall, color = Accent)
                            }
                            VoiceCostSummary(app.noveltts.data.voicepack.VoiceCosts.describe(voice))
                        }
                        if (onPreview != null && voice.usable) {
                            TextButton(onClick = { onPreview(voice) }) {
                                AppIconGlyph(AppIcon.PLAY, size = 16.dp)
                                Spacer(Modifier.width(4.dp))
                                Text("试听")
                            }
                        }
                    }
                }
            }
            item(key = "footer") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = hideThenDismiss) { Text("取消") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            onConfirm(draft)
                            hideThenDismiss()
                        },
                        enabled = draft.isNotEmpty(),
                    ) {
                        AppIconGlyph(AppIcon.CHECK, size = 18.dp)
                        Spacer(Modifier.width(4.dp))
                        Text("确定")
                    }
                }
            }
        }
    }
}
