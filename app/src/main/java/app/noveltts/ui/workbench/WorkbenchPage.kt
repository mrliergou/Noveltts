package app.noveltts.ui.workbench

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noveltts.domain.BuiltInRole
import app.noveltts.engine.api.SynthesisParameters
import app.noveltts.ui.WorkbenchUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.books.BookPickerDialog
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.EmptyState
import app.noveltts.ui.common.SectionCard
import app.noveltts.ui.common.SectionTitle
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlin.math.roundToInt


@Composable
fun WorkbenchPage(state: WorkbenchUiState, viewModel: MainViewModel) {
    var confirmSample by rememberSaveable { mutableStateOf(false) }
    // Keep one undo only while this page is open; long text must not enter saved instance state.
    var clearedText by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.text) { if (state.text.isNotEmpty()) clearedText = null }
    if (confirmSample) app.noveltts.ui.common.ConfirmDialog(
        title = "替换为示例文本？", message = "当前工作台文本将被示例替换。",
        confirmLabel = "替换", dangerous = true,
        onConfirm = {
            confirmSample = false
            clearedText = null
            viewModel.updateText(SampleTexts.random(exclude = state.text))
        },
        onDismiss = { confirmSample = false },
    )
    val rolesEditable = state.rolesLoadError == null
    var sheetTarget by rememberSaveable(stateSaver = RoleSheetTarget.Saver) { mutableStateOf<RoleSheetTarget?>(null) }
    val voiceNames = remember(state.voices) { state.voices.associate { it.systemName to it.displayName } }
    var onlyUncertain by rememberSaveable { mutableStateOf(false) }
    var showBookPicker by rememberSaveable { mutableStateOf(false) }
    val activeBook = state.bookLibrary.activeBook
    val uncertainCount = state.preview.count { it.uncertain }
    // 不确定的片段清零后筛选自动关闭，避免列表空着又没有恢复入口，也避免下次悄悄只显示一部分。
    if (onlyUncertain && uncertainCount == 0 && !state.previewBusy) onlyUncertain = false
    val showOnlyUncertain = onlyUncertain && uncertainCount > 0
    val voiceLabel: (String?) -> String = { id ->
        if (id.isNullOrBlank()) "未选择" else voiceNames[id] ?: "音色不可用"
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 全局语速/音量/音调置顶：先调全局再选角色，避免每次滚到底部。
        item(key = "global") {
            val expanded = state.globalControlsExpanded
            SectionCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(
                            onClickLabel = if (expanded) "折叠全局调节" else "展开全局调节",
                            role = Role.Button,
                        ) { viewModel.setGlobalControlsExpanded(!expanded) }
                        .semantics { stateDescription = if (expanded) "已展开" else "已折叠" },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("全局调节", fontWeight = FontWeight.SemiBold, color = Ink)
                        Text(
                            text = if (expanded) "新朗读与试听使用这些参数"
                                else "语速 ${multiplierLabel(SynthesisParameters.globalRate(state.speed))} · 音量 ${volumeLabel(state.volume)} · 音调 ${multiplierLabel(SynthesisParameters.globalPitch(state.pitch))}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                        )
                    }
                    AppIconGlyph(if (expanded) AppIcon.CHEVRON_UP else AppIcon.CHEVRON_DOWN, size = 18.dp, tint = Muted)
                }
                if (expanded) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("常用语速", style = MaterialTheme.typography.labelSmall, color = Muted)
                        listOf(35 to "较慢", 50 to "标准", 65 to "稍快", 80 to "快速").forEach { (preset, label) ->
                            FilterChip(
                                selected = state.speed == preset,
                                onClick = { viewModel.updateSpeed(preset) },
                                label = { Text("$label ${multiplierLabel(SynthesisParameters.globalRate(preset))}") },
                            )
                        }
                    }
                    SliderRow(AppIcon.SPEED, "语速", state.speed, maximum = 100, defaultValue = 50,
                        valueLabel = { multiplierLabel(SynthesisParameters.globalRate(it)) }, onCommit = viewModel::updateSpeed)
                    SliderRow(AppIcon.VOLUME, "合成音量", state.volume, maximum = 50, defaultValue = 50,
                        valueLabel = ::volumeLabel, onCommit = viewModel::updateVolume)
                    Text("调节当前播放响度请用手机音量键。合成音量为 0% 时，新朗读和试听无声。",
                        style = MaterialTheme.typography.labelSmall, color = Muted)
                    SliderRow(AppIcon.TUNE, "音调", state.pitch, maximum = 75, defaultValue = 25,
                        valueLabel = { multiplierLabel(SynthesisParameters.globalPitch(it)) }, onCommit = viewModel::updatePitch)
                    Text("1.00× 为原声音调；MiMo 等在线音色始终保持原声。",
                        style = MaterialTheme.typography.labelSmall, color = Muted)
                    HorizontalDivider()
                    var sourceSpeedExpanded by rememberSaveable { mutableStateOf(false) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(
                                onClickLabel = if (sourceSpeedExpanded) "折叠分来源语速" else "展开分来源语速",
                                role = Role.Button,
                            ) { sourceSpeedExpanded = !sourceSpeedExpanded }
                            .semantics { stateDescription = if (sourceSpeedExpanded) "已展开" else "已折叠" },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("分来源语速微调", style = MaterialTheme.typography.labelMedium, color = Ink)
                            Text(
                                text = "语音包 ${String.format(java.util.Locale.US, "%.2fx", state.packSpeedMultiplier)} · 在线服务 ${String.format(java.util.Locale.US, "%.2fx", state.onlineServiceSpeedMultiplier)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                        AppIconGlyph(if (sourceSpeedExpanded) AppIcon.CHEVRON_UP else AppIcon.CHEVRON_DOWN, size = 18.dp, tint = Muted)
                    }
                    if (sourceSpeedExpanded) {
                        if (kotlin.math.abs(state.packSpeedMultiplier - 1f) >= 0.01f || kotlin.math.abs(state.onlineServiceSpeedMultiplier - 1f) >= 0.01f) {
                            TextButton(onClick = {
                                viewModel.updatePackSpeedMultiplier(1f)
                                viewModel.updateOnlineServiceSpeedMultiplier(1f)
                            }) { Text("恢复 1.0x") }
                        }
                        SourceSpeedSlider("语音包语速", state.packSpeedMultiplier, viewModel::updatePackSpeedMultiplier)
                        SourceSpeedSlider("在线服务语速", state.onlineServiceSpeedMultiplier, viewModel::updateOnlineServiceSpeedMultiplier)
                        Text("来源微调也用于系统语音和 HTTP 朗读，松手后保存。", style = MaterialTheme.typography.labelSmall, color = Muted)
                    }
                    Text("拖动松手后保存。继续朗读沿用原参数；要使用新参数，请停止后重新开始。", style = MaterialTheme.typography.labelSmall, color = Muted)
                }
            }
        }

        item(key = "input") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("朗读文本", fontWeight = FontWeight.SemiBold, color = Ink, modifier = Modifier.weight(1f))
            if (state.text.isNotBlank()) {
                TextButton(onClick = { clearedText = state.text; viewModel.updateText("") }) {
                    Text("清空")
                }
            }
            TextButton(onClick = {
                if (state.text.isBlank()) {
                    clearedText = null
                    viewModel.updateText(SampleTexts.random())
                } else confirmSample = true
            }) {
                AppIconGlyph(AppIcon.TEXT, size = 16.dp)
                Spacer(Modifier.width(4.dp))
                Text("填入示例")
            }
        }
        OutlinedTextField(
            value = state.text,
            onValueChange = { clearedText = null; viewModel.updateText(it) },
            label = { Text("要朗读的文字") },
            placeholder = { Text("在这里输入或粘贴要朗读的文字…") },
            minLines = 3,
            maxLines = 8,
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.text.isEmpty() && clearedText != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("文本已清空", style = MaterialTheme.typography.bodySmall, color = Muted,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    clearedText?.let(viewModel::updateText)
                    clearedText = null
                }) { Text("撤销清空") }
            }
        }
        } }

        item(key = "current-book") {
            val bookEditable = state.booksLoadError == null && !state.bookBusy
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = activeBook?.name ?: "未选择书籍 · 使用全局角色",
                            fontWeight = FontWeight.SemiBold,
                            color = Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val subtitle = state.booksLoadError ?: if (activeBook != null) {
                            "${activeBook.characters.size} 个人物 · ${activeBook.voicePool.size} 个池音色 · 本书人物优先，全局角色补充"
                        } else {
                            "未选书，使用全局角色 · 换书请点击切换"
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.booksLoadError != null) Accent else Muted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (state.bookLibrary.books.isNotEmpty() && bookEditable) {
                        TextButton(onClick = { showBookPicker = true }) { Text("切换") }
                    }
                    TextButton(onClick = { viewModel.openRoles() }) { Text("管理") }
                }
            }
        }

        item(key = "roles-title") {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("默认声音", fontWeight = FontWeight.SemiBold, color = Ink, modifier = Modifier.weight(1f))
                    TextButton(onClick = { viewModel.openRoles(global = activeBook == null) }) {
                        AppIconGlyph(AppIcon.PERSON, size = 16.dp)
                        Spacer(Modifier.width(4.dp))
                        Text("管理角色")
                    }
                }
                HorizontalDivider()
                if (!rolesEditable) {
                    Text(
                        text = "角色规则读取失败，自定义角色暂不可修改；旁白与对话仍可调整。",
                        style = MaterialTheme.typography.labelSmall,
                        color = Accent,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
        item(key = "role-builtin:narrator") {
            val settings = state.builtInRoles.narrator
            RoleCard(
                name = "旁白",
                voiceLabel = voiceLabel(settings.voiceId),
                summary = rolePlaybackSummary(settings.rate, settings.pitch, settings.volume),
                required = true,
                onClick = { sheetTarget = RoleSheetTarget.BuiltIn(BuiltInRole.NARRATOR) },
            )
        }
        item(key = "role-builtin:dialogue") {
            val settings = state.builtInRoles.dialogue
            RoleCard(
                name = "对话",
                voiceLabel = voiceLabel(settings.voiceId),
                summary = rolePlaybackSummary(settings.rate, settings.pitch, settings.volume),
                required = true,
                onClick = { sheetTarget = RoleSheetTarget.BuiltIn(BuiltInRole.DIALOGUE) },
            )
        }
        item(key = "preview-title") {
        SectionTitle(if (state.previewBusy) "正在更新分段预览…" else "分段预览（${state.preview.size}）")
        if (uncertainCount > 0) {
            TextButton(onClick = { onlyUncertain = !onlyUncertain }) {
                AppIconGlyph(if (onlyUncertain) AppIcon.CLOSE else AppIcon.INFO, size = 16.dp, tint = Accent)
                Spacer(Modifier.width(4.dp))
                Text(if (onlyUncertain) "已筛出 $uncertainCount 段不确定 · 显示全部" else "$uncertainCount 段不确定 · 只看这些")
            }
        }
        // 暂停时也保留进度行：朗读中点试听会先暂停，进度行进出布局会让下面的预览列表整体错位。
        if ((state.isSpeaking || state.isPaused) && state.totalSegments > 0) SegmentProgress(state)
        }
        if (state.preview.isEmpty()) {
            item(key = "empty") { EmptyState("输入文本后，这里会显示旁白与对话的分段结果。") }
        } else {
            // 筛选只影响显示哪些行；序号、试听与播放高亮一律用完整预览里的原始下标。
            val shown = state.preview.withIndex().filter { !showOnlyUncertain || it.value.uncertain }
            items(shown, key = { it.value.id }) { (index, segment) ->
                PreviewRow(
                    segment = segment,
                    index = index,
                    isPlaying = state.playingSegmentIndex == index,
                    onPreview = { viewModel.previewSegment(index) },
                )
            }
        }
        state.pipelineIssues.forEach { issue -> item {
            Text(
                text = "⚠ ${issue.field}：${issue.message}",
                style = MaterialTheme.typography.labelSmall,
                color = Accent,
            )
        } }
    }

    if (showBookPicker) {
        BookPickerDialog(
            library = state.bookLibrary,
            enabled = state.booksLoadError == null && !state.bookBusy,
            onSelect = { id ->
                showBookPicker = false
                if (id != state.bookLibrary.activeBookId) viewModel.selectBook(id, state.bookLibrary.revision)
            },
            onDismiss = { showBookPicker = false },
        )
    }

    sheetTarget?.let { target ->
        RoleConfigSheet(
            target = target,
            state = state,
            viewModel = viewModel,
            onDismiss = { sheetTarget = null },
            onOpenAdvanced = { sheetTarget = null; viewModel.openRoles(global = true) },
        )
    }
}

/** 朗读进度：进度条 + 「第 N/M 段 · 旁白 · 音色名」状态行。 */
@Composable
private fun SegmentProgress(state: WorkbenchUiState) {
    val total = state.totalSegments
    val index = state.currentSegmentIndex
    LinearProgressIndicator(
        progress = {
            if (total <= 0) 0f else (state.completedSegments.toFloat() / total).coerceIn(0f, 1f)
        },
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp),
    )
    Spacer(Modifier.height(2.dp))
    Text(
        text = segmentProgressLabel(state),
        style = MaterialTheme.typography.labelSmall,
        color = Muted,
        maxLines = 1,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
    )
}

private fun segmentProgressLabel(state: WorkbenchUiState): String {
    val total = state.totalSegments
    if (total <= 0) return ""
    val index = state.currentSegmentIndex
    if (index < 0) return "准备朗读 · 共 $total 段"
    val kind = if (state.playbackIsDialogue) "对话" else "旁白"
    val voice = state.playbackVoiceName
    val suffix = if (voice.isBlank()) "" else " · $voice"
    return (if (state.isPreview) "单段试听 · $kind$suffix" else "第 ${index + 1}/$total 段 · $kind$suffix") +
        (state.playbackFallbackReason?.let { " · $it" } ?: "")
}

@Composable
private fun SliderRow(
    icon: AppIcon,
    label: String,
    value: Int,
    maximum: Int,
    defaultValue: Int,
    valueLabel: (Int) -> String,
    onCommit: (Int) -> Unit,
) {
    var draft by remember(value) { mutableStateOf(value.coerceIn(0, maximum)) }
    val commit: (Int) -> Unit = { next ->
        draft = next.coerceIn(0, maximum)
        if (draft != value) onCommit(draft)
    }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIconGlyph(icon, size = 18.dp, tint = Muted)
            Spacer(Modifier.width(6.dp))
            Text(label, fontWeight = FontWeight.SemiBold, color = Ink, modifier = Modifier.weight(1f))
            Text(valueLabel(draft), style = MaterialTheme.typography.labelLarge, color = Ink)
            TextButton(
                onClick = { commit(defaultValue) },
                enabled = draft != defaultValue,
                modifier = Modifier.semantics { contentDescription = "$label 恢复默认 ${valueLabel(defaultValue)}" },
            ) { Text("重置") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { commit(draft - 1) }, enabled = draft > 0) {
                AppIconGlyph(AppIcon.REMOVE, contentDescription = "减小$label")
            }
            Slider(
                value = draft.toFloat(),
                onValueChange = { draft = it.roundToInt() },
                onValueChangeFinished = { commit(draft) },
                valueRange = 0f..maximum.toFloat(),
                modifier = Modifier.weight(1f).semantics {
                    contentDescription = label
                    stateDescription = valueLabel(draft)
                },
            )
            IconButton(onClick = { commit(draft + 1) }, enabled = draft < maximum) {
                AppIconGlyph(AppIcon.ADD, contentDescription = "增大$label")
            }
        }
    }
}

private fun multiplierLabel(value: Float) = String.format(java.util.Locale.US, "%.2f×", value)
private fun volumeLabel(value: Int): String {
    val percent = (SynthesisParameters.globalVolume(value) * 100).roundToInt()
    return if (percent == 0) "静音 0%" else "$percent%"
}

@Composable
private fun SourceSpeedSlider(label: String, value: Float, onCommit: (Float) -> Unit) {
    var draft by remember(value) { mutableStateOf(value) }
    Column(Modifier.fillMaxWidth()) {
        Text("$label：${multiplierLabel(draft)}", style = MaterialTheme.typography.labelMedium, color = Ink)
        Slider(
            value = draft,
            onValueChange = { draft = it },
            onValueChangeFinished = { onCommit(draft) },
            valueRange = 0.5f..2.0f,
            steps = 29,
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = label
                stateDescription = multiplierLabel(draft)
            },
        )
    }
}
