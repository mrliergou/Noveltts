package app.noveltts.ui.packs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.noveltts.data.voicepack.OnlineVoiceAccess
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.engine.PackVoiceCheck
import app.noveltts.engine.VoiceCheckResult
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.FilterChipRow
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.WideContentContainer
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 跨来源在线音色批量/单项测试推送页（由顶栏统一返回，页面内不重复绘制标题栏）。
 */
@Composable
internal fun VoiceCheckPanel(
    voices: List<VoiceDescriptor>,
    check: suspend (VoiceDescriptor) -> VoiceCheckResult,
    onFinish: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var interval by rememberSaveable { mutableStateOf("3") }
    val seconds = interval.toIntOrNull()?.takeIf { it in 1..120 }
    var job by remember { mutableStateOf<Job?>(null) }
    var attempted by remember { mutableIntStateOf(0) }
    var passed by remember { mutableIntStateOf(0) }
    var failed by remember { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("") }
    val failures = remember { mutableStateMapOf<String, String>() }
    val eligible = voices.filter(PackVoiceCheck::eligible)
    val checkedOk = remember { mutableStateMapOf<String, Boolean>() }
    val retry = eligible.filter {
        it.systemName !in checkedOk && (
            it.systemName in failures ||
                it.onlineStatus == 403 ||
                it.onlineStatus == OnlineVoiceAccess.PROBE_FAILED
            )
    }

    DisposableEffect(Unit) {
        onDispose {
            job?.cancel()
            if (attempted > 0) onFinish()
        }
    }

    fun start(targets: List<VoiceDescriptor>) {
        val gap = seconds ?: return
        if (job != null || targets.isEmpty()) return
        attempted = 0
        passed = 0
        failed = 0
        total = targets.size
        job = scope.launch {
            try {
                PackVoiceCheck.run(
                    targets,
                    gap * 1000L,
                    check,
                    onStart = { message = "正在测试 ${it.displayName}…" },
                    onResult = { voice, result ->
                        attempted++
                        if (result.passed) {
                            passed++
                            failures.remove(voice.systemName)
                            checkedOk[voice.systemName] = true
                        } else if (!result.pause) {
                            failed++
                            checkedOk.remove(voice.systemName)
                            failures[voice.systemName] = "${voice.displayName} · ${result.message}"
                        }
                        message = (if (result.pause) "已暂停 · " else "") + "${voice.displayName} · ${result.message}"
                    },
                )
            } catch (e: CancellationException) {
                message = "已停止，已完成的音色结果已保留"
                throw e
            } catch (_: Exception) {
                message = "测试已暂停，请重新打开后重试"
            } finally {
                job = null
                onFinish()
            }
        }
    }

    var pending by remember { mutableStateOf<List<VoiceDescriptor>?>(null) }
    pending?.let { targets ->
        ConfirmDialog(
            title = "测试 ${targets.size} 个音色？",
            message = "每个音色会实际合成一句短文，可能产生费用。停止后已发送的请求仍可能计费。",
            confirmLabel = "开始测试",
            dangerous = false,
            onConfirm = { pending = null; start(targets) },
            onDismiss = { pending = null },
        )
    }

    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            InsetGroupedSection(
                title = "测试范围与频率",
                footnote = "逐个发送短句试听以检测音色可用性；需要账号的来源请先配置有效凭据。",
                contentPadding = PaddingValues(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "当前范围共 ${eligible.size} 个可测试的在线音色",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Ink,
                    )
                    if (voices.any { it.requiresAccount && it.accountStamp == null }) {
                        Text(
                            text = "部分音色尚未配置服务凭据，将自动跳过。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                    if (job == null) {
                        FilterChipRow(
                            options = listOf("1" to "1 秒", "3" to "3 秒", "10" to "10 秒"),
                            selected = interval,
                            onSelect = { interval = it },
                        )
                        OutlinedTextField(
                            value = interval,
                            onValueChange = { if (it.length <= 3 && it.all(Char::isDigit)) interval = it },
                            label = { Text("测试间隔（1–120 秒）") },
                            isError = seconds == null,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text("按 $seconds 秒间隔逐个请求中…", style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (job == null) {
                            Button(
                                enabled = seconds != null && eligible.isNotEmpty(),
                                onClick = { pending = eligible },
                            ) {
                                Text("测试当前范围（${eligible.size}）")
                            }
                            if (seconds != null && retry.isNotEmpty()) {
                                OutlinedButton(onClick = { pending = retry }) {
                                    Text("复测失败（${retry.size}）")
                                }
                            }
                        } else {
                            OutlinedButton(onClick = { job?.cancel() }) {
                                Text("停止测试")
                            }
                        }
                    }
                }
            }

            if (total > 0 || message.isNotEmpty()) {
                InsetGroupedSection(title = "执行结果", contentPadding = PaddingValues(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (job != null && total > 0) {
                            LinearProgressIndicator(
                                progress = { (attempted.toFloat() / total).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (total > 0) {
                            Text(
                                text = "已测 $attempted / $total · 可用 $passed · 不可用 $failed",
                                style = MaterialTheme.typography.labelLarge,
                                color = Ink,
                            )
                        }
                        if (message.isNotEmpty()) {
                            Text(text = message, style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                    }
                }
            }

            if (failures.isNotEmpty()) {
                InsetGroupedSection(title = "本次未通过（${failures.size}）") {
                    val items = failures.values.toList()
                    items.forEachIndexed { index, detail ->
                        if (index > 0) InsetDivider(startIndent = 16.dp)
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        }
    }
}
