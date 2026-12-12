package app.noveltts.ui.settings

import androidx.compose.foundation.clickable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.noveltts.data.update.UpdateCheckResult
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.AppIntSliderRow
import app.noveltts.ui.common.formatSize
import app.noveltts.ui.theme.AppearanceSelector
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted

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

/** 背景音乐在界面上的真实状态：优先反映播放器真实播放/错误状态与权限缺失。 */
internal fun backgroundMusicStatus(state: MainUiState): String = when {
    state.bgmPlayback.lastError != null -> state.bgmPlayback.lastError
    state.bgmMissingPermissionUris.isNotEmpty() ->
        "有 ${state.bgmMissingPermissionUris.size} 首音乐缺少读取权限，请重新授权文件或文件夹。"
    !state.bgmEnabled && !state.bgmPlayback.isPreview -> "未启用：打开开关后，朗读时自动播放歌单中的音乐。"
    state.bgmTracks.isEmpty() -> "未添加音乐：请在下方选择音乐文件或文件夹。"
    state.bgmPlayback.isPlaying -> {
        val name = state.bgmPlayback.currentTrackName.ifBlank { "背景音乐" }
        val prefix = if (state.bgmPlayback.isPreview) "试听中" else "播放中"
        "$prefix：$name"
    }
    else -> "朗读开始时自动播放，停止朗读后停止。"
}

private fun backgroundMusicSummary(state: MainUiState): String = if (!state.bgmEnabled) {
    "已关闭 · 朗读时不会播放"
} else {
    "${state.bgmTracks.size} 首 · 音量 ${state.bgmVolume}% · ${state.bgmPlayMode.label}"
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

/** 一级列表的入口行：标题 / 副标题 / chevron。 */
@Composable
private fun SettingsEntryRow(icon: AppIcon, title: String, subtitle: String, onClick: () -> Unit) {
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
