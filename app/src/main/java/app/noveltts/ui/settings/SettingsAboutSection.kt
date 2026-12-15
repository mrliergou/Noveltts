package app.noveltts.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.noveltts.data.update.AppUpdateChecker
import app.noveltts.data.update.UpdateCheckResult
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.Badge
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.copyToClipboard
import app.noveltts.ui.common.formatSize
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted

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

    InsetGroupedSection(title = "应用版本", contentPadding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
    }

    when (val result = state.updateResult) {
        is UpdateCheckResult.UpdateAvailable -> {
            val release = result.release
            val asset = release.apkAsset
            InsetGroupedSection(title = "检查结果", contentPadding = PaddingValues(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                    text = "覆盖安装需与当前应用签名一致；如更换安装包前需要保留数据，建议先在「备份与缓存」导出备份。",
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                )
                }
            }
        }

        is UpdateCheckResult.UpToDate -> {
            InsetGroupedSection(title = "检查结果", contentPadding = PaddingValues(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
        }

        is UpdateCheckResult.Failed -> {
            InsetGroupedSection(title = "检查结果", contentPadding = PaddingValues(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
        }

        null -> Unit
    }
}
