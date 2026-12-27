package app.noveltts.ui.log

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noveltts.data.settings.SettingsStore
import app.noveltts.engine.LogCursor
import app.noveltts.engine.LogHistory
import app.noveltts.engine.LogPageResult
import app.noveltts.engine.LogVerbosity
import app.noveltts.engine.MIB
import app.noveltts.engine.api.SynthesisError
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.Level
import app.noveltts.engine.LogEntry
import app.noveltts.engine.hideLegacyAttributionDetail
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.Badge
import app.noveltts.ui.common.EmptyState
import app.noveltts.ui.common.FilterChipRow
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.WideContentContainer
import app.noveltts.ui.common.copyToClipboard
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import app.noveltts.ui.theme.Teal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 日志级别的中文名，页面与事件条共用。 */
internal fun Level.label(): String = when (this) {
    Level.DEBUG -> "调试"
    Level.INFO -> "信息"
    Level.WARN -> "警告"
    Level.ERROR -> "错误"
}

/** 日志类别的中文名，页面与事件条共用。 */
internal fun Category.label(): String = when (this) {
    Category.ENGINE -> "引擎"
    Category.PACK -> "语音包"
    Category.PIPELINE -> "流水线"
    Category.SPEECH -> "合成"
    Category.UI -> "界面"
    Category.STORAGE -> "存储"
}

/** 级别色标：与 Ink / Muted / Accent 主题一致，错误用配色表的 error，深浅主题都可读。 */
@Composable
internal fun Level.color(): Color = when (this) {
    Level.DEBUG -> Muted
    Level.INFO -> Teal
    Level.WARN -> Accent
    Level.ERROR -> MaterialTheme.colorScheme.error
}

/** 级别图标：与级别文字同时出现，只做辅助识别。 */
internal fun Level.icon(): AppIcon = when (this) {
    Level.DEBUG -> AppIcon.INFO
    Level.INFO -> AppIcon.INFO
    Level.WARN -> AppIcon.WARNING
    Level.ERROR -> AppIcon.ERROR
}

private enum class LevelFilter {
    ALL,
    WARN,
    ERROR,
}

/** 把日志列表序列化成纯文本，供剪贴板与文件导出共用。 */
internal fun Appendable.writeLogs(entries: Sequence<LogEntry>): Int {
    val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())
    appendLine("NovelTTS 诊断日志 · 最新在前")
    appendLine("导出时间 ${timeFormat.format(Date())}")
    var count = 0
    entries.forEach { raw ->
        val entry = raw.hideLegacyAttributionDetail()
        append(timeFormat.format(Date(entry.timeMillis)))
        append(" [").append(entry.level.label()).append("] [").append(entry.category.label()).append("] ")
        append(entry.message)
        if (!entry.detail.isNullOrBlank()) append(" — ").append(entry.detail)
        appendLine()
        count++
    }
    appendLine("共 $count 条")
    return count
}

private data class LogFilter(val level: LevelFilter, val category: Category?) {
    fun accepts(entry: LogEntry): Boolean = (category == null || entry.category == category) && when (level) {
        LevelFilter.ALL -> true
        LevelFilter.WARN -> entry.level >= Level.WARN
        LevelFilter.ERROR -> entry.level == Level.ERROR
    }
}

private fun eventDisplayName(event: String): String? = when (event) {
    "edge-resume-start" -> "Edge 续传开始"
    "edge-resume-success" -> "Edge 续传成功"
    "edge-resume-fail" -> "Edge 续传失败"
    "edge-resume-cache-skip" -> "Edge 续传跳过缓存"
    "playback-service-start" -> "播放服务启动"
    "playback-warm-schedule" -> "播放服务进入保温"
    "playback-warm-reuse" -> "播放服务保温复用"
    "playback-warm-expire" -> "播放服务保温到期"
    "playback-restart-pending" -> "播放服务等待重启"
    "playback-stop-requested" -> "播放服务请求停止"
    "playback-stop-release-locks" -> "播放服务停止并释放锁"
    "forward-guard-service-create" -> "转发保活服务已创建"
    "forward-guard-dispatch" -> "保活定时请求已投递"
    "forward-guard-scheduled" -> "保活定时任务排入结果"
    "forward-guard-timeout" -> "保活定时任务开始执行"
    "forward-guard-cancelled" -> "保活定时任务已取消"
    "forward-guard-renewed" -> "保活活跃窗口已续期"
    "forward-guard-screen-on" -> "亮屏时保活状态"
    "forward-guard-start-call" -> "静音轨开始启动"
    "forward-guard-start-return" -> "静音轨启动调用返回"
    "forward-guard-stop-call" -> "静音轨开始停止"
    "forward-guard-stop-return" -> "静音轨停止调用返回"
    "forward-guard-destroy-start" -> "转发保活服务开始销毁"
    "forward-guard-destroy-finish" -> "转发保活服务销毁清理完成"
    else -> null
}

/** 保留原始日志与导出，界面上展示已有的音频来源、等待阶段与耗时。 */
internal fun LogEntry.displayMessage(): String {
    if (category == Category.SPEECH && message.endsWith(" 已输出")) {
        val source = when (detail?.substringBefore(" · ")) {
            "缓存" -> "NovelTTS 缓存"
            "合成" -> "合成"
            else -> null
        }
        if (source != null) return "$message · $source"
    }
    val stage = message.substringBefore(" · limit=")
    val event = stage.substringAfterLast(" · ")
    eventDisplayName(event)?.let { label ->
        val elapsed = detail?.substringAfter("elapsed=", "")?.substringBefore("ms")?.toLongOrNull()
        val prefix = stage.removeSuffix(event).removeSuffix(" · ").removeSuffix(" · null")
        val text = if (prefix.isBlank()) label else "$prefix · $label"
        return text + (elapsed?.let { " · 耗时 $it ms" } ?: "")
    }
    if (category != Category.ENGINE) return message
    if (message == "edge-close") return "Edge 连接关闭"
    val label = when (event) {
        "system-first-delivery" -> "首次向系统交付音频"
        "system-first-speech" -> "首次向系统交付正文语音"
        "pcm-progress" -> "语音数据写入统计"
        "edge-connection" -> "Edge 连接信息"
        "connected" -> "连接已建立"
        "first-compressed-frame" -> "收到首个压缩音频帧"
        "first-pcm" -> "生成首块可播放音频"
        "edge-first-frame-timeout" -> {
            val limit = message.substringAfter(" · limit=", "").removeSuffix("ms").toLongOrNull()
            "Edge 等待首帧超时" + (limit?.let { " · 上限 $it ms" } ?: "")
        }
        "mimo-error-${SynthesisError.CANCELLED}", "mimo-cancelled" -> "MiMo 合成已取消"
        "online-cancelled" -> "在线合成已取消"
        else -> return message
    }
    val elapsed = detail?.substringAfter("elapsed=", "")?.substringBefore("ms")?.toLongOrNull()
    val prefix = stage.substringBeforeLast(" · ").removeSuffix(" · null")
    return "$prefix · $label" + (elapsed?.let { " · 耗时 $it ms" } ?: "")
}

/**
 * 诊断日志推送页（归属 SettingsDetailPage.LOGS，复用应用外壳统一顶栏返回与悬浮迷你播控）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LogPage() {
    val entries by DiagnosticsLog.entriesFlow.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    var levelFilter by remember { mutableStateOf(LevelFilter.ALL) }
    var categoryFilter by remember { mutableStateOf<Category?>(null) }
    var categoryMenuOpen by remember { mutableStateOf(false) }
    var expandedKeys by remember { mutableStateOf(emptySet<String>()) }
    var statusLine by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val settings = remember(context) { SettingsStore(context) }
    val listState = rememberLazyListState()
    val usedBytes by DiagnosticsLog.diskBytes.collectAsStateWithLifecycle()
    var capacity by remember { mutableStateOf(settings.logDiskMiB) }
    var verbosity by remember { mutableStateOf(LogVerbosity.fromStorage(settings.logVerbosity)) }
    var showSettings by remember { mutableStateOf(false) }
    var confirmLimit by remember { mutableStateOf<Int?>(null) }
    var browsing by remember { mutableStateOf(false) }
    fun applyLimit(limit: Int) {
        settings.logDiskMiB = limit
        DiagnosticsLog.setDiskLimitMiB(limit)
        capacity = limit
        browsing = false
        confirmLimit = null
    }
    confirmLimit?.let { limit ->
        app.noveltts.ui.common.ConfirmDialog(
            title = "将日志容量缩小到 $limit MiB？",
            message = "现有日志超过新上限，将立即删除最早的日志文件。需要保留时请先导出。",
            confirmLabel = "缩小容量",
            dangerous = true,
            onConfirm = { applyLimit(limit) },
            onDismiss = { confirmLimit = null },
        )
    }
    val filter = LogFilter(levelFilter, categoryFilter)
    var history by remember(browsing) { mutableStateOf<LogHistory?>(null) }
    var cursors by remember(browsing, filter) { mutableStateOf(listOf(LogCursor())) }
    var page by remember(browsing, filter, cursors) { mutableStateOf<LogPageResult?>(null) }
    val loading = browsing && page == null
    LaunchedEffect(browsing, filter, cursors) {
        expandedKeys = emptySet()
        listState.scrollToItem(0)
        if (!browsing) return@LaunchedEffect
        val previous = history
        val cursor = cursors.last()
        val result = withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            runCatching {
                val snapshot = previous ?: DiagnosticsLog.history()
                snapshot to snapshot.page(cursor) { job.ensureActive(); filter.accepts(it) }
            }
        }
        result.onSuccess { (snapshot, loaded) -> history = snapshot; page = loaded }
            .onFailure { browsing = false; statusLine = "读取失败：${it.message}" }
    }
    if (confirmClear) app.noveltts.ui.common.ConfirmDialog(
        title = "清空诊断日志？",
        message = "将清空内存日志和本机日志文件。",
        confirmLabel = "清空",
        dangerous = true,
        onConfirm = {
            confirmClear = false
            browsing = false
            DiagnosticsLog.clear()
            statusLine = "已清空日志"
        },
        onDismiss = { confirmClear = false },
    )
    val timeFormat = remember { SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.getDefault()) }
    val scope = rememberCoroutineScope()
    var pendingExport by remember { mutableStateOf<Sequence<LogEntry>?>(null) }
    var exporting by remember { mutableStateOf(false) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val selection = pendingExport
        pendingExport = null
        if (uri != null && selection != null) scope.launch {
            exporting = true
            try {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val output = context.contentResolver.openOutputStream(uri, "wt") ?: error("无法打开保存位置")
                        val job = currentCoroutineContext()
                        output.bufferedWriter().use { writer ->
                            writer.writeLogs(selection.onEach { job.ensureActive() })
                        }
                    }
                }
                statusLine = result.fold({ "已保存 $it 条诊断日志" }, { "导出失败：${it.message}" })
            } finally {
                exporting = false
            }
        }
    }

    val filtered = if (browsing) page?.entries.orEmpty() else remember(entries, filter) {
        entries.asReversed().filter(filter::accepts)
    }

    val copyLogsToClipboard = {
        val copied = copyToClipboard(
            context = context,
            label = "NovelTTS 诊断日志",
            text = buildString { writeLogs(filtered.asSequence()) },
            toastMessage = "已复制 ${filtered.size} 条日志",
        )
        statusLine = if (copied) "已复制 ${filtered.size} 条日志到剪贴板" else "当前设备不支持剪贴板"
    }

    val exportToFile = {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.getDefault()).format(Date())
        pendingExport = history?.entries()?.filter(filter::accepts) ?: filtered.asSequence()
        runCatching { exportLauncher.launch("noveltts-diagnostics-$stamp.txt") }.onFailure { error ->
            pendingExport = null
            statusLine = "无法打开文件选择器：${error.message ?: "设备不支持"}"
        }
    }

    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "controls") {
                InsetGroupedSection(
                    title = if (browsing) "历史 · 第 ${cursors.size} 页 · ${filtered.size} 条" else "实时 · ${filtered.size}/${entries.size} 条",
                    footnote = when {
                        !DiagnosticsLog.isStoreAttached() -> "存储不可用，仅显示实时日志。"
                        browsing -> "按保存时的顺序倒序显示，每页 500 条。导出包含所有符合筛选的历史记录。"
                        verbosity == LogVerbosity.OFF -> "已停止记录，可切换到磁盘历史查看旧日志。"
                        else -> "最新在前。实时页最多显示 ${verbosity.maxMemoryEntries} 条，历史可查更早记录。高频调试和信息日志会限流。"
                    },
                    contentPadding = PaddingValues(14.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(onClick = { showSettings = !showSettings }) {
                            Text(String.format(
                                Locale.getDefault(), "%s · 磁盘 %.2f / %d MiB · %s",
                                verbosity.label, usedBytes.toDouble() / MIB, capacity,
                                if (showSettings) "收起" else "记录设置",
                            ))
                        }
                        if (showSettings) {
                            Text(
                                text = when (verbosity) {
                                    LogVerbosity.OFF -> "已停止记录，仍可查看历史"
                                    LogVerbosity.BASIC -> "基础模式仅记录警告和错误"
                                    LogVerbosity.VERBOSE -> "详细模式记录全部级别，适合排查停声"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                            FilterChipRow(
                                options = LogVerbosity.entries.map { it to it.label },
                                selected = verbosity,
                                onSelect = { selected ->
                                    verbosity = selected
                                    settings.logVerbosity = selected.name
                                    DiagnosticsLog.setVerbosity(selected)
                                    statusLine = "已切换为「${selected.label}」日志模式"
                                },
                            )
                            if (verbosity == LogVerbosity.VERBOSE) {
                                Text(
                                    text = "磁盘容量 · 超限自动删除最早的日志文件",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Muted,
                                )
                                FilterChipRow(
                                    options = DiagnosticsLog.diskOptionsMiB.map { it to "$it MiB" },
                                    selected = capacity,
                                    onSelect = { limit ->
                                        if (limit * MIB < usedBytes) confirmLimit = limit else applyLimit(limit)
                                    },
                                )
                            }
                            InsetDivider(startIndent = 0.dp)
                        }
                        FilterChipRow(
                            options = listOf(false to "实时", true to "磁盘历史"),
                            selected = browsing,
                            onSelect = { browsing = it; statusLine = null },
                        )
                        FilterChipRow(
                            options = listOf(
                                LevelFilter.ALL to "全部",
                                LevelFilter.WARN to "警告",
                                LevelFilter.ERROR to "错误",
                            ),
                            selected = levelFilter,
                            onSelect = { levelFilter = it },
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box {
                                OutlinedButton(
                                    onClick = { categoryMenuOpen = true },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    AppIconGlyph(icon = AppIcon.FILTER, size = 16.dp, modifier = Modifier.padding(end = 6.dp))
                                    Text(text = "类别：${categoryFilter?.label() ?: "全部"}")
                                }
                                DropdownMenu(expanded = categoryMenuOpen, onDismissRequest = { categoryMenuOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text("全部类别") },
                                        onClick = { categoryFilter = null; categoryMenuOpen = false },
                                    )
                                    Category.values().forEach { category ->
                                        DropdownMenuItem(
                                            text = { Text(category.label()) },
                                            onClick = { categoryFilter = category; categoryMenuOpen = false },
                                        )
                                    }
                                }
                            }
                            OutlinedButton(
                                onClick = { confirmClear = true },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                AppIconGlyph(icon = AppIcon.DELETE, size = 16.dp, modifier = Modifier.padding(end = 6.dp))
                                Text("清空")
                            }
                            OutlinedButton(
                                onClick = copyLogsToClipboard,
                                enabled = filtered.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                AppIconGlyph(icon = AppIcon.COPY, size = 16.dp, modifier = Modifier.padding(end = 6.dp))
                                Text(if (browsing) "复制本页" else "复制")
                            }
                            OutlinedButton(
                                onClick = { exportToFile() },
                                enabled = !exporting && pendingExport == null && filtered.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                AppIconGlyph(icon = AppIcon.DOWNLOAD, size = 16.dp, modifier = Modifier.padding(end = 6.dp))
                                Text(if (exporting) "正在保存…" else if (browsing) "导出全部筛选结果…" else "导出实时…")
                            }
                        }
                        if (browsing && !loading) {
                            PageButtons(cursors, page?.next) { cursors = it }
                        }
                        if (statusLine != null) {
                            Text(
                                text = statusLine.orEmpty(),
                                style = MaterialTheme.typography.labelSmall,
                                color = Teal,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (loading) {
                item { Text("正在读取历史日志…", color = Muted) }
            } else if (filtered.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        message = if (!browsing && entries.isEmpty()) {
                            "暂无实时日志，可切换到磁盘历史。"
                        } else {
                            "当前筛选下没有日志。"
                        },
                        actionLabel = if (levelFilter != LevelFilter.ALL || categoryFilter != null) "清除筛选" else null,
                        onAction = if (levelFilter != LevelFilter.ALL || categoryFilter != null) {
                            {
                                levelFilter = LevelFilter.ALL
                                categoryFilter = null
                            }
                        } else {
                            null
                        },
                    )
                }
            } else {
                itemsIndexed(
                    items = filtered,
                    key = { index, entry -> "${entry.timeMillis}|${entry.level.ordinal}|${entry.category.ordinal}|${entry.message.hashCode()}|$index" },
                ) { pos, entry ->
                    val key = "${entry.timeMillis}|${entry.level.ordinal}|${entry.category.ordinal}|${entry.message}|${entry.detail.orEmpty()}"
                    LogRow(
                        entry = entry,
                        timeFormat = timeFormat,
                        expanded = key in expandedKeys,
                        showDivider = pos < filtered.lastIndex,
                        onToggle = {
                            expandedKeys = if (key in expandedKeys) expandedKeys - key else expandedKeys + key
                        },
                    )
                }
                if (browsing) item { PageButtons(cursors, page?.next) { cursors = it } }
            }
        }
    }
}

@Composable
private fun PageButtons(cursors: List<LogCursor>, next: LogCursor?, onChange: (List<LogCursor>) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { onChange(cursors.dropLast(1)) }, enabled = cursors.size > 1) { Text("较新") }
        Text("第 ${cursors.size} 页", style = MaterialTheme.typography.labelMedium)
        OutlinedButton(onClick = { next?.let { onChange(cursors + it) } }, enabled = next != null) { Text("更早") }
    }
}

@Composable
private fun LogRow(
    entry: LogEntry,
    timeFormat: SimpleDateFormat,
    expanded: Boolean,
    showDivider: Boolean,
    onToggle: () -> Unit,
) {
    val hasDetail = !entry.detail.isNullOrBlank()
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (hasDetail) Modifier.clickable(onClick = onToggle) else Modifier)
                .padding(horizontal = 4.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            AppIconGlyph(
                icon = entry.level.icon(),
                modifier = Modifier.padding(top = 2.dp),
                tint = entry.level.color(),
                size = 16.dp,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = timeFormat.format(Date(entry.timeMillis)),
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                    fontFamily = FontFamily.Monospace,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = entry.level.label(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = entry.level.color(),
                    )
                    Badge(text = entry.category.label())
                }
                Text(
                    text = entry.displayMessage(),
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink,
                )
                AnimatedVisibility(visible = expanded && hasDetail) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.padding(top = 4.dp).fillMaxWidth(),
                    ) {
                        Text(
                            text = entry.detail.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
            }
            if (hasDetail) {
                Text(
                    text = if (expanded) "收起" else "详情",
                    style = MaterialTheme.typography.labelSmall,
                    color = Accent,
                )
            }
        }
        if (showDivider) InsetDivider(startIndent = 24.dp)
    }
}
