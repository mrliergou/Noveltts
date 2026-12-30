package app.noveltts.ui.settings

import app.noveltts.audio.IndependentBgm

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noveltts.data.config.BgmTrack
import app.noveltts.data.settings.SettingsStore
import app.noveltts.domain.UnattributedPolicy
import app.noveltts.forward.ForwardConfig
import app.noveltts.forward.ForwardController
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.BackgroundNotificationPermission
import app.noveltts.ui.common.Badge
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.FilterChipRow
import app.noveltts.ui.common.FluidMotion
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.InsetListRow
import app.noveltts.ui.common.VoiceField
import app.noveltts.ui.common.copyToClipboard
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.LocalVisualPreferences
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 后台朗读、分段与人物识别。 */
@Composable
internal fun ReadingBehaviorSettings(state: MainUiState, viewModel: MainViewModel) {
    BackgroundNotificationPermission(showSetting = true)
    InsetGroupedSection(title = "后台播放", contentPadding = PaddingValues(16.dp)) {
        ToggleSettingRow(
            title = "锁屏持续朗读",
            checked = state.keepAwake,
            onCheckedChange = viewModel::setKeepAwake,
            subtitle = "朗读时保持设备唤醒，可能增加耗电。暂停或停止时释放。",
        )
    }
    InsetGroupedSection(title = "朗读行为", contentPadding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ToggleSettingRow(
                title = "纯标点过滤",
                checked = state.punctuationFilter,
                onCheckedChange = viewModel::setPunctuationFilter,
                subtitle = "整段只有标点时不送去合成。",
            )
            InsetDivider(startIndent = 0.dp)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(text = "对话前后未写明说话人时", style = MaterialTheme.typography.bodyMedium, color = Ink)
                FilterChipRow(
                    options = listOf(
                        UnattributedPolicy.INHERIT to "沿用上一个说话人",
                        UnattributedPolicy.DEFAULT_VOICE to "用默认对话音色",
                    ),
                    selected = state.unattributedPolicy,
                    onSelect = viewModel::setUnattributedPolicy,
                )
            }
            InsetDivider(startIndent = 0.dp)
            InsetListRow(
                leadingIcon = AppIcon.TEXT,
                title = "高级识别规则",
                subtitle = "说话人识别词表与姓名性别提示（全局共用）",
                trailingText = state.bookLibrary.cues?.active?.name ?: "默认",
                onClick = { viewModel.openAdvancedRecognition(tab = 0) },
            )
        }
    }
    InsetGroupedSection(title = "朗读节奏", contentPadding = PaddingValues(16.dp)) {
        SliderSettingRow(
            title = "段落之间的停顿",
            value = state.silenceBetweenSegmentsMs,
            range = SettingsStore.SILENCE_RANGE,
            unit = " ms",
            onValueChange = viewModel::setSilenceBetweenSegmentsMs,
            subtitle = "应用内、系统 TTS 与 HTTP 多段合成均生效。",
        )
    }
}

/** 合成与网络：重试 / 超时 / 单段字符 / 后端健康 / Edge 端点。 */
@Composable
internal fun SynthesisNetworkSettings(state: MainUiState, viewModel: MainViewModel) {
    InsetGroupedSection(title = "合成参数", contentPadding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SliderSettingRow(
                title = "重试次数",
                value = state.maxRetryCount,
                range = SettingsStore.RETRY_COUNT_RANGE,
                unit = " 次",
                onValueChange = viewModel::setMaxRetryCount,
                subtitle = "遇到可重试的错误时，最多再试这么多次。设为 0 可关闭重试。",
            )
            InsetDivider(startIndent = 0.dp)
            SliderSettingRow(
                title = "请求超时",
                value = state.requestTimeoutSec,
                range = SettingsStore.REQUEST_TIMEOUT_RANGE,
                unit = " 秒",
                onValueChange = viewModel::setRequestTimeoutSec,
                subtitle = "在线请求等待响应的时间。网络较慢时可适当延长。",
            )
            InsetDivider(startIndent = 0.dp)
            SliderSettingRow(
                title = "单段最大字符",
                value = state.maxSegmentChars,
                range = SettingsStore.SEGMENT_CHARS_RANGE,
                unit = " 字",
                onValueChange = viewModel::setMaxSegmentChars,
                subtitle = "超过后会在句末切分，避免单次请求过长。",
            )
        }
    }
    InsetGroupedSection(title = "内置引擎 · 最近一次合成", contentPadding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf("edgetts" to "Edge 在线", "microsoft" to "Microsoft Embedded").forEachIndexed { index, (code, name) ->
                if (index > 0) InsetDivider(startIndent = 0.dp)
                val voices = state.voices.filter { it.engineCode == code }
                val result = state.engineHealth[code]
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("$name：${voices.count { it.usable }}/${voices.size} 个音色可用", style = MaterialTheme.typography.bodyMedium, color = Ink)
                    val statusText = when {
                        result == null -> if (code == "edgetts") "尚未试听，试听任意 Edge 音色即可验证连接" else "尚未试听离线音色"
                        result.code == 0 -> "最近一次合成成功"
                        else -> "最近一次合成失败 [${result.code}]，详情见诊断日志"
                    }
                    Text(statusText, style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
        }
    }
    EdgeEndpointSection(
        savedEndpoint = state.edgeEndpoint,
        onSave = viewModel::setEdgeEndpoint,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AmbienceSettings(state: MainUiState, viewModel: MainViewModel) {
    val prefs = LocalVisualPreferences.current
    val haptics = LocalHapticFeedback.current
    var sfxExpanded by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var expandedTrackId by rememberSaveable { mutableStateOf<String?>(null) }
    var removedTrackUndo by remember { mutableStateOf<Pair<BgmTrack, Int>?>(null) }

    val filesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.addBgmFiles(uris)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        if (treeUri != null) viewModel.addBgmFolder(treeUri)
    }
    val sfxPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importChapterSfxAudio(uri)
    }
    LaunchedEffect(Unit) {
        viewModel.recheckBgmPermissions()
    }

    InsetGroupedSection(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        ToggleSettingRow(
            title = "切章音效",
            checked = state.chapterSfxEnabled,
            onCheckedChange = viewModel::setChapterSfxEnabled,
            subtitle = "独立章节标题前播放 · 含 HTTP 转发",
        )
        InsetDivider(0.dp)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = if (sfxExpanded) "收起音效设置" else "调整切章音效") {
                    sfxExpanded = !sfxExpanded
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val style = if (state.chapterSfxPreset == app.noveltts.audio.ChapterSfxPreset.CUSTOM && !state.chapterSfxHasCustom)
                "自定义音频缺失，暂用翻页声" else state.chapterSfxPreset.label
            Text("$style · ${state.chapterSfxVolume}%", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Muted)
            Text(if (sfxExpanded) "收起" else "调整与试听", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            AppIconGlyph(if (sfxExpanded) AppIcon.CHEVRON_UP else AppIcon.CHEVRON_DOWN, size = 16.dp, tint = Muted)
        }
        if (sfxExpanded) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                app.noveltts.audio.ChapterSfxPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = preset == state.chapterSfxPreset,
                        onClick = {
                            if (preset == app.noveltts.audio.ChapterSfxPreset.CUSTOM && !state.chapterSfxHasCustom) {
                                sfxPicker.launch(arrayOf("audio/*"))
                            } else viewModel.setChapterSfxPreset(preset)
                        },
                        label = { Text(preset.label) },
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = viewModel::previewChapterSfx, enabled = state.chapterSfxVolume > 0) { Text("试听音效") }
                TextButton(onClick = { sfxPicker.launch(arrayOf("audio/*")) }) {
                    Text(if (state.chapterSfxHasCustom) "更换音频" else "导入音频")
                }
            }
            Text("自定义音频保留前 3 秒", style = MaterialTheme.typography.bodySmall, color = Muted)
            var sfxVolDraft by remember(state.chapterSfxVolume) { mutableStateOf(state.chapterSfxVolume.toFloat()) }
            val commitSfxVol: (Int) -> Unit = { target ->
                val clamped = target.coerceIn(SettingsStore.CHAPTER_SFX_VOLUME_RANGE)
                if (clamped == 0 || clamped == 100 || clamped == 200) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                sfxVolDraft = clamped.toFloat()
                viewModel.setChapterSfxVolume(clamped)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("切章音效音量", style = MaterialTheme.typography.bodyMedium, color = Ink, modifier = Modifier.weight(1f))
                Text(
                    text = "${sfxVolDraft.roundToInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = { commitSfxVol(sfxVolDraft.roundToInt() - 5) },
                    enabled = sfxVolDraft.roundToInt() > 0,
                ) { AppIconGlyph(AppIcon.REMOVE, size = 18.dp, contentDescription = "切章音量减 5%") }
                Slider(
                    value = sfxVolDraft,
                    onValueChange = { sfxVolDraft = it },
                    onValueChangeFinished = { commitSfxVol(sfxVolDraft.roundToInt()) },
                    valueRange = 0f..200f,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = { commitSfxVol(sfxVolDraft.roundToInt() + 5) },
                    enabled = sfxVolDraft.roundToInt() < 200,
                ) { AppIconGlyph(AppIcon.ADD, size = 18.dp, contentDescription = "切章音量加 5%") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(50, 100, 150, 200).forEach { preset ->
                    FilterChip(
                        selected = sfxVolDraft.roundToInt() == preset,
                        onClick = { commitSfxVol(preset) },
                        label = { Text("$preset%") },
                    )
                }
            }
        }
    }

    val independent = state.bgmPlayback.independent
    InsetGroupedSection(
        title = "背景音乐",
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ToggleSettingRow(
                title = "独立播放",
                checked = independent.active,
                onCheckedChange = viewModel::setIndependentBgm,
                enabled = independent.active || state.bgmTracks.isNotEmpty(),
                subtitle = when {
                    state.bgmTracks.isEmpty() -> "请先添加音乐"
                    independent.active -> "阅读器暂停或定时结束后，音乐仍会继续"
                    else -> "立即播放歌单，适合 HTTP 转发听书"
                },
            )
            if (independent.active) {
                ToggleSettingRow(
                    title = "记住暂停位置",
                    checked = state.bgmRememberPosition,
                    onCheckedChange = viewModel::setBgmRememberPosition,
                    subtitle = if (state.bgmRememberPosition) "本次独立播放内从暂停处继续" else "继续时从当前曲目开头播放",
                )
                ToggleSettingRow(
                    title = "关闭转发时停止音乐",
                    checked = state.bgmStopWithForward,
                    onCheckedChange = viewModel::setBgmStopWithForward,
                    subtitle = if (state.bgmStopWithForward) "停止 HTTP 转发时同时结束独立播放" else "停止 HTTP 转发后仍可独立播放",
                )
            } else {
                ToggleSettingRow(
                    title = "朗读时自动伴播",
                    checked = state.bgmEnabled,
                    onCheckedChange = viewModel::setBgmEnabled,
                    subtitle = "跟随应用内朗读和系统 TTS",
                )
            }
            InsetDivider(0.dp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppIconGlyph(AppIcon.MUSIC, size = 19.dp, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = backgroundMusicStatus(state),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (state.bgmPlayback.lastError != null || state.bgmMissingPermissionUris.isNotEmpty()) Accent else Ink,
                )
            }
            if (state.bgmTracks.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val (icon, label) = when {
                        independent == IndependentBgm.PAUSED -> AppIcon.PLAY to "继续播放"
                        independent.active -> AppIcon.PAUSE to "暂停音乐"
                        state.bgmPlayback.isPreview -> AppIcon.STOP to "停止试听"
                        else -> AppIcon.PLAY to "试听歌单"
                    }
                    OutlinedButton(
                        onClick = { viewModel.toggleBgmPlayback() },
                        enabled = independent.active || state.bgmVolume > 0 || state.bgmPlayback.isPreview,
                    ) {
                        AppIconGlyph(icon, size = 16.dp)
                        Text(label, Modifier.padding(start = 6.dp))
                    }
                    if (state.bgmTracks.size > 1) {
                        TextButton(onClick = viewModel::previousBgmTrack) { Text("上一首") }
                        TextButton(onClick = viewModel::nextBgmTrack) { Text("下一首") }
                    }
                }
            }
            if (state.bgmMissingPermissionUris.isNotEmpty() || state.bgmPlayback.permissionError) {
                InsetDivider(startIndent = 0.dp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { filesPicker.launch(arrayOf("audio/*")) }) { Text("重新授权文件") }
                    TextButton(onClick = { folderPicker.launch(null) }) { Text("重新授权文件夹") }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { filesPicker.launch(arrayOf("audio/*")) }) {
                    AppIconGlyph(AppIcon.ADD, size = 16.dp)
                    Text("添加音乐", Modifier.padding(start = 6.dp))
                }
                OutlinedButton(onClick = { folderPicker.launch(null) }) { Text("添加文件夹") }
            }
        }
    }

    InsetGroupedSection(title = "歌单播放", contentPadding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SliderSettingRow(
                title = "歌单音量",
                subtitle = "只调背景音乐，朗读人声和切章音效保持原音量。",
                value = state.bgmVolume,
                range = SettingsStore.BGM_VOLUME_RANGE,
                unit = "%",
                onValueChange = viewModel::setBgmVolume,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(10, 20, 35, 50).forEach { preset ->
                    FilterChip(
                        selected = state.bgmVolume == preset,
                        onClick = { viewModel.setBgmVolume(preset) },
                        label = { Text("$preset%") },
                    )
                }
            }
            InsetDivider(startIndent = 0.dp)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(text = "播放模式", style = MaterialTheme.typography.bodyMedium, color = Ink)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    app.noveltts.data.config.BgmPlayMode.entries.forEach { mode ->
                        FilterChip(
                            selected = state.bgmPlayMode == mode,
                            onClick = { viewModel.setBgmPlayMode(mode) },
                            label = { Text(mode.label) },
                        )
                    }
                }
            }
        }
    }

    if (confirmClear) ConfirmDialog(
        title = "清空歌单？",
        message = "将移除歌单中的 ${state.bgmTracks.size} 首音乐和已添加的文件夹。手机上的原文件会保留。",
        confirmLabel = "清空歌单",
        dangerous = true,
        onConfirm = {
            confirmClear = false
            expandedTrackId = null
            removedTrackUndo = null
            viewModel.clearBgmPlaylist()
        },
        onDismiss = { confirmClear = false },
    )

    removedTrackUndo?.let { (removedTrack, removedIndex) ->
        InsetGroupedSection(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "已移除《${removedTrack.displayName}》",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    viewModel.restoreBgmTrack(removedTrack, removedIndex)
                    removedTrackUndo = null
                }) { Text("撤销") }
            }
        }
    }

    if (state.bgmTracks.isNotEmpty()) {
        InsetGroupedSection(
            title = "音乐歌单（${state.bgmTracks.size} 首）",
            footnote = "单曲音量以歌单为基准，100% 跟随歌单，50% 减半。",
        ) {
            state.bgmTracks.forEachIndexed { index, track ->
                val isCurrent = state.bgmPlayback.currentTrackId == track.id && state.bgmPlayback.isPlaying
                val isPreviewing = isCurrent && state.bgmPlayback.isPreview
                val canPause = independent == IndependentBgm.PLAYING && state.bgmPlayback.currentTrackId == track.id
                val missingPerm = track.uri in state.bgmMissingPermissionUris
                val expanded = expandedTrackId == track.id
                if (index > 0) InsetDivider(startIndent = 16.dp)

                Column(Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = if (expanded) "收起《${track.displayName}》音量调节" else "展开《${track.displayName}》音量调节",
                            ) {
                                expandedTrackId = if (expanded) null else track.id
                            }
                            .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = track.displayName,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = when {
                                missingPerm -> "无读取权限，请重新授权"
                                isPreviewing -> "正在试听"
                                isCurrent -> "正在播放"
                                else -> null
                            }
                            if (sub != null) {
                                Text(
                                    text = sub,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (missingPerm) Accent else MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        Text(
                            text = trackGainLabel(track.volumePercent),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (expanded) MaterialTheme.colorScheme.primary else Muted,
                            textAlign = TextAlign.End,
                            modifier = Modifier
                                .widthIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (expanded) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                                    else MaterialTheme.colorScheme.surfaceContainerLow,
                                )
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                        AppIconGlyph(if (expanded) AppIcon.CHEVRON_UP else AppIcon.CHEVRON_DOWN, size = 14.dp, tint = Muted)
                        IconButton(
                            onClick = { viewModel.toggleBgmPlayback(track.id) },
                            enabled = canPause || isPreviewing || (!missingPerm && track.volumePercent > 0 && state.bgmVolume > 0),
                            modifier = Modifier.semantics {
                                val action = when {
                                    canPause -> "暂停"
                                    independent.active -> "播放"
                                    isPreviewing -> "停止试听"
                                    else -> "试听"
                                }
                                contentDescription = "$action《${track.displayName}》"
                            },
                        ) {
                            AppIconGlyph(
                                icon = when {
                                    canPause -> AppIcon.PAUSE
                                    isPreviewing -> AppIcon.STOP
                                    else -> AppIcon.PLAY
                                },
                                size = 18.dp,
                                tint = if (isPreviewing) MaterialTheme.colorScheme.primary else Ink,
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = expanded,
                        enter = fadeIn(FluidMotion.standardSpring(prefs.reducedMotion)) +
                            expandVertically(FluidMotion.standardSpring(prefs.reducedMotion)),
                        exit = fadeOut(FluidMotion.standardSpring(prefs.reducedMotion)) +
                            shrinkVertically(FluidMotion.standardSpring(prefs.reducedMotion)),
                    ) {
                        var draft by remember(track.id, track.volumePercent) { mutableStateOf(track.volumePercent) }
                        val commit: (Int) -> Unit = { next ->
                            val clamped = next.coerceIn(BgmTrack.VOLUME_RANGE)
                            draft = clamped
                            if (clamped == 0 || clamped == 100 || clamped == 200) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            if (clamped != track.volumePercent) {
                                viewModel.setBgmTrackVolume(track.id, clamped)
                            }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.55f))
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "单曲音量",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Muted,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "$draft%",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Ink,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.widthIn(min = 48.dp),
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { commit(draft - 5) },
                                    enabled = draft > BgmTrack.VOLUME_RANGE.first,
                                    modifier = Modifier.semantics {
                                        contentDescription = "将《${track.displayName}》单曲音量减少 5 个百分点"
                                    },
                                ) {
                                    AppIconGlyph(AppIcon.REMOVE, size = 18.dp)
                                }
                                Slider(
                                    value = draft.toFloat(),
                                    onValueChange = { draft = it.roundToInt().coerceIn(BgmTrack.VOLUME_RANGE) },
                                    onValueChangeFinished = { commit(draft) },
                                    valueRange = BgmTrack.VOLUME_RANGE.first.toFloat()..BgmTrack.VOLUME_RANGE.last.toFloat(),
                                    modifier = Modifier
                                        .weight(1f)
                                        .semantics {
                                            contentDescription = "《${track.displayName}》单曲音量"
                                            stateDescription = "$draft%"
                                        },
                                )
                                IconButton(
                                    onClick = { commit(draft + 5) },
                                    enabled = draft < BgmTrack.VOLUME_RANGE.last,
                                    modifier = Modifier.semantics {
                                        contentDescription = "将《${track.displayName}》单曲音量增加 5 个百分点"
                                    },
                                ) {
                                    AppIconGlyph(AppIcon.ADD, size = 18.dp)
                                }
                            }
                            Text(
                                trackMixSummary(state.bgmVolume, draft),
                                style = MaterialTheme.typography.bodySmall, color = Muted,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(50, 100, 150).forEach { preset ->
                                    FilterChip(
                                        selected = draft == preset,
                                        onClick = { commit(preset) },
                                        label = { Text("$preset%") },
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    TextButton(
                                        onClick = {
                                            removedTrackUndo = track to index
                                            if (expandedTrackId == track.id) expandedTrackId = null
                                            viewModel.removeBgmTrack(track.id)
                                        },
                                    ) {
                                        Text("移除曲目", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (state.bgmTracks.isNotEmpty() || state.bgmFolders.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.bgmFolders.isNotEmpty()) {
                TextButton(onClick = viewModel::refreshBgmFolders) { Text("刷新文件夹（${state.bgmFolders.size}）") }
            }
            TextButton(onClick = { confirmClear = true }) {
                Text("清空歌单", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
internal fun ExternalCallSettings(state: MainUiState, viewModel: MainViewModel) {
    BackgroundNotificationPermission(showSetting = true)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val running = state.forwardRunning
    val busy = state.forwardApplying
    val saved = state.savedForward
    val draft = state.forwardDraft ?: saved
    val dirty = state.forwardDraft != null
    val error = draft.config(true).validationError()
    val canImport = running && !busy
    var feedback by remember(saved, running) { mutableStateOf<String?>(null) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch { feedback = viewModel.exportLegadoTo(uri).getOrElse { "导出失败：${it.message}" } }
    }

    InsetGroupedSection(title = "HTTP 转发", contentPadding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ToggleSettingRow(
                title = "启用 HTTP 转发",
                checked = running,
                onCheckedChange = viewModel::toggleForward,
                enabled = !busy,
                subtitle = when {
                    busy -> "正在应用…"
                    running -> "运行中 · ${state.forwardBind}:${state.forwardPort}"
                    else -> "已停止 · ${state.forwardBind}:${state.forwardPort}"
                },
            )
            if (running) Text("处理中 ${state.forwardActiveRequests} · 排队 ${state.forwardQueuedRequests}（最多 9 条）",
                style = MaterialTheme.typography.labelSmall, color = Muted)
            state.forwardError?.let { Text(it, color = Accent, style = MaterialTheme.typography.bodySmall) }
            InsetDivider(startIndent = 0.dp)
            ToggleSettingRow(
                title = "防后台冻结保活（静音通道）",
                checked = state.forwardFreezeGuard,
                onCheckedChange = viewModel::setForwardFreezeGuard,
                subtitle = if (state.forwardFreezeGuard) {
                    "合成时启动静音通道，不抢音频焦点。空闲 5 分钟后停用。阅读器只播放已有音频时不会续期，游戏模式仍可能暂停转发。"
                } else {
                    "适用于一加 / OPPO / vivo 等易冻结后台转发的机型，默认关闭"
                },
            )
        }
    }

    InsetGroupedSection(
        title = "「阅读」联动",
        footnote = if (running) "配置含当前访问令牌，请勿公开分享。更换端口或令牌后需重新导入。" else "HTTP 转发尚未运行",
        contentPadding = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (dirty) Text("监听参数尚未保存，启停和导入仍用已保存的配置。", color = Accent,
                style = MaterialTheme.typography.bodySmall)
            Button(
                onClick = { feedback = openLegadoImport(context, saved.config(true)) },
                enabled = canImport,
                modifier = Modifier.fillMaxWidth(),
            ) {
                AppIconGlyph(AppIcon.EXTERNAL, size = 18.dp, modifier = Modifier.padding(end = 6.dp))
                Text("导入到「阅读」")
            }
            feedback?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
            OutlinedButton(
                onClick = {
                    feedback = null
                    copyToClipboard(context, "NovelTTS", viewModel.legadoJson(),
                        toastMessage = "已复制「阅读」朗读引擎配置", sensitive = true)
                },
                enabled = canImport,
                modifier = Modifier.fillMaxWidth(),
            ) {
                AppIconGlyph(AppIcon.COPY, size = 18.dp, modifier = Modifier.padding(end = 6.dp))
                Text("复制配置 JSON")
            }
            OutlinedButton(
                onClick = { exporter.launch("noveltts-legado.json") },
                enabled = canImport,
                modifier = Modifier.fillMaxWidth(),
            ) {
                AppIconGlyph(AppIcon.UPLOAD, size = 18.dp, modifier = Modifier.padding(end = 6.dp))
                Text("导出配置文件…")
            }
        }
    }

    InsetGroupedSection(title = "监听参数", contentPadding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = draft.portText,
                onValueChange = { viewModel.editForward(draft.copy(portText = it.filter(Char::isDigit).take(5))) },
                label = { Text("端口") },
                enabled = !busy,
                singleLine = true,
                isError = (draft.portText.toIntOrNull() ?: 0) !in SettingsStore.FORWARD_PORT_RANGE,
                supportingText = { Text("范围 1024–65535") },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(draft.bind == SettingsStore.FORWARD_BIND_LOOPBACK,
                    { viewModel.editForward(draft.copy(bind = SettingsStore.FORWARD_BIND_LOOPBACK)) },
                    enabled = !busy, label = { Text("仅本机") })
                FilterChip(draft.bind == SettingsStore.FORWARD_BIND_ALL,
                    { viewModel.editForward(draft.copy(bind = SettingsStore.FORWARD_BIND_ALL)) },
                    enabled = !busy, label = { Text("所有网卡") })
            }
            if (draft.bind == SettingsStore.FORWARD_BIND_ALL) {
                Text("局域网 HTTP 会明文传输文本与令牌。", color = Accent, style = MaterialTheme.typography.bodySmall)
            }
            OutlinedTextField(
                value = draft.token,
                onValueChange = { viewModel.editForward(draft.copy(token = it.take(512))) },
                label = { Text("访问令牌") },
                placeholder = { Text(if (running) "本机免令牌" else "开启时自动生成") },
                enabled = !busy,
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(onClick = { viewModel.editForward(draft.copy(token = java.util.UUID.randomUUID().toString())) },
                enabled = !busy) {
                AppIconGlyph(AppIcon.REFRESH, size = 18.dp, modifier = Modifier.padding(end = 6.dp))
                Text("生成新令牌")
            }
            error?.let { Text(it, color = Accent, style = MaterialTheme.typography.bodySmall) }
            if (dirty) {
                Button(
                    onClick = viewModel::applyForwardParameters,
                    enabled = error == null && !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    AppIconGlyph(AppIcon.CHECK, size = 18.dp, modifier = Modifier.padding(end = 6.dp))
                    Text(if (running) "应用新参数" else "保存参数")
                }
                TextButton(onClick = { viewModel.editForward(null) }, enabled = !busy) {
                    AppIconGlyph(AppIcon.CLOSE, size = 18.dp, modifier = Modifier.padding(end = 6.dp))
                    Text("放弃更改")
                }
            }
        }
    }
}

private fun openLegadoImport(context: Context, config: ForwardConfig): String? {
    val links = ForwardController.legadoImports
    val uri = Uri.parse(links.issue(config))
    // Restrict the short-lived link to the supported reader builds.
    for (reader in listOf("io.legato.kazusa", "io.legato.kazusa.debug", "com.legado.app.release")) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(reader))
            return null
        } catch (_: ActivityNotFoundException) {
            continue
        } catch (_: SecurityException) {
            links.invalidate()
            return "系统限制了跳转，可复制配置或导出文件。"
        }
    }
    links.invalidate()
    return "未找到兼容的「阅读」，可复制配置或导出文件。"
}

/** 离线许可证与 Android 系统语音。 */
@Composable
internal fun SystemIntegrationSettings(
    state: MainUiState,
    viewModel: MainViewModel,
    onOpenSystemSpeechSettings: () -> Unit,
) {
    LicenseSection(
        configured = state.licenseConfigured,
        mask = state.licenseMask,
        onSave = viewModel::setLicense,
    )
    InsetGroupedSection(
        title = "Android 系统朗读",
        contentPadding = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("首选引擎设为 NovelTTS 后，其他应用的系统朗读也会使用这里的配音规则。",
                style = MaterialTheme.typography.bodySmall, color = Muted)
            OutlinedButton(
                onClick = onOpenSystemSpeechSettings,
                modifier = Modifier.fillMaxWidth(),
            ) {
                AppIconGlyph(icon = AppIcon.EXTERNAL, size = 18.dp, modifier = Modifier.padding(end = 6.dp))
                Text("打开 Android 系统语音设置")
            }
            InsetDivider(0.dp)
            VoiceField(
                label = "系统朗读备用音色",
                voiceId = state.systemVoiceId,
                voices = state.usableVoices,
                onSelect = viewModel::selectSystemVoice,
            )
            Text(
                text = "工作台旁白和调用方指定的音色都不可用时，优先使用此音色。",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
        }
    }
}

/** Edge 在线音源端点。 */
@Composable
private fun EdgeEndpointSection(savedEndpoint: String, onSave: (String) -> Unit) {
    var draft by remember(savedEndpoint) { mutableStateOf(savedEndpoint) }
    InsetGroupedSection(
        title = "在线音源端点",
        footnote = "默认使用微软 Edge 在线朗读端点；代理或镜像可在此替换。",
        contentPadding = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text("WebSocket 地址") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onSave(draft.trim()) }, enabled = draft.isNotBlank()) { Text("保存") }
                OutlinedButton(
                    onClick = {
                        draft = SettingsStore.DEFAULT_EDGE_ENDPOINT
                        onSave(SettingsStore.DEFAULT_EDGE_ENDPOINT)
                    },
                ) {
                    AppIconGlyph(icon = AppIcon.REFRESH, size = 18.dp, modifier = Modifier.padding(end = 6.dp))
                    Text("恢复默认")
                }
            }
        }
    }
}

/** 微软离线许可证：保存后写入 Keystore 加密存储。 */
@Composable
private fun LicenseSection(configured: Boolean, mask: String, onSave: (String) -> Unit) {
    var input by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    if (confirmClear) app.noveltts.ui.common.ConfirmDialog(
        title = "清除离线许可证？",
        message = "清除后不含包内 license.txt 的微软离线音色将不可用。",
        confirmLabel = "清除",
        dangerous = true,
        onConfirm = { confirmClear = false; onSave("") },
        onDismiss = { confirmClear = false },
    )
    InsetGroupedSection(title = "微软离线许可证", contentPadding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(text = "全局离线许可证", style = MaterialTheme.typography.bodyLarge, color = Ink, modifier = Modifier.weight(1f))
                Badge(text = if (configured) "已配置" else "未配置", highlight = configured)
            }
            Text(
                text = if (configured) {
                    "当前全局许可证：$mask（包内自带 license.txt 的音色优先使用包内许可证）"
                } else {
                    "语音包自带 license.txt 时会自动读取；不含包内许可证的离线音色可在此填写全局许可证（加密保存在系统 Keystore）。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text("许可证密钥") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        if (input.isNotBlank()) {
                            onSave(input.trim())
                            input = ""
                        }
                    },
                    enabled = input.isNotBlank(),
                ) { Text("保存许可证") }
                if (configured) {
                    OutlinedButton(onClick = { confirmClear = true }) {
                        AppIconGlyph(icon = AppIcon.CLOSE, size = 18.dp, modifier = Modifier.padding(end = 6.dp))
                        Text("清除")
                    }
                }
            }
        }
    }
}
