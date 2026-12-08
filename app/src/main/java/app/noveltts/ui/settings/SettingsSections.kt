package app.noveltts.ui.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.update.AppUpdateChecker
import app.noveltts.data.update.UpdateCheckResult
import app.noveltts.domain.UnattributedPolicy
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.AppIntSliderRow
import app.noveltts.ui.common.BackgroundNotificationPermission
import app.noveltts.ui.common.Badge
import app.noveltts.ui.common.SectionCard
import app.noveltts.ui.common.SectionTitle
import app.noveltts.ui.common.FilterChipRow
import app.noveltts.ui.common.VoiceField
import app.noveltts.ui.common.copyToClipboard
import app.noveltts.ui.common.formatSize
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.AppearanceSelector
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** 一级列表里的一个二级页入口。 */
private data class SettingsEntry(
    val page: SettingsDetailPage,
    val icon: AppIcon,
    val subtitle: String,
)

/** A grouped index exposes summaries; complete tasks open as ordinary pages. */
@Composable
internal fun SettingsIndexPage(state: MainUiState, onOpenServices: () -> Unit, onOpen: (SettingsDetailPage) -> Unit) {
    val reading = listOf(
        SettingsEntry(SettingsDetailPage.READING, AppIcon.VOICE, readingSummary(state)),
        SettingsEntry(SettingsDetailPage.PROFILES, AppIcon.BOOK, "${state.readingProfiles.size} 个方案 · 保存或切换朗读配置"),
        SettingsEntry(SettingsDetailPage.BACKGROUND_MUSIC, AppIcon.MUSIC, backgroundMusicSummary(state)),
    )
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        SettingsGroup("个性化") {
            SettingsEntryRow(AppIcon.GEAR, "外观", "${state.themeMode.label} · ${state.themeColor.label}") {
                onOpen(SettingsDetailPage.APPEARANCE)
            }
        }
        SettingsGroup("朗读") {
            reading.forEachIndexed { index, entry ->
                if (index > 0) SettingsRowDivider()
                SettingsEntryRow(entry.icon, entry.page.title, entry.subtitle) { onOpen(entry.page) }
            }
        }
        SettingsGroup("连接与声音") {
            SettingsEntryRow(AppIcon.GLOBE, "在线服务", "账号连接、音色与参数", onOpenServices)
            SettingsRowDivider()
            SettingsEntryRow(AppIcon.EXTERNAL, SettingsDetailPage.EXTERNAL_CALL.title, externalCallSummary(state)) {
                onOpen(SettingsDetailPage.EXTERNAL_CALL)
            }
            SettingsRowDivider()
            SettingsEntryRow(AppIcon.VOICE, SettingsDetailPage.INTEGRATION.title, integrationSummary(state)) {
                onOpen(SettingsDetailPage.INTEGRATION)
            }
        }
        SettingsGroup("数据与高级") {
            SettingsEntryRow(AppIcon.UPLOAD, SettingsDetailPage.DATA.title, "备份与还原 · 缓存 ${formatSize(state.cacheBytes)}") {
                onOpen(SettingsDetailPage.DATA)
            }
            SettingsRowDivider()
            SettingsEntryRow(AppIcon.WIFI, SettingsDetailPage.SYNTHESIS.title, synthesisSummary(state)) {
                onOpen(SettingsDetailPage.SYNTHESIS)
            }
        }
        SettingsGroup("关于") {
            SettingsEntryRow(AppIcon.INFO, SettingsDetailPage.ABOUT.title, aboutSummary(state)) {
                onOpen(SettingsDetailPage.ABOUT)
            }
        }
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.labelLarge, color = Muted)
        androidx.compose.material3.Surface(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) { Column(Modifier.fillMaxWidth(), content = content) }
    }
}

@Composable
private fun SettingsRowDivider() {
    androidx.compose.material3.HorizontalDivider(Modifier.padding(start = 54.dp), color = MaterialTheme.colorScheme.outlineVariant)
}
/** 外观与顶栏共用即时选择器。 */
@Composable
internal fun AppearanceSettings(state: MainUiState, viewModel: MainViewModel) {
    AppearanceSelector(state.themeMode, state.themeColor,
        viewModel::setThemeMode, viewModel::setThemeColor, viewModel::resetAppearance)
    Text(
        text = "切换立即生效，无需重启；主题设置会随备份一起迁移。",
        style = MaterialTheme.typography.labelSmall,
        color = Muted,
    )
}

private fun readingSummary(state: MainUiState): String {
    val voice = state.voices.firstOrNull { it.systemName == state.systemVoiceId }?.displayName
    return "标点过滤 " + (if (state.punctuationFilter) "开" else "关") +
        " · " + (voice ?: "跟随系统") +
        " · 静音 " + state.silenceBetweenSegmentsMs + " ms"
}

private fun synthesisSummary(state: MainUiState): String =
    "重试 " + state.maxRetryCount + " 次 · 超时 " + state.requestTimeoutSec + " 秒 · 单段 " + state.maxSegmentChars + " 字"

/** 背景音乐在界面上的真实状态：朗读开始时自动播放，停止朗读后停止。 */
private fun backgroundMusicStatus(state: MainUiState): String = when {
    !state.bgmEnabled -> "未启用：打开开关后，朗读时自动播放所选音乐。"
    state.bgmUri.isBlank() -> "未选择文件：请在下方选取一个音频文件。"
    state.isSpeaking -> "朗读中：背景音乐正在播放。"
    else -> "朗读开始时自动播放，停止朗读后停止。"
}

private fun backgroundMusicSummary(state: MainUiState): String = if (!state.bgmEnabled) {
    "已关闭 · 朗读时不会播放"
} else {
    "音量 " + state.bgmVolume + "%" +
        (if (state.bgmLoop) " · 循环" else "") +
        (if (state.bgmDuck) " · 朗读时压低" else "")
}

private fun externalCallSummary(state: MainUiState): String = when {
    !state.forwardEnabled -> "未启用 · 打开后会监听本机端口"
    state.forwardRunning -> "运行中 · " + state.forwardBind + ":" + state.forwardPort
    else -> "已启用但未运行 · 请检查端口占用或访问令牌"
}

private fun integrationSummary(state: MainUiState): String =
    (if (state.licenseConfigured) "许可证已配置" else "许可证未配置") + " · 系统语音设置"

private fun aboutSummary(state: MainUiState): String {
    val version = state.appVersion.trim().removePrefix("v").removePrefix("V")
    val prefix = if (version.isNotEmpty()) "当前 v$version" else "应用版本"
    return when {
        state.updateChecking -> "$prefix · 正在检查更新…"
        state.updateResult is UpdateCheckResult.UpdateAvailable ->
            "$prefix · 发现新版本 v${state.updateResult.release.version}"
        else -> "$prefix · 手动检查正式版更新"
    }
}

/** 关于与更新：仅在用户点击时检查 GitHub 正式版 Release，跳转浏览器下载。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AboutAndUpdateSettings(state: MainUiState, viewModel: MainViewModel) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val version = state.appVersion.trim().removePrefix("v").removePrefix("V")

    fun openReleaseUrl(url: String) {
        if (!AppUpdateChecker.isAllowedGitHubUrl(url)) {
            Toast.makeText(context, "链接来源不受信任，已阻止打开", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching { uriHandler.openUri(url) }.onFailure {
            Toast.makeText(context, "未找到可用浏览器，请复制链接后手动打开", Toast.LENGTH_SHORT).show()
        }
    }

    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "NovelTTS",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Ink,
                modifier = Modifier.weight(1f),
            )
            Badge(text = if (version.isNotEmpty()) "v$version" else "未知版本")
        }
        Text(
            text = "仅在手动点击时检查 GitHub 正式版（Release），不会后台自动联网，也不修改现有配置。",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = viewModel::checkAppUpdate,
                enabled = !state.updateChecking,
            ) {
                AppIconGlyph(
                    icon = AppIcon.REFRESH,
                    size = 18.dp,
                    modifier = Modifier.padding(end = 6.dp),
                )
                Text(if (state.updateChecking) "正在检查…" else "检查正式版更新")
            }
            OutlinedButton(onClick = { openReleaseUrl(AppUpdateChecker.RELEASES_PAGE_URL) }) {
                AppIconGlyph(
                    icon = AppIcon.EXTERNAL,
                    size = 18.dp,
                    modifier = Modifier.padding(end = 6.dp),
                )
                Text("打开发布页")
            }
        }
        if (state.updateCheckedAt.isNotEmpty()) {
            Text(
                text = "上次检查：${state.updateCheckedAt}",
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
            )
        }
    }

    when (val result = state.updateResult) {
        is UpdateCheckResult.UpdateAvailable -> {
            val release = result.release
            val asset = release.apkAsset
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "发现新版本 v${release.version}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Ink,
                        modifier = Modifier.weight(1f),
                    )
                    Badge(text = "正式版", highlight = true)
                }
                val meta = buildList {
                    if (release.publishedDate.isNotEmpty()) add("发布于 ${release.publishedDate}")
                    if (asset != null) {
                        val sizePart = if (asset.sizeBytes > 0L) "（${formatSize(asset.sizeBytes)}）" else ""
                        add("${asset.name}$sizePart")
                    }
                }.joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(text = meta, style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                Text(
                    text = release.notes.ifBlank { "该版本未填写更新说明。" },
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (asset != null) {
                        Button(onClick = { openReleaseUrl(asset.downloadUrl) }) {
                            AppIconGlyph(
                                icon = AppIcon.DOWNLOAD,
                                size = 18.dp,
                                modifier = Modifier.padding(end = 6.dp),
                            )
                            Text("浏览器下载 APK")
                        }
                        OutlinedButton(onClick = { openReleaseUrl(release.htmlUrl) }) {
                            Text("打开发布页")
                        }
                    } else {
                        Button(onClick = { openReleaseUrl(release.htmlUrl) }) {
                            AppIconGlyph(
                                icon = AppIcon.EXTERNAL,
                                size = 18.dp,
                                modifier = Modifier.padding(end = 6.dp),
                            )
                            Text("前往发布页下载")
                        }
                    }
                    val copyTarget = asset?.downloadUrl ?: release.htmlUrl
                    TextButton(onClick = {
                        copyToClipboard(context, "NovelTTS 更新链接", copyTarget, "已复制下载链接")
                    }) {
                        AppIconGlyph(
                            icon = AppIcon.COPY,
                            size = 18.dp,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Text("复制链接")
                    }
                }
                Text(
                    text = "覆盖安装需与当前应用签名一致；如更换安装包前需要保留数据，建议先在「备份与数据」导出备份。",
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                )
            }
        }

        is UpdateCheckResult.UpToDate -> {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = if (result.localAhead) "当前版本高于线上最新正式版" else "当前已是最新正式版",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Ink,
                        modifier = Modifier.weight(1f),
                    )
                    Badge(text = "v${result.latestRelease.version}")
                }
                val currentDisplay = version.ifEmpty { result.currentVersion.trim().removePrefix("v").removePrefix("V") }
                Text(
                    text = if (result.localAhead) {
                        "当前版本 v$currentDisplay，GitHub 最新正式版为 v${result.latestRelease.version}。"
                    } else {
                        "当前版本 v$currentDisplay 已与 GitHub 最新正式版一致。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
            }
        }

        is UpdateCheckResult.Failed -> {
            SectionCard {
                Text(
                    text = result.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = { openReleaseUrl(AppUpdateChecker.RELEASES_PAGE_URL) }) {
                        AppIconGlyph(
                            icon = AppIcon.EXTERNAL,
                            size = 18.dp,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Text("浏览器打开发布页")
                    }
                    TextButton(onClick = {
                        copyToClipboard(
                            context,
                            "NovelTTS 发布页链接",
                            AppUpdateChecker.RELEASES_PAGE_URL,
                            "已复制发布页链接",
                        )
                    }) {
                        AppIconGlyph(
                            icon = AppIcon.COPY,
                            size = 18.dp,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Text("复制发布页链接")
                    }
                }
            }
        }

        null -> Unit
    }
}

/** 一级列表的入口行：标题 / 副标题 / chevron。 */
@Composable
internal fun SettingsEntryRow(icon: AppIcon, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AppIconGlyph(icon = icon, size = 22.dp, tint = Muted)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text = title, color = Ink)
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                )
            }
        }
        AppIconGlyph(icon = AppIcon.CHEVRON_RIGHT, size = 18.dp, tint = Muted)
    }
}

/** 标题 + 开关，整行可切换；[enabled] 为 false 时灰显。 */
@Composable
internal fun ToggleSettingRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text = title, color = if (enabled) Ink else Muted)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (enabled) Muted else Muted.copy(alpha = 0.7f),
                )
            }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun SliderSettingRow(
    title: String,
    value: Int,
    range: IntRange,
    unit: String,
    onValueChange: (Int) -> Unit,
    subtitle: String? = null,
) = AppIntSliderRow(
    label = title,
    value = value,
    range = range,
    valueLabel = { "$it$unit" },
    onCommit = onValueChange,
    subtitle = subtitle,
    highlightValue = true,
)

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

/** 背景音乐：跟随朗读开始/结束播放，只在本应用内朗读时生效（系统 TTS 调用不播放）。 */
@Composable
internal fun BackgroundMusicSettings(state: MainUiState, viewModel: MainViewModel) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.setBgmUri(uri)
    }
    SectionTitle("背景音乐")
    SectionCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AppIconGlyph(icon = AppIcon.WARNING, size = 16.dp, tint = Accent)
            Text(
                text = "仅在本应用内朗读时播放，系统 TTS 调用不播放",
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
            color = Muted,
        )
    }
    SectionTitle("音源")
    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(text = "音乐文件", color = Ink)
                Text(
                    text = if (state.bgmUri.isBlank()) "未选择文件" else viewModel.bgmFileName(),
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                )
            }
            TextButton(onClick = { picker.launch(arrayOf("audio/*")) }) {
                Text(if (state.bgmUri.isBlank()) "选择文件" else "更换")
            }
        }
        if (state.bgmUri.isNotBlank()) {
            OutlinedButton(
                onClick = viewModel::clearBgmUri,
                modifier = Modifier.fillMaxWidth(),
            ) {
                AppIconGlyph(
                    icon = AppIcon.CLOSE,
                    size = 18.dp,
                    modifier = Modifier.padding(end = 6.dp),
                )
                Text("清除已选文件")
            }
        }
        Text(
            text = "通过系统文件选择器授权，重启后仍可读取同一文件。",
            style = MaterialTheme.typography.labelSmall,
            color = Muted,
        )
    }
    SectionTitle("播放")
    SectionCard {
        SliderSettingRow(
            title = "背景音乐音量",
            value = state.bgmVolume,
            range = SettingsStore.BGM_VOLUME_RANGE,
            unit = "%",
            onValueChange = viewModel::setBgmVolume,
        )
        ToggleSettingRow(
            title = "循环播放",
            checked = state.bgmLoop,
            onCheckedChange = viewModel::setBgmLoop,
        )
        ToggleSettingRow(
            title = "朗读时压低",
            checked = state.bgmDuck,
            onCheckedChange = viewModel::setBgmDuck,
            subtitle = "有语音播放时把背景音乐降到 35% 音量。",
        )
    }
}

/** Apply a complete configuration draft; retain it after a failed bind or commit. */
@Composable
internal fun ExternalCallSettings(state: MainUiState, viewModel: MainViewModel) {
    BackgroundNotificationPermission(showSetting = true)
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var enabled by androidx.compose.runtime.saveable.rememberSaveable(state.forwardEnabled) { mutableStateOf(state.forwardEnabled) }
    var portText by androidx.compose.runtime.saveable.rememberSaveable(state.forwardPort) { mutableStateOf(state.forwardPort.toString()) }
    var bind by androidx.compose.runtime.saveable.rememberSaveable(state.forwardBind) { mutableStateOf(state.forwardBind) }
    var token by androidx.compose.runtime.saveable.rememberSaveable(state.forwardToken) {
        mutableStateOf(state.forwardToken.ifBlank { java.util.UUID.randomUUID().toString() }) }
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
