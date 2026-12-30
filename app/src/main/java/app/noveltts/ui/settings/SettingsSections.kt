package app.noveltts.ui.settings

import app.noveltts.audio.IndependentBgm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.noveltts.data.update.UpdateCheckResult
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AmbienceIndicator
import app.noveltts.ui.common.AmbienceStatusGlyph
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIntSliderRow
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.InsetListRow
import app.noveltts.ui.common.LocalTabReselectTick
import app.noveltts.ui.common.RuntimeIconState
import app.noveltts.ui.common.StatefulLeadingIcon
import app.noveltts.ui.common.WideContentContainer
import app.noveltts.ui.common.formatSize
import app.noveltts.ui.common.resolveForwardIconState
import app.noveltts.ui.log.settingsSummary
import app.noveltts.ui.theme.AppearanceSelector
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted

/** 一级设置页：5 组 InsetGroupedSection，无重复的「在线服务」入口，并收拢原抽屉的诊断日志。 */
@Composable
internal fun SettingsIndexPage(state: MainUiState, onOpen: (SettingsDetailPage) -> Unit) {
    val scrollState = rememberScrollState()
    val reselectTick = LocalTabReselectTick.current
    LaunchedEffect(reselectTick) {
        if (reselectTick > 0) scrollState.animateScrollTo(0)
    }

    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            val ambienceIndicator = AmbienceIndicator.resolve(
                chapterSfxEnabled = state.chapterSfxEnabled,
                bgmEnabled = state.bgmEnabled || state.bgmPlayback.independent.active,
                bgmTrackCount = state.bgmTracks.size,
                bgmMissingPermissionCount = state.bgmMissingPermissionUris.size,
                bgmLastError = state.bgmPlayback.lastError,
            )
            InsetGroupedSection(title = "朗读与听感") {
                InsetListRow(
                    leadingContent = {
                        AmbienceStatusGlyph(
                            indicator = ambienceIndicator,
                            size = 20.dp,
                            showContainerHalo = true,
                        )
                    },
                    title = SettingsDetailPage.BACKGROUND_MUSIC.title,
                    subtitle = ambienceSummary(state),
                    onClick = { onOpen(SettingsDetailPage.BACKGROUND_MUSIC) },
                )
                InsetDivider(startIndent = 52.dp)
                InsetListRow(
                    leadingIcon = AppIcon.VOICE,
                    title = SettingsDetailPage.READING.title,
                    subtitle = readingSummary(state),
                    onClick = { onOpen(SettingsDetailPage.READING) },
                )
                InsetDivider(startIndent = 52.dp)
                InsetListRow(
                    leadingIcon = AppIcon.BOOK,
                    title = SettingsDetailPage.PROFILES.title,
                    subtitle = "${state.readingProfiles.size} 个方案 · 朗读参数与音色",
                    onClick = { onOpen(SettingsDetailPage.PROFILES) },
                )
            }

            InsetGroupedSection(title = "外观") {
                val pureBlackSuffix = if (state.pureBlackDark) " · 纯黑" else ""
                InsetListRow(
                    leadingIcon = AppIcon.GEAR,
                    title = SettingsDetailPage.APPEARANCE.title,
                    subtitle = "${state.themeMode.label} · ${state.themeColor.label}$pureBlackSuffix",
                    onClick = { onOpen(SettingsDetailPage.APPEARANCE) },
                )
            }

            InsetGroupedSection(title = "接入其他应用") {
                InsetListRow(
                    leadingIcon = AppIcon.EXTERNAL,
                    title = SettingsDetailPage.INTEGRATION.title,
                    subtitle = integrationSummary(state),
                    onClick = { onOpen(SettingsDetailPage.INTEGRATION) },
                )
                InsetDivider(startIndent = 52.dp)
                val forwardIconState = resolveForwardIconState(
                    enabled = state.forwardEnabled,
                    running = state.forwardRunning,
                    applying = state.forwardApplying,
                    error = state.forwardError,
                )
                InsetListRow(
                    leadingContent = {
                        StatefulLeadingIcon(
                            icon = AppIcon.GLOBE,
                            state = forwardIconState,
                        )
                    },
                    title = SettingsDetailPage.EXTERNAL_CALL.title,
                    subtitle = externalCallSummary(state),
                    onClick = { onOpen(SettingsDetailPage.EXTERNAL_CALL) },
                )
            }

            InsetGroupedSection(title = "合成与维护") {
                InsetListRow(
                    leadingIcon = AppIcon.WIFI,
                    title = SettingsDetailPage.SYNTHESIS.title,
                    subtitle = synthesisSummary(state),
                    onClick = { onOpen(SettingsDetailPage.SYNTHESIS) },
                )
                InsetDivider(startIndent = 52.dp)
                InsetListRow(
                    leadingIcon = AppIcon.UPLOAD,
                    title = SettingsDetailPage.DATA.title,
                    subtitle = "配置备份 · 最近文本 · 缓存 ${formatSize(state.cacheBytes)}",
                    onClick = { onOpen(SettingsDetailPage.DATA) },
                )
                InsetDivider(startIndent = 52.dp)
                InsetListRow(
                    leadingIcon = AppIcon.TERMINAL,
                    title = SettingsDetailPage.LOGS.title,
                    subtitle = state.logVerbosity.settingsSummary(state.logDiskMiB),
                    onClick = { onOpen(SettingsDetailPage.LOGS) },
                )
            }

            InsetGroupedSection(title = "关于") {
                val hasUpdate = state.updateResult is UpdateCheckResult.UpdateAvailable
                InsetListRow(
                    leadingContent = {
                        StatefulLeadingIcon(
                            icon = AppIcon.INFO,
                            state = if (hasUpdate) RuntimeIconState.ACTIVE else RuntimeIconState.OFF,
                        )
                    },
                    title = SettingsDetailPage.ABOUT.title,
                    subtitle = aboutSummary(state),
                    onClick = { onOpen(SettingsDetailPage.ABOUT) },
                )
            }
        }
    }
}

/** 外观与顶栏共用即时选择器。 */
@Composable
internal fun AppearanceSettings(state: MainUiState, viewModel: MainViewModel) {
    AppearanceSelector(
        themeMode = state.themeMode,
        themeColor = state.themeColor,
        pureBlackDark = state.pureBlackDark,
        onThemeMode = viewModel::setThemeMode,
        onThemeColor = viewModel::setThemeColor,
        onPureBlackDark = viewModel::setPureBlackDark,
        onReset = viewModel::resetAppearance,
    )
    Text(
        text = "切换立即生效，无需重启；主题设置会随备份一起迁移。",
        style = MaterialTheme.typography.labelSmall,
        color = Muted,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

private val MainUiState.currentTrackMuted: Boolean
    get() = bgmPlayback.isPlaying && bgmTracks.any { it.id == bgmPlayback.currentTrackId && it.volumePercent == 0 }

internal fun ambienceSummary(state: MainUiState): String {
    val music = when {
        state.bgmPlayback.lastError != null || state.bgmMissingPermissionUris.isNotEmpty() -> "背景音乐待检查"
        state.bgmVolume == 0 && (state.bgmEnabled || state.bgmPlayback.isPreview || state.bgmPlayback.independent.active) -> "歌单已静音"
        state.currentTrackMuted -> "当前曲目已静音"
        state.bgmPlayback.independent == IndependentBgm.PAUSED -> "音乐已暂停"
        state.bgmPlayback.independent.active -> if (state.bgmPlayback.isPlaying) "音乐独立播放中" else "音乐准备中"
        state.bgmPlayback.isPreview -> "背景音乐试听中"
        !state.bgmEnabled -> "背景音乐已关"
        state.bgmTracks.isEmpty() -> "歌单为空"
        else -> "背景音乐 ${state.bgmVolume}%"
    }
    val chapter = when {
        !state.chapterSfxEnabled -> "切章音效已关"
        state.chapterSfxVolume == 0 -> "切章已静音"
        else -> "切章 ${state.chapterSfxVolume}%"
    }
    return "$music · $chapter"
}

private fun readingSummary(state: MainUiState): String =
    "段间停顿 ${state.silenceBetweenSegmentsMs} 毫秒 · " +
        if (state.unattributedPolicy == app.noveltts.domain.UnattributedPolicy.INHERIT) "沿用上一位说话人" else "未署名用默认对话"

private fun synthesisSummary(state: MainUiState): String =
    "重试 " + state.maxRetryCount + " 次 · 超时 " + state.requestTimeoutSec + " 秒 · 单段 " + state.maxSegmentChars + " 字"

/** 背景音乐在界面上的真实状态：优先反映播放器真实播放/错误状态与权限缺失。 */
internal fun backgroundMusicStatus(state: MainUiState): String = when {
    state.bgmPlayback.lastError != null -> state.bgmPlayback.lastError
    state.bgmMissingPermissionUris.isNotEmpty() ->
        "有 ${state.bgmMissingPermissionUris.size} 首音乐缺少读取权限，请重新授权文件或文件夹。"
    state.bgmTracks.isEmpty() -> "歌单为空 · 首次添加后自动开启伴播"
    state.bgmVolume == 0 -> "歌单已静音"
    state.currentTrackMuted -> "单曲已静音 · ${state.bgmPlayback.currentTrackName}"
    state.bgmPlayback.independent == IndependentBgm.PAUSED -> "已暂停 · ${state.bgmPlayback.currentTrackName}"
    state.bgmPlayback.independent.active && !state.bgmPlayback.isPlaying -> "正在准备音乐…"
    state.bgmPlayback.isPlaying -> {
        val name = state.bgmPlayback.currentTrackName.ifBlank { "背景音乐" }
        val prefix = when {
            state.bgmPlayback.independent.active -> "独立播放中"
            state.bgmPlayback.isPreview -> "试听中"
            else -> "伴播中"
        }
        "$prefix · $name"
    }
    !state.bgmEnabled -> "自动伴播已关 · 歌单可单独试听"
    state.bgmPlayback.currentTrackName.isNotBlank() -> "待播放 · ${state.bgmPlayback.currentTrackName}"
    else -> "等待朗读 · ${state.bgmPlayMode.label}"
}

internal fun trackGainLabel(percent: Int): String = when (percent) {
    0 -> "静音"
    50 -> "减半"
    100 -> "跟随歌单"
    else -> "${percent / 100.0}×"
}

internal fun trackMixSummary(global: Int, track: Int): String {
    if (global == 0) return "歌单已静音"
    if (track == 0) return "此曲已静音"
    val gain = app.noveltts.audio.bgmEffectiveVolume(global, track)
    val db = java.lang.String.format(java.util.Locale.ROOT, "%.1f", 20 * kotlin.math.log10(gain.toDouble()))
    return "歌单 $global% · 单曲 ${trackGainLabel(track)} · 增益 $db dB"
}

private fun externalCallSummary(state: MainUiState): String = when {
    state.forwardApplying -> "正在应用…"
    state.forwardRunning -> "运行中 · " + state.forwardBind + ":" + state.forwardPort
    state.forwardError != null -> state.forwardError
    !state.forwardEnabled -> "「阅读」导入 · 本机转发已关"
    else -> "服务未运行 · 检查端口与访问令牌"
}

private fun integrationSummary(state: MainUiState): String =
    "Android 首选引擎 · " + if (state.licenseConfigured) "全局许可已配置" else "微软离线许可"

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
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) Ink else Muted)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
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
