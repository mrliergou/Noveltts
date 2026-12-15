package app.noveltts.ui.workbench

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noveltts.domain.BuiltInRole
import app.noveltts.engine.api.SynthesisParameters
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.books.BookPickerDialog
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.AppIntSliderRow
import app.noveltts.ui.common.EmptyState
import app.noveltts.ui.common.FluidMotion
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.LocalTabReselectTick
import app.noveltts.ui.common.WideContentContainer
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.LocalVisualPreferences
import app.noveltts.ui.theme.Muted
import kotlin.math.roundToInt

/**
 * 「朗读」主页面（编辑式阅读画布）：
 * - 旁白与默认对话常驻首位，配音规则和全局调节在其下方独立成组；
 * - 正文采用无硬边框纸面编辑区，分段预览直接铺于纸墨画布，去卡片化。
 */
@Composable
fun WorkbenchPage(state: MainUiState, viewModel: MainViewModel) {
    val prefs = LocalVisualPreferences.current
    val listState = rememberLazyListState()
    val reselectTick = LocalTabReselectTick.current
    LaunchedEffect(reselectTick) {
        if (reselectTick > 0) listState.animateScrollToItem(0)
    }

    var confirmSample by rememberSaveable { mutableStateOf(false) }
    // Keep one undo only while this page is open; long text must not enter saved instance state.
    var clearedText by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.text) { if (state.text.isNotEmpty()) clearedText = null }
    if (confirmSample) app.noveltts.ui.common.ConfirmDialog(
        title = "替换为示例文本？",
        message = "当前朗读文本将被示例替换。",
        confirmLabel = "替换",
        dangerous = true,
        onConfirm = {
            confirmSample = false
            clearedText = null
            viewModel.updateText(SampleTexts.random(exclude = state.text))
        },
        onDismiss = { confirmSample = false },
    )

    val rolesEditable = state.rolesLoadError == null
    var sheetRole by rememberSaveable { mutableStateOf<BuiltInRole?>(null) }
    var onlyUncertain by rememberSaveable { mutableStateOf(false) }
    var showBookPicker by rememberSaveable { mutableStateOf(false) }
    val activeBook = state.bookLibrary.activeBook
    val uncertainCount = remember(state.preview) { state.preview.count { it.uncertain } }
    LaunchedEffect(uncertainCount, state.previewBusy) {
        if (onlyUncertain && uncertainCount == 0 && !state.previewBusy) onlyUncertain = false
    }
    val showOnlyUncertain = onlyUncertain && uncertainCount > 0

    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "voices") {
                WorkbenchRoles(state) { sheetRole = it }
            }

            item(key = "controls-strip") {
                val expanded = state.globalControlsExpanded
                val bookEditable = state.booksLoadError == null && !state.bookBusy

                InsetGroupedSection {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clickable(
                                enabled = bookEditable && state.bookLibrary.books.isNotEmpty(),
                                role = Role.Button,
                                onClickLabel = "切换书籍或规则",
                            ) { showBookPicker = true }
                            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = when {
                                        activeBook == null -> "仅使用全局角色"
                                        activeBook.isBuiltIn -> "默认配音规则"
                                        else -> "配音规则 · ${activeBook.name}"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Ink,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (state.bookLibrary.books.isNotEmpty() && bookEditable) {
                                    Spacer(Modifier.width(4.dp))
                                    AppIconGlyph(AppIcon.CHEVRON_DOWN, size = 16.dp, tint = Muted)
                                }
                            }
                            val subtitle = state.booksLoadError ?: if (activeBook != null) {
                                "人物 ${activeBook.characters.size} · 声音池 ${activeBook.voicePool.size}"
                            } else {
                                "局部人物已暂停"
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.booksLoadError != null) Accent else Muted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { viewModel.openRoles(global = activeBook == null) }) {
                            Text("管理角色")
                        }
                    }

                    InsetDivider(startIndent = 16.dp)

                    val mutedVolume = state.volume == 0
                    val hasSourceSpeed = kotlin.math.abs(state.packSpeedMultiplier - 1f) >= 0.01f ||
                        kotlin.math.abs(state.onlineServiceSpeedMultiplier - 1f) >= 0.01f
                    val speedSummary = multiplierLabel(SynthesisParameters.globalRate(state.speed))
                    val volumeSummary = if (mutedVolume) "静音 0%" else "音量 ${volumeLabel(state.volume)}"
                    val globalSummary = buildList {
                        if (mutedVolume) add(volumeSummary)
                        add(speedSummary)
                        if (!mutedVolume) add(volumeSummary)
                        if (state.pitch != 25) add("音调 ${multiplierLabel(SynthesisParameters.globalPitch(state.pitch))}")
                        if (hasSourceSpeed) add("分源")
                    }.joinToString(" · ")
                    val chevronRotation by animateFloatAsState(
                        targetValue = if (expanded) 180f else 0f,
                        animationSpec = FluidMotion.snappySpring(prefs.reducedMotion),
                        label = "globalControlsChevron",
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(
                                onClickLabel = if (expanded) "收起语速与全局调节" else "展开语速与全局调节",
                                role = Role.Button,
                            ) { viewModel.setGlobalControlsExpanded(!expanded) }
                            .semantics { stateDescription = if (expanded) "已展开" else "已折叠" }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("语速与全局调节", style = MaterialTheme.typography.titleSmall, color = Ink)
                            Text(
                                text = globalSummary,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (mutedVolume) Accent else Muted,
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        AppIconGlyph(
                            icon = AppIcon.CHEVRON_DOWN,
                            size = 16.dp,
                            tint = Muted,
                            modifier = Modifier.graphicsLayer { rotationZ = chevronRotation },
                        )
                    }

                    AnimatedVisibility(
                        visible = expanded,
                        enter = fadeIn(FluidMotion.standardSpring(prefs.reducedMotion)) +
                            expandVertically(FluidMotion.standardSpring(prefs.reducedMotion)),
                        exit = fadeOut(FluidMotion.standardSpring(prefs.reducedMotion)) +
                            shrinkVertically(FluidMotion.standardSpring(prefs.reducedMotion)),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            InsetDivider(startIndent = 16.dp)
                            if (!rolesEditable) {
                                Text(
                                    text = "全局角色读取失败，暂不可修改；旁白与默认对话仍可调整。",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Accent,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                )
                            }
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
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
                                AppIntSliderRow(
                                    label = "语速",
                                    value = state.speed,
                                    range = 0..100,
                                    valueLabel = { multiplierLabel(SynthesisParameters.globalRate(it)) },
                                    onCommit = viewModel::updateSpeed,
                                    icon = AppIcon.SPEED,
                                    defaultValue = 50,
                                    showStepButtons = true,
                                )
                                AppIntSliderRow(
                                    label = "合成音量",
                                    value = state.volume,
                                    range = 0..50,
                                    valueLabel = ::volumeLabel,
                                    onCommit = viewModel::updateVolume,
                                    icon = AppIcon.VOLUME,
                                    defaultValue = 50,
                                    showStepButtons = true,
                                    subtitle = "调节播放响度请用手机音量键；0% 时新朗读无声。",
                                )
                                AppIntSliderRow(
                                    label = "音调",
                                    value = state.pitch,
                                    range = 0..75,
                                    valueLabel = { multiplierLabel(SynthesisParameters.globalPitch(it)) },
                                    onCommit = viewModel::updatePitch,
                                    icon = AppIcon.TUNE,
                                    defaultValue = 25,
                                    showStepButtons = true,
                                    subtitle = "1.00× 为原声音调；MiMo 等在线音色始终保持原声。",
                                )
                                InsetDivider(startIndent = 0.dp)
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
                                    AppIconGlyph(if (sourceSpeedExpanded) AppIcon.CHEVRON_UP else AppIcon.CHEVRON_DOWN, size = 16.dp, tint = Muted)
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
                                Text("新参数将在下次开始朗读时生效。", style = MaterialTheme.typography.labelSmall, color = Muted)
                            }
                        }
                    }
                }
            }

            // 纸面朗读文本输入区：去掉重描边 OutlinedTextField，直接呈现干净阅读质感。
            item(key = "input") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "朗读文本",
                            style = MaterialTheme.typography.labelMedium,
                            color = Muted,
                            modifier = Modifier.weight(1f).padding(start = 4.dp),
                        )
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
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 0.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        TextField(
                            value = state.text,
                            onValueChange = { clearedText = null; viewModel.updateText(it) },
                            placeholder = {
                                Text(
                                    "输入或粘贴小说段落，即可试听多角色朗读…",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = Muted.copy(alpha = 0.8f),
                                )
                            },
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink),
                            minLines = 3,
                            maxLines = 8,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                disabledContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                                disabledIndicatorColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                    if (state.text.isEmpty() && clearedText != null) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("文本已清空", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                clearedText?.let(viewModel::updateText)
                                clearedText = null
                            }) { Text("撤销清空") }
                        }
                    }
                }
            }

            // 书页式分段流头：无下划线重标题，仅按需显示进度与不确定筛选。
            item(key = "preview-title") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (state.previewBusy) "正在整理段落…" else "分段朗读（${state.preview.size}）",
                            style = MaterialTheme.typography.labelMedium,
                            color = Muted,
                            modifier = Modifier.weight(1f).padding(start = 4.dp),
                        )
                        if (uncertainCount > 0) {
                            TextButton(onClick = { onlyUncertain = !onlyUncertain }) {
                                AppIconGlyph(if (onlyUncertain) AppIcon.CLOSE else AppIcon.INFO, size = 15.dp, tint = Accent)
                                Spacer(Modifier.width(4.dp))
                                Text(if (onlyUncertain) "仅看 $uncertainCount 段不确定" else "$uncertainCount 段不确定")
                            }
                        }
                    }
                    if ((state.isSpeaking || state.isPaused) && state.totalSegments > 0) {
                        SegmentProgress(state)
                    }
                }
            }

            if (state.preview.isEmpty()) {
                item(key = "empty") { EmptyState("输入或粘贴文本后，这里会按段落展示旁白与角色对白。") }
            } else {
                val shown = state.preview.withIndex().filter { !showOnlyUncertain || it.value.uncertain }
                val alignedReading = !state.isPreview && state.totalSegments == state.preview.size
                itemsIndexed(shown, key = { _, item -> item.value.id }) { pos, (index, segment) ->
                    val isPreviewing = state.isPreview && state.playingSegmentIndex == index
                    val isReadingActive = alignedReading && state.isSpeaking && state.currentSegmentIndex == index
                    val isPausedCurrent = alignedReading && !state.isSpeaking && state.isPaused && state.currentSegmentIndex == index
                    PreviewRow(
                        segment = segment,
                        index = index,
                        isPlaying = isPreviewing || isReadingActive,
                        isPreviewing = isPreviewing,
                        isPausedCurrent = isPausedCurrent,
                        onPreview = { viewModel.previewSegment(index) },
                        showDivider = pos < shown.lastIndex,
                    )
                }
            }

            state.pipelineIssues.forEach { issue ->
                item {
                    Text(
                        text = "⚠ ${issue.field}：${issue.message}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Accent,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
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

    sheetRole?.let { role ->
        RoleConfigSheet(
            role = role,
            state = state,
            viewModel = viewModel,
            onDismiss = { sheetRole = null },
        )
    }
}

/** 朗读进度：细进度条 + 「第 N/M 段 · 旁白 · 音色名」状态行。 */
@Composable
private fun SegmentProgress(state: MainUiState) {
    val total = state.totalSegments
    LinearProgressIndicator(
        progress = {
            if (total <= 0) 0f else (state.completedSegments.toFloat() / total).coerceIn(0f, 1f)
        },
        modifier = Modifier.fillMaxWidth().height(3.dp),
        trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
    Text(
        text = segmentProgressLabel(state),
        style = MaterialTheme.typography.labelSmall,
        color = Muted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 4.dp),
    )
}

private fun segmentProgressLabel(state: MainUiState): String {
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
