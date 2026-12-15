package app.noveltts.ui.books

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.noveltts.data.config.BookLibraryJson
import app.noveltts.data.voicepack.addVisibleVoices
import app.noveltts.data.voicepack.removeVisibleVoices
import app.noveltts.data.voicepack.sourceKey
import app.noveltts.data.voicepack.voiceSources
import app.noveltts.domain.BookRoleProfile
import app.noveltts.domain.BookVoiceMode
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.BatchVoiceSelectionRow
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.EmptyState
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.ManageSoundsButton
import app.noveltts.ui.common.SearchField
import app.noveltts.ui.common.SelectedVoiceReorderRow
import app.noveltts.ui.common.VoiceFilterControls
import app.noveltts.ui.common.VoiceSelectRow
import app.noveltts.ui.common.VoiceSourceSection
import app.noveltts.ui.common.voiceSourceHeader
import app.noveltts.ui.common.WideContentContainer
import app.noveltts.ui.common.rememberVoiceFilters
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.launch

/**
 * 独立声音池管理推送页（取代原满屏底部弹层）：
 * 支持搜索、筛选、批量加入/移除、顺序微调、试听、管理声音跳转保活与按池重配人物。
 */
@Composable
internal fun VoicePoolPage(
    profile: BookRoleProfile,
    state: MainUiState,
    viewModel: MainViewModel,
) {
    val scope = rememberCoroutineScope()
    var poolText by rememberSaveable(profile.id, profile.revision) {
        mutableStateOf(profile.voicePool.joinToString("\n"))
    }
    var query by rememberSaveable(profile.id) { mutableStateOf("") }
    var selectedExpanded by rememberSaveable(profile.id) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by rememberSaveable(profile.id) { mutableStateOf<String?>(null) }
    var confirmDiscard by rememberSaveable(profile.id) { mutableStateOf(false) }
    var confirmReassign by remember(profile.id) { mutableStateOf(false) }
    var poolPreviewId by remember { mutableStateOf<String?>(null) }
    val currentPreviewId by rememberUpdatedState(state.previewVoiceId)
    DisposableEffect(profile.id) {
        onDispose { if (poolPreviewId != null && currentPreviewId == poolPreviewId) viewModel.stopPreview() }
    }

    val ids = remember(poolText) { poolText.lines().filter { it.isNotBlank() } }
    val dirty = ids != profile.voicePool
    val busy = state.bookBusy || saving
    val filters = rememberVoiceFilters()
    val candidates = remember(state.voices, query, filters.value) {
        state.voices.filter { it.usable && filters.value.matches(it, query) }
    }
    val addition = remember(ids, candidates) { addVisibleVoices(ids, candidates, BookLibraryJson.MAX_POOL) }
    val voicesById = remember(state.voices) { state.voices.associateBy { it.systemName } }
    val usableCount = remember(profile.voicePool, state.voices) {
        val usableSet = state.voices.filter { it.usable }.mapTo(HashSet()) { it.systemName }
        profile.voicePool.count { it in usableSet }
    }
    val poolBoundCount = remember(profile.characters) {
        profile.characters.count { it.voiceMode == BookVoiceMode.POOL }
    }

    BackHandler(enabled = dirty && !busy) { confirmDiscard = true }

    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "summary") {
                    InsetGroupedSection(
                        title = "声音池状态（${ids.size} / ${BookLibraryJson.MAX_POOL}）",
                        footnote = "新增人物沿用首次均衡分配；修改声音池不重绑已有角色。如需重配，点击下方「按池重配人物」。",
                        contentPadding = PaddingValues(16.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "已选 ${ids.size} 个音色 · 当前已保存中 $usableCount 个可用",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Ink,
                            )
                            BatchVoiceSelectionRow(
                                selectedIds = ids,
                                addition = addition,
                                canRemoveVisible = removeVisibleVoices(ids, candidates) != ids,
                                onAddVisible = { poolText = addition.ids.joinToString("\n") },
                                onRemoveVisible = { poolText = removeVisibleVoices(ids, candidates).joinToString("\n") },
                                expanded = selectedExpanded,
                                onToggleExpanded = { selectedExpanded = !selectedExpanded },
                                enabled = !busy,
                            )
                            if (addition.exceedsLimit) {
                                Text(
                                    "最多选择 ${BookLibraryJson.MAX_POOL} 个声音，当前结果超出上限，请缩小筛选范围。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            if (!dirty && usableCount > 0 && poolBoundCount > 0) {
                                OutlinedButton(
                                    onClick = { confirmReassign = true },
                                    enabled = !busy,
                                ) { Text("按当前声音池重配人物（$poolBoundCount 人）") }
                            }
                        }
                    }
                }

                if (selectedExpanded && ids.isNotEmpty()) {
                    item(key = "selected-list") {
                        InsetGroupedSection(title = "已选顺序（${ids.size}）", contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) {
                            ids.forEachIndexed { index, voiceId ->
                                if (index > 0) InsetDivider(startIndent = 0.dp)
                                SelectedVoiceReorderRow(
                                    index = index,
                                    totalCount = ids.size,
                                    voice = voicesById[voiceId],
                                    ids = ids,
                                    onChange = { next -> poolText = next.joinToString("\n") },
                                    enabled = !busy,
                                )
                            }
                        }
                    }
                }

                item(key = "search-filters") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SearchField(query, { query = it }, "搜索音色、语音包或引擎")
                        VoiceFilterControls(state.voices, filters, enabled = !busy)
                        if (!busy) ManageSoundsButton(filters.value.source) { viewModel.stopPreview() }
                        Text("${candidates.size} 个可选音色", style = MaterialTheme.typography.labelMedium, color = Muted)
                    }
                }

                if (candidates.isEmpty()) {
                    item(key = "empty") {
                        EmptyState("没有匹配的可用音色，调整筛选或前往「管理声音」导入语音包。")
                    }
                } else {
                    val sources = voiceSources(state.voices)
                    val grouped = candidates.map { it.sourceKey }.distinct().map { key ->
                        key to candidates.filter { it.sourceKey == key }
                    }
                    grouped.forEach { (sourceKey, groupVoices) ->
                        val source = sources.firstOrNull { it.key == sourceKey }
                        val title = source?.label(sources.count { it.name == source.name } > 1) ?: groupVoices.first().packName
                        voiceSourceHeader(sourceKey, title, groupVoices)
                        item(key = "pool-group:$sourceKey") {
                            VoiceSourceSection(groupVoices) {
                                groupVoices.forEachIndexed { idx, voice ->
                                    if (idx > 0) InsetDivider(startIndent = 16.dp)
                                    val picked = voice.systemName in ids
                                    val playing = state.previewVoiceId == voice.systemName
                                    VoiceSelectRow(
                                        voice = voice,
                                        selected = picked,
                                        multiSelect = true,
                                        onClick = {
                                            if (!busy) {
                                                val next = if (picked) ids - voice.systemName
                                                else if (ids.size < BookLibraryJson.MAX_POOL) ids + voice.systemName
                                                else ids
                                                poolText = next.joinToString("\n")
                                            }
                                        },
                                        onPreview = {
                                            if (playing) {
                                                viewModel.stopPreview()
                                                poolPreviewId = null
                                            } else {
                                                poolPreviewId = voice.systemName
                                                viewModel.previewVoice(voice)
                                            }
                                        },
                                        playing = playing,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            error?.let {
                Text(
                    text = it,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            InsetDivider(startIndent = 0.dp)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = { if (dirty) confirmDiscard = true else viewModel.navigateBack() },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) { Text(if (dirty) "取消" else "返回") }
                Button(
                    onClick = {
                        saving = true
                        error = null
                        scope.launch {
                            val result = viewModel.updateBook(profile, profile.name, ids)
                            saving = false
                            if (result.isSuccess) viewModel.navigateBack()
                            else error = result.exceptionOrNull()?.message ?: "声音池保存失败"
                        }
                    },
                    enabled = !busy && dirty,
                    modifier = Modifier.weight(1f),
                ) { Text(if (saving) "正在保存…" else "保存声音池") }
            }
        }
    }

    if (confirmDiscard) {
        ConfirmDialog(
            title = "放弃声音池修改？",
            message = "当前调整尚未保存。",
            confirmLabel = "放弃",
            dangerous = true,
            onConfirm = { confirmDiscard = false; viewModel.navigateBack() },
            onDismiss = { confirmDiscard = false },
        )
    }

    if (confirmReassign) {
        ConfirmDialog(
            title = "按当前声音池重配人物？",
            message = "将为「${profile.name}」所有「声音池分配」人物重新分配当前声音池中的可用音色；手动指定的固定人物不受影响。",
            confirmLabel = "重新分配",
            dangerous = false,
            onConfirm = {
                confirmReassign = false
                viewModel.reassignBookPoolCharacters(profile)
            },
            onDismiss = { confirmReassign = false },
        )
    }
}
