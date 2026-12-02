package app.noveltts.ui.packs

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.noveltts.data.voicepack.OnlineVoiceAccess
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.engine.PackVoiceCheck
import app.noveltts.engine.VoiceCheckResult
import app.noveltts.ui.common.FilterChipRow
import kotlinx.coroutines.*

@Composable
internal fun PackVoiceCheckDialog(voices: List<VoiceDescriptor>,
    check: suspend (VoiceDescriptor) -> VoiceCheckResult, onDismiss: () -> Unit) {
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
    val retry = eligible.filter { it.systemName !in checkedOk && (it.systemName in failures ||
        it.onlineStatus == 403 || it.onlineStatus == OnlineVoiceAccess.PROBE_FAILED) }

    fun start(targets: List<VoiceDescriptor>) {
        val gap = seconds ?: return
        if (job != null || targets.isEmpty()) return
        attempted = 0; passed = 0; failed = 0; total = targets.size
        job = scope.launch {
            try {
                PackVoiceCheck.run(targets, gap * 1000L, check, onStart = { message = "正在测试 " + it.displayName },
                    onResult = { voice, result ->
                        attempted++
                        if (result.passed) { passed++; failures.remove(voice.systemName); checkedOk[voice.systemName] = true }
                        else if (!result.pause) { failed++; checkedOk.remove(voice.systemName); failures[voice.systemName] = voice.displayName + " · " + result.message }
                        message = (if (result.pause) "已暂停 · " else "") + voice.displayName + " · " + result.message
                    })
            } catch (e: CancellationException) {
                message = "已停止，已完成的音色结果保留"
                throw e
            } catch (e: Exception) { message = "测试已暂停，请重新打开语音包后重试" }
            finally { job = null }
        }
    }

    AlertDialog(onDismissRequest = onDismiss, title = { Text("阅读前测试音色") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("当前筛选中有 ${eligible.size} 个可测试的在线音色。每个音色实际合成一句固定短文，可能消耗服务额度。")
            if (voices.any { it.requiresAccount && it.accountStamp == null })
                Text("需要账号的音色请先在包卡连接服务。")
            if (job == null) {
                FilterChipRow(options = listOf("1" to "1 秒", "3" to "3 秒", "10" to "10 秒"),
                    selected = interval, onSelect = { interval = it })
                OutlinedTextField(interval, { if (it.length <= 3 && it.all(Char::isDigit)) interval = it },
                    label = { Text("测试间隔（1–120 秒）") }, isError = seconds == null, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
            } else Text("$seconds 秒 · 逐个请求")
            if (total > 0) Text("已测 $attempted / $total · 可用 $passed · 本次不可用 $failed")
            if (message.isNotEmpty()) Text(message)
            failures.values.take(8).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (failures.size > 8) Text("全部测试结果可在包内音色列表查看")
            if (job == null && seconds != null && retry.isNotEmpty()) TextButton(onClick = { start(retry) }) { Text("复测失败音色（${retry.size}）") }
        }
    }, confirmButton = {
        if (job != null) TextButton(onClick = { job?.cancel() }) { Text("停止测试") }
        else Button(enabled = seconds != null && eligible.isNotEmpty(), onClick = { start(eligible) }) { Text("开始测试") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } })
}
