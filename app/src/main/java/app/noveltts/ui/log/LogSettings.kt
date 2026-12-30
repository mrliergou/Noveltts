package app.noveltts.ui.log

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.LogVerbosity
import app.noveltts.engine.MIB
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import java.util.Locale

internal fun LogVerbosity.settingsSummary(capacity: Int): String = when (this) {
    LogVerbosity.OFF -> "已关闭记录 · 可查看和导出历史"
    else -> "${label}记录 · 上限 $capacity MiB"
}

internal fun LogVerbosity.recordingHint(): String = when (this) {
    LogVerbosity.OFF -> "已停止记录。历史日志仍保留，可查看、复制和导出。"
    LogVerbosity.BASIC -> "只记录新的警告和错误。之前的详细日志仍可查看。"
    LogVerbosity.VERBOSE -> "记录所有级别，适合排查停声等问题。高频调试和信息日志会限流。"
}

internal fun LogVerbosity.storageHint(capacity: Int): String? {
    if (this == LogVerbosity.OFF) return null
    val usage = when (capacity) {
        2 -> "适合日常排查"
        8 -> "适合连续听书排查"
        else -> "适合整夜复测"
    }
    return "$usage。存满后自动删除最早的日志文件，不影响朗读。"
}

internal fun requiresLogTrimConfirmation(current: Int, target: Int, usedBytes: Long): Boolean =
    target < current && usedBytes > target * MIB

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LogSettingsSection(
    verbosity: LogVerbosity,
    capacity: Int,
    onVerbosityChange: (LogVerbosity) -> Unit,
    onCapacityChange: (Int) -> Unit,
) {
    InsetGroupedSection(title = "记录设置", contentPadding = PaddingValues(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("记录模式", style = MaterialTheme.typography.titleSmall, color = Ink)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LogVerbosity.entries.forEach { mode ->
                    FilterChip(
                        selected = mode == verbosity,
                        onClick = { onVerbosityChange(mode) },
                        label = { Text(mode.label) },
                    )
                }
            }
            Text(verbosity.recordingHint(), style = MaterialTheme.typography.bodySmall, color = Muted)
            val hint = verbosity.storageHint(capacity)
            if (hint != null) {
                val usedBytes by DiagnosticsLog.diskBytes.collectAsStateWithLifecycle()
                var confirmLimit by remember(capacity) { mutableStateOf<Int?>(null) }
                InsetDivider(startIndent = 0.dp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("日志存储上限", style = MaterialTheme.typography.titleSmall, color = Ink)
                    if (DiagnosticsLog.isStoreAttached()) {
                        Text(
                            String.format(Locale.getDefault(), "已存日志 %.2f / %d MiB", usedBytes.toDouble() / MIB, capacity),
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DiagnosticsLog.diskOptionsMiB.forEach { limit ->
                        FilterChip(
                            selected = limit == capacity,
                            onClick = {
                                if (requiresLogTrimConfirmation(capacity, limit, usedBytes)) confirmLimit = limit
                                else if (limit != capacity) onCapacityChange(limit)
                            },
                            label = { Text("$limit MiB") },
                        )
                    }
                }
                Text(hint, style = MaterialTheme.typography.bodySmall, color = Muted)
                confirmLimit?.let { limit ->
                    ConfirmDialog(
                        title = "将日志存储上限缩小到 $limit MiB？",
                        message = "已存日志超过新上限，将立即删除最早的日志文件。需要保留时请先导出。",
                        confirmLabel = "缩小容量",
                        dangerous = true,
                        onConfirm = { confirmLimit = null; onCapacityChange(limit) },
                        onDismiss = { confirmLimit = null },
                    )
                }
            }
        }
    }
}
