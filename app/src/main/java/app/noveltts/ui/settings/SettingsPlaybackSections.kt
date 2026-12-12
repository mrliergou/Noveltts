package app.noveltts.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.noveltts.data.settings.SettingsStore
import app.noveltts.domain.UnattributedPolicy
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.BackgroundNotificationPermission
import app.noveltts.ui.common.Badge
import app.noveltts.ui.common.FilterChipRow
import app.noveltts.ui.common.SectionCard
import app.noveltts.ui.common.SectionTitle
import app.noveltts.ui.common.VoiceField
import app.noveltts.ui.common.copyToClipboard
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.launch

/** 朗读行为：标点过滤 / 系统默认音色 / 段间静音。 */
@Composable
internal fun ReadingBehaviorSettings(state: MainUiState, viewModel: MainViewModel) {
    BackgroundNotificationPermission(showSetting = true)
    SectionCard {
        ToggleSettingRow("锁屏持续朗读", state.keepAwake, viewModel::setKeepAwake,
            subtitle = "保持锁屏后的连续朗读；暂停或停止时结束。默认关闭。")
    }
    SectionTitle("朗读行为")
    SectionCard {
        ToggleSettingRow(
            title = "纯标点过滤",
            checked = state.punctuationFilter,
            onCheckedChange = viewModel::setPunctuationFilter,
            subtitle = "整段只有标点时不送去合成。",
        )
        VoiceField(
            label = "系统 TTS 兜底音色",
            voiceId = state.systemVoiceId,
            voices = state.usableVoices,
            onSelect = viewModel::selectSystemVoice,
        )
        Text(
            text = "工作台旁白音色不可用时，系统 TTS 自动改用此音色。",
            style = MaterialTheme.typography.labelSmall,
            color = Muted,
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = "对话前后未写明说话人时的处理方式：", color = Ink)
            FilterChipRow(
                options = listOf(
                    UnattributedPolicy.INHERIT to "沿用上一个说话人",
                    UnattributedPolicy.DEFAULT_VOICE to "用默认对话音色",
                ),
                selected = state.unattributedPolicy,
                onSelect = viewModel::setUnattributedPolicy,
            )
        }
    }
    SectionTitle("分段")
    SectionCard {
        SliderSettingRow(
            title = "段间静音时长",
            value = state.silenceBetweenSegmentsMs,
            range = SettingsStore.SILENCE_RANGE,
            unit = " ms",
            onValueChange = viewModel::setSilenceBetweenSegmentsMs,
            subtitle = "应用内、系统 TTS 与 HTTP 多段合成均生效。",
        )
    }
    val sfxPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importChapterSfxAudio(uri)
    }
    SectionTitle("切章音效")
    SectionCard {
        ToggleSettingRow(
            title = "检测到新章节时播放音效",
            checked = state.chapterSfxEnabled,
            onCheckedChange = viewModel::setChapterSfxEnabled,
            subtitle = "仅在独立章节标题（如「第201章 …」）前播放，三入口均生效并可掩盖首包等待。",
        )
        Text(text = "音效风格", color = Ink, style = MaterialTheme.typography.bodyMedium)
        FilterChipRow(
            options = app.noveltts.audio.ChapterSfxPreset.entries.map { it to it.label },
            selected = state.chapterSfxPreset,
            onSelect = viewModel::setChapterSfxPreset,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = viewModel::previewChapterSfx,
                modifier = Modifier.weight(1f),
            ) {
                Text("试听音效")
            }
            OutlinedButton(
                onClick = { sfxPicker.launch(arrayOf("audio/*")) },
                modifier = Modifier.weight(1f),
            ) {
                Text(if (state.chapterSfxHasCustom) "更换自定义音频" else "导入自定义音频")
            }
        }
        SliderSettingRow(
            title = "切章音效音量",
            value = state.chapterSfxVolume,
            range = SettingsStore.CHAPTER_SFX_VOLUME_RANGE,
            unit = "%",
            onValueChange = viewModel::setChapterSfxVolume,
        )
    }
}

/** 合成与网络：重试 / 超时 / 单段字符 / Edge 端点。 */
@Composable
internal fun SynthesisNetworkSettings(state: MainUiState, viewModel: MainViewModel) {
    SectionTitle("合成参数")
    SectionCard {
        SliderSettingRow(
            title = "重试次数",
            value = state.maxRetryCount,
            range = SettingsStore.RETRY_COUNT_RANGE,
            unit = " 次",
            onValueChange = viewModel::setMaxRetryCount,
            subtitle = "单段合成失败后的重试次数，0 表示不重试。",
        )
        SliderSettingRow(
            title = "请求超时",
            value = state.requestTimeoutSec,
            range = SettingsStore.REQUEST_TIMEOUT_RANGE,
            unit = " 秒",
            onValueChange = viewModel::setRequestTimeoutSec,
        )
        SliderSettingRow(
            title = "单段最大字符",
            value = state.maxSegmentChars,
            range = SettingsStore.SEGMENT_CHARS_RANGE,
            unit = " 字",
            onValueChange = viewModel::setMaxSegmentChars,
            subtitle = "超过后会在句末切分，避免单次请求过长。",
        )
    }
    SectionTitle("缓存")
    SectionCard {
        ToggleSettingRow(
            title = "复用已合成的音频",
            checked = state.cacheEnabled,
            onCheckedChange = viewModel::setCacheEnabled,
            subtitle = "同一段文字与音色参数重复朗读时直接播放缓存，不再请求引擎。",
        )
        SliderSettingRow(
            title = "缓存上限",
            value = state.cacheMaxMb,
            range = SettingsStore.CACHE_MAX_MB_RANGE,
            unit = " MB",
            onValueChange = viewModel::setCacheMaxMb,
            subtitle = "超出后自动删除最早使用的段落音频；关闭缓存不会删除已有文件。",
        )
    }
    SectionTitle("后端状态")
    SectionCard {
        listOf("edgetts" to "Edge 在线", "microsoft" to "Microsoft Embedded").forEach { (code, name) ->
            val voices = state.voices.filter { it.engineCode == code }
            val result = state.engineHealth[code]
            Text("$name：${voices.count { it.usable }}/${voices.size} 个音色可用", color = Ink)
            val statusText = when {
                result == null -> if (code == "edgetts") "尚未试听，试听任意 Edge 音色即可验证连接" else "尚未试听离线音色"
                result.code == 0 -> "最近一次合成成功"
                else -> "最近一次合成失败 [${result.code}]，详情见诊断日志"
            }
            Text(statusText, style = MaterialTheme.typography.labelSmall, color = Muted)
        }
    }
    SectionTitle("在线音源")
    EdgeEndpointCard(
        savedEndpoint = state.edgeEndpoint,
        onSave = viewModel::setEdgeEndpoint,
    )
}

/** 背景音乐：应用内朗读与系统 TTS 朗读时伴播，HTTP 转发不混入。 */
@Composable
internal fun BackgroundMusicSettings(state: MainUiState, viewModel: MainViewModel) {
    val filesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.addBgmFiles(uris)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        if (treeUri != null) viewModel.addBgmFolder(treeUri)
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        viewModel.recheckBgmPermissions()
    }
    SectionTitle("背景音乐")
    SectionCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AppIconGlyph(icon = AppIcon.INFO, size = 16.dp, tint = Accent)
            Text(
                text = "应用内朗读与系统 TTS 朗读时自动伴播（HTTP 转发不混入）",
                style = MaterialTheme.typography.labelMedium,
                color = Accent,
            )
        }
        ToggleSettingRow(
            title = "启用背景音乐",
            checked = state.bgmEnabled,
            onCheckedChange = viewModel::setBgmEnabled,
        )
        Text(
            text = backgroundMusicStatus(state),
            style = MaterialTheme.typography.labelSmall,
            color = if (state.bgmPlayback.lastError != null || state.bgmMissingPermissionUris.isNotEmpty()) Accent else Muted,
        )
        if (state.bgmTracks.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { viewModel.toggleBgmPreview() },
                    modifier = Modifier.weight(1f),
                ) {
                    AppIconGlyph(
                        icon = if (state.bgmPlayback.isPreview) AppIcon.STOP else AppIcon.PLAY,
                        size = 16.dp,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                    Text(if (state.bgmPlayback.isPreview) "停止试听" else "试听")
                }
                if (state.bgmTracks.size > 1) {
                    TextButton(onClick = viewModel::previousBgmTrack) { Text("上一首") }
                    TextButton(onClick = viewModel::nextBgmTrack) { Text("下一首") }
                }
            }
        }
    }
    if (state.bgmMissingPermissionUris.isNotEmpty() || state.bgmPlayback.permissionError) {
        SectionCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AppIconGlyph(icon = AppIcon.WARNING, size = 18.dp, tint = Accent)
                Text(
                    text = "部分音乐文件或文件夹缺少读取权限，请重新选择并授予访问权限。",
                    style = MaterialTheme.typography.labelMedium,
                    color = Accent,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { filesPicker.launch(arrayOf("audio/*")) }) { Text("重新授权文件") }
                TextButton(onClick = { folderPicker.launch(null) }) { Text("重新授权文件夹") }
            }
        }
    }
    SectionTitle("音源")
    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { filesPicker.launch(arrayOf("audio/*")) },
                modifier = Modifier.weight(1f),
            ) {
                Text("添加音乐文件")
            }
            OutlinedButton(
                onClick = { folderPicker.launch(null) },
                modifier = Modifier.weight(1f),
            ) {
                Text("选择音乐文件夹")
            }
        }
        if (state.bgmFolders.isNotEmpty() || state.bgmTracks.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.bgmFolders.isNotEmpty()) {
                    TextButton(onClick = viewModel::refreshBgmFolders) { Text("刷新文件夹") }
                }
                if (state.bgmTracks.isNotEmpty()) {
                    TextButton(onClick = viewModel::clearBgmPlaylist) { Text("清空列表") }
                }
            }
        }
        Text(
            text = "支持一次多选多个音频文件或直接授权音乐文件夹；若系统回收权限，界面会主动提醒重新授权。",
            style = MaterialTheme.typography.labelSmall,
            color = Muted,
        )
    }
    SectionTitle("播放")
    SectionCard {
        SliderSettingRow(
            title = "背景音乐全局音量",
            value = state.bgmVolume,
            range = SettingsStore.BGM_VOLUME_RANGE,
            unit = "%",
            onValueChange = viewModel::setBgmVolume,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(10, 20, 35, 50).forEach { preset ->
                FilterChip(
                    selected = state.bgmVolume == preset,
                    onClick = { viewModel.setBgmVolume(preset) },
                    label = { Text("$preset%") },
                )
            }
        }
        Text(text = "播放模式", color = Ink, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            app.noveltts.data.config.BgmPlayMode.entries.forEach { mode ->
                FilterChip(
                    selected = state.bgmPlayMode == mode,
                    onClick = { viewModel.setBgmPlayMode(mode) },
                    label = { Text(mode.label) },
                )
            }
        }
    }
    if (state.bgmTracks.isNotEmpty()) {
        SectionTitle("音乐列表（${state.bgmTracks.size} 首）")
        SectionCard {
            state.bgmTracks.forEachIndexed { index, track ->
                val isCurrent = state.bgmPlayback.currentTrackId == track.id && state.bgmPlayback.isPlaying
                val missingPerm = track.uri in state.bgmMissingPermissionUris
                if (index > 0) {
                    androidx.compose.material3.HorizontalDivider()
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.displayName,
                                color = if (isCurrent) Accent else Ink,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (missingPerm) {
                                Text(
                                    text = "无读取权限，请重新授权",
                                    color = Accent,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            } else if (isCurrent) {
                                Text(
                                    text = if (state.bgmPlayback.isPreview) "正在试听" else "正在播放",
                                    color = Accent,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                        TextButton(onClick = { viewModel.toggleBgmPreview(track.id) }) {
                            Text(if (isCurrent && state.bgmPlayback.isPreview) "停止" else "试听")
                        }
                        TextButton(onClick = { viewModel.removeBgmTrack(track.id) }) {
                            Text("移除")
                        }
                    }
                    SliderSettingRow(
                        title = "单曲音量",
                        value = track.volumePercent,
                        range = app.noveltts.data.config.BgmTrack.VOLUME_RANGE,
                        unit = "%",
                        onValueChange = { viewModel.setBgmTrackVolume(track.id, it) },
                    )
                }
            }
        }
    }
}

/** Apply a complete configuration draft; retain it after a failed bind or commit. */
@Composable
internal fun ExternalCallSettings(state: MainUiState, viewModel: MainViewModel) {
    BackgroundNotificationPermission(showSetting = true)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by rememberSaveable(state.forwardEnabled) { mutableStateOf(state.forwardEnabled) }
    var portText by rememberSaveable(state.forwardPort) { mutableStateOf(state.forwardPort.toString()) }
    var bind by rememberSaveable(state.forwardBind) { mutableStateOf(state.forwardBind) }
    var token by rememberSaveable(state.forwardToken) {
        mutableStateOf(state.forwardToken.ifBlank { java.util.UUID.randomUUID().toString() })
    }
    var resultMessage by remember { mutableStateOf<String?>(null) }
    var applying by remember { mutableStateOf(false) }
    val port = portText.toIntOrNull()
    val config = app.noveltts.forward.ForwardConfig(enabled, bind, port ?: 0, token)
    val error = config.validationError()
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch { resultMessage = viewModel.exportLegadoTo(uri).getOrElse { "导出失败：${it.message}" } }
    }
    SectionTitle("监听配置")
    SectionCard {
        Text("保存后统一应用。转发运行期间可退出本应用，通知中可以停止监听。", style = MaterialTheme.typography.labelSmall, color = Muted)
        ToggleSettingRow("启用 HTTP 转发", enabled, { enabled = it })
        OutlinedTextField(portText, { portText = it.filter(Char::isDigit).take(5) }, label = { Text("端口") },
            singleLine = true, isError = port == null || port !in SettingsStore.FORWARD_PORT_RANGE,
            supportingText = { Text("范围 1024–65535") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(bind == SettingsStore.FORWARD_BIND_LOOPBACK, { bind = SettingsStore.FORWARD_BIND_LOOPBACK }, label = { Text("仅本机") })
            FilterChip(bind == SettingsStore.FORWARD_BIND_ALL, { bind = SettingsStore.FORWARD_BIND_ALL }, label = { Text("所有网卡") })
        }
        OutlinedTextField(token, { token = it.take(512) }, label = { Text("访问令牌") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        TextButton({ token = java.util.UUID.randomUUID().toString() }) { Text("生成新令牌") }
        error?.let { Text(it, color = Accent) }
        Button(onClick = { scope.launch {
            applying = true
            resultMessage = viewModel.applyForwardConfig(config).getOrElse { "应用失败：${it.message}" }
            applying = false
        } }, enabled = error == null && !applying && !state.forwardApplying, modifier = Modifier.fillMaxWidth()) {
            Text(if (applying || state.forwardApplying) "正在应用…" else "保存并应用")
        }
        TextButton({ enabled = state.forwardEnabled; portText = state.forwardPort.toString(); bind = state.forwardBind; token = state.forwardToken }) {
            Text("恢复已保存配置")
        }
        resultMessage?.let { Text(it, color = Accent) }
    }
    SectionTitle("实际运行状态")
    SectionCard {
        Badge(if (state.forwardRunning) "运行中" else if (state.forwardApplying) "启动中" else "未运行", state.forwardRunning)
        Text(if (state.forwardRunning) "http://${state.forwardBind}:${state.forwardPort}/tts" else "当前没有成功建立监听", color = Muted)
        Text("处理中 ${state.forwardActiveRequests} · 排队 ${state.forwardQueuedRequests}（最多 9 条）", style = MaterialTheme.typography.labelSmall)
        state.forwardError?.let { Text(it, color = Accent) }
    }
    SectionTitle("「阅读」(Legado) 导入配置")
    SectionCard {
        Text("可在「阅读」(Legado) 的朗读引擎管理中一键导入，自动携带当前端口与访问令牌；更换令牌后需重新导入。", style = MaterialTheme.typography.labelSmall, color = Muted)
        OutlinedButton({ copyToClipboard(context, "NovelTTS", viewModel.legadoJson(), toastMessage = "「阅读」(Legado) 配置已复制", sensitive = true) }, enabled = state.forwardRunning) { Text("复制「阅读」(Legado) 导入配置") }
        OutlinedButton({ exporter.launch("noveltts-legado.json") }, enabled = state.forwardRunning) { Text("导出配置文件…") }
    }
}

/** 系统集成：离线许可证 + 系统语音设置 + 清空最近文本。 */
@Composable
internal fun SystemIntegrationSettings(
    state: MainUiState,
    viewModel: MainViewModel,
    onOpenSystemSpeechSettings: () -> Unit,
) {
    var confirmClearText by remember { mutableStateOf(false) }
    if (confirmClearText) app.noveltts.ui.common.ConfirmDialog(
        title = "清除最近文本？", message = "将清空工作台文本及其本机保存内容。",
        confirmLabel = "清除", dangerous = true,
        onConfirm = { confirmClearText = false; viewModel.clearRecentText() },
        onDismiss = { confirmClearText = false },
    )
    SectionTitle("微软离线许可证")
    LicenseCard(
        configured = state.licenseConfigured,
        mask = state.licenseMask,
        onSave = viewModel::setLicense,
    )
    SectionTitle("系统集成")
    SectionCard {
        Text(
            text = "在系统文字转语音设置中选择 NovelTTS 作为首选引擎后，阅读器等应用即可直接调用本应用的音色与角色配置。",
            style = MaterialTheme.typography.labelSmall,
            color = Muted,
        )
        OutlinedButton(
            onClick = onOpenSystemSpeechSettings,
            modifier = Modifier.fillMaxWidth(),
        ) {
            AppIconGlyph(
                icon = AppIcon.EXTERNAL,
                size = 18.dp,
                modifier = Modifier.padding(end = 6.dp),
            )
            Text("打开系统语音设置")
        }
        OutlinedButton(
            onClick = { confirmClearText = true },
            modifier = Modifier.fillMaxWidth(),
        ) {
            AppIconGlyph(
                icon = AppIcon.DELETE,
                size = 18.dp,
                modifier = Modifier.padding(end = 6.dp),
            )
            Text("清除最近文本")
        }
        Text(
            text = "最近文本只保存在本机，用于下次打开时恢复输入框。",
            style = MaterialTheme.typography.labelSmall,
            color = Muted,
        )
    }
}

/** Edge 在线音源端点。 */
@Composable
private fun EdgeEndpointCard(savedEndpoint: String, onSave: (String) -> Unit) {
    var draft by remember(savedEndpoint) { mutableStateOf(savedEndpoint) }
    SectionCard {
        Text(text = "Edge 端点", color = Ink)
        Text(
            text = "默认使用微软 Edge 在线朗读端点；代理或镜像可在此替换。",
            style = MaterialTheme.typography.labelSmall,
            color = Muted,
        )
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            label = { Text("WebSocket 地址") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onSave(draft.trim()) },
                enabled = draft.isNotBlank(),
            ) {
                Text("保存")
            }
            OutlinedButton(
                onClick = {
                    draft = SettingsStore.DEFAULT_EDGE_ENDPOINT
                    onSave(SettingsStore.DEFAULT_EDGE_ENDPOINT)
                },
            ) {
                AppIconGlyph(
                    icon = AppIcon.REFRESH,
                    size = 18.dp,
                    modifier = Modifier.padding(end = 6.dp),
                )
                Text("恢复默认")
            }
        }
    }
}

/** 微软离线许可证：保存后写入 Keystore 加密存储。 */
@Composable
private fun LicenseCard(configured: Boolean, mask: String, onSave: (String) -> Unit) {
    var input by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    if (confirmClear) app.noveltts.ui.common.ConfirmDialog(
        title = "清除离线许可证？", message = "清除后不含包内 license.txt 的微软离线音色将不可用。",
        confirmLabel = "清除", dangerous = true,
        onConfirm = { confirmClear = false; onSave("") }, onDismiss = { confirmClear = false },
    )
    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = "微软离线许可证", color = Ink, modifier = Modifier.weight(1f))
            Badge(text = if (configured) "已配置" else "未配置", highlight = configured)
        }
        Text(
            text = if (configured) {
                "当前全局许可证：$mask（包内自带 license.txt 的音色优先使用包内许可证）"
            } else {
                "语音包自带 license.txt 时会自动读取；不含包内许可证的离线音色可在此填写全局许可证（加密保存在系统 Keystore）。"
            },
            style = MaterialTheme.typography.labelSmall,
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
            ) {
                Text("保存许可证")
            }
            if (configured) {
                OutlinedButton(onClick = { confirmClear = true }) {
                    AppIconGlyph(
                        icon = AppIcon.CLOSE,
                        size = 18.dp,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                    Text("清除")
                }
            }
        }
    }
}
