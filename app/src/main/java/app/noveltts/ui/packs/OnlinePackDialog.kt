package app.noveltts.ui.packs

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.noveltts.data.voicepack.*
import app.noveltts.engine.online.*
import kotlinx.coroutines.*

@Composable
internal fun OnlinePackDialog(pack: VoicePack, overrides: Map<String, VoiceOverride>,
    onChanged: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val browser = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val accounts = remember { OnlineAccounts(context) }
    val connection = pack.connection
    var secret by remember { mutableStateOf("") }
    var useKeys by remember { mutableStateOf(false) }
    var apiKey by remember { mutableStateOf("") }
    var secretKey by remember { mutableStateOf("") }
    var challenge by remember { mutableStateOf<DeviceAuthorization.Challenge?>(null) }
    var speakers by remember { mutableStateOf<List<Speaker>?>(null) }
    var selection by remember { mutableStateOf(setOf<String>()) }
    var query by remember { mutableStateOf("zh") }
    var tuned by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var catalogStamp by remember { mutableStateOf<String?>(null) }
    val diff = remember(pack, speakers) { speakers?.let { SpeakerDirectory.diff(pack, it) } }
    val matches = remember(diff, query) {
        diff?.added.orEmpty().filter { it.id.contains(query, true) || it.name.contains(query, true) || it.locale.contains(query, true) }
    }
    fun runTask(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = when (e) {
                is java.io.IOException -> "服务连接失败或授权已结束，请重试"
                else -> e.message?.take(140) ?: "操作失败"
            } } finally { busy = false }
        }
    }
    fun checkInstalled() {
        check(VoicePackStore(context).matchesRevision(pack.id, pack.contentRevision)) { "包已更新，请重新打开制包页" }
    }
    fun accountChanged() {
        secret = ""
        apiKey = ""
        secretKey = ""
        speakers = null
        selection = emptySet()
        challenge = null
        VoicePackEvents.notifyChanged(context)
        onChanged()
    }
    var exportBytes by remember { mutableStateOf<ByteArray?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val frozen = exportBytes
        exportBytes = null
        if (uri != null && frozen == null) message = "制包页已重建，请重新选择导出"
        if (uri != null && frozen != null) runTask {
            withContext(Dispatchers.IO) {
                requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(frozen) }
            }
            message = "新版 ZIP 已导出，可在语音包页导入并确认更新"
        }
    }

    fun exportDraft() = runTask {
        val bytes = withContext(Dispatchers.IO) {
                checkInstalled()
                if (speakers != null && connection != null && connection.auth != "none")
                    check(catalogStamp == accounts.stamp(pack.id, connection)) { "账号已变更，请重新获取目录" }
                val merged = SpeakerDirectory.merge(pack, speakers.orEmpty(), selection)
                val voices = if (!tuned) merged else merged.map { voice ->
                    val id = VoiceRegistry.systemName(pack.id, pack.engines.single().code, voice.code)
                    val v = overrides[id]
                    voice.copy(speed = v?.rate ?: voice.speed, pitch = v?.pitch ?: voice.pitch, volume = v?.volume ?: voice.volume,
                        style = when { v?.style == null -> voice.style; v.style.isEmpty() -> null
                            else -> v.style.takeIf { it in voice.styles } ?: voice.style })
                }
                val output = java.io.ByteArrayOutputStream()
                SpeakerDirectory.export(pack, voices, output)
                output.toByteArray()
        }
        exportBytes = bytes
        export.launch("${pack.id}-r${pack.version.toInt().toLong() + 1}.zip")
    }

    LaunchedEffect(challenge) {
        val prompt = challenge ?: return@LaunchedEffect
        val cfg = connection ?: return@LaunchedEffect
        try {
            val auth = DeviceAuthorization()
            var interval = prompt.intervalSeconds
            while (System.nanoTime() < prompt.expiresAtNanos) {
                delay(interval * 1000)
                if (System.nanoTime() >= prompt.expiresAtNanos) break
                val token = try { withContext(Dispatchers.IO) { auth.poll(cfg, prompt) } }
                catch (e: DeviceAuthorization.OAuthError) {
                    when (e.reason) {
                        "authorization_pending" -> continue
                        "slow_down" -> { interval += 5; continue }
                        else -> throw e
                    }
                }
                withContext(Dispatchers.IO) { checkInstalled(); accounts.saveLogin(pack.id, cfg, token) }
                accountChanged()
                message = "账号已连接，可刷新目录或试听"
                return@LaunchedEffect
            }
            message = "设备码已过期，请重新连接"
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { message = "授权未完成，请重新连接" }
        finally { if (challenge === prompt) challenge = null }
    }

    AlertDialog(onDismissRequest = onDismiss, title = { Text("在线服务与制包") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(connection?.origin ?: "Edge Read Aloud")
            if (connection != null && connection.auth != "none") {
                if (connection.auth == "device-code") {
                    val current = challenge
                    if (current == null) TextButton(enabled = !busy, onClick = { runTask {
                        challenge = withContext(Dispatchers.IO) { DeviceAuthorization().begin(connection) }
                    } }) { Text("通过浏览器登录") }
                    else {
                        Text("在服务方页面输入设备码  " + current.userCode)
                        TextButton(onClick = { runCatching { browser.openUri(current.verificationUri) }
                            .onFailure { message = "请在浏览器打开 " + current.verificationUri } }) { Text("打开验证页面") }
                        TextButton(onClick = { challenge = null }) { Text("取消登录") }
                    }
                } else {
                    if (connection.auth == "baidu-token") {
                        Text("使用已开通语音合成的百度智能云应用。令牌到期后可在此更换。")
                        TextButton(enabled = !busy, onClick = { useKeys = !useKeys; apiKey = ""; secretKey = ""; secret = "" }) {
                            Text(if (useKeys) "改用已有 Access Token" else "使用 API Key 和 Secret Key 获取令牌")
                        }
                    }
                    if (connection.auth == "baidu-token" && useKeys) {
                        OutlinedTextField(apiKey, { apiKey = it }, label = { Text("API Key") }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation())
                        OutlinedTextField(secretKey, { secretKey = it }, label = { Text("Secret Key") }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation())
                        TextButton(enabled = !busy && apiKey.isNotBlank() && secretKey.isNotBlank(), onClick = { runTask {
                            val stamp = withContext(Dispatchers.IO) { checkInstalled(); accounts.stamp(pack.id, connection) }
                            val token = try { BaiduSpeech.exchangeToken(apiKey.trim(), secretKey.trim()) }
                                catch (e: java.io.IOException) { message = e.message ?: "获取百度令牌失败"; return@runTask }
                            withContext(Dispatchers.IO) {
                                checkInstalled()
                                check(stamp == accounts.stamp(pack.id, connection)) { "账号已变更，请重试" }
                                accounts.save(pack.id, connection, token)
                            }
                            accountChanged()
                            message = "已保存百度访问令牌，可在包内测试音色"
                        } }) { Text("获取并保存令牌") }
                    } else {
                        OutlinedTextField(secret, { secret = it }, label = {
                            Text(when (connection.auth) { "azure-key" -> "Azure Speech 资源密钥"; "baidu-token" -> "百度 Access Token"; else -> "服务访问令牌" })
                        }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                        TextButton(enabled = !busy && secret.isNotBlank(), onClick = { runTask {
                            withContext(Dispatchers.IO) { checkInstalled(); accounts.save(pack.id, connection, secret.trim()) }
                            accountChanged()
                            message = "凭据已保存，获取目录或试听可验证权限"
                        } }) { Text("保存或更换凭据") }
                    }
                }
                TextButton(enabled = !busy, onClick = { runTask {
                    challenge = null
                    withContext(Dispatchers.IO) { accounts.save(pack.id, connection, null) }
                    accountChanged()
                    message = "已断开此包的账号"
                } }) { Text("断开账号") }
            }
            if (connection != null) TextButton(enabled = !busy, onClick = {
                OnlineVoiceAccess.clear(pack.id)
                VoicePackEvents.notifyChanged(context)
                onChanged()
                message = "已清除上次权限结果，可以重新试听"
            }) { Text("重新检查音色权限") }
            if (!pack.isOriginal && connection?.catalog != null) {
                TextButton(enabled = !busy && challenge == null, onClick = { runTask {
                    val (stamp, list) = withContext(Dispatchers.IO) {
                        val stamp = accounts.stamp(pack.id, connection)
                        val key = accounts.credential(pack.id, connection, stamp)
                        require(connection.auth == "none" || key != null) { "请先连接账号" }
                        val data = SpeakerDirectory.fetch(connection, key)
                        check(connection.auth == "none" || stamp == accounts.stamp(pack.id, connection)) { "账号已变更" }
                        stamp to data
                    }
                    speakers = list
                    catalogStamp = stamp
                    selection = emptySet()
                    message = ""
                } }) { Text(if (busy) "处理中…" else "获取音色目录") }
            }
            diff?.let { changes ->
                Text("新增 ${changes.added.size} · 资料变化 ${changes.changed.size} · 本次未返回 ${changes.absent.size}（保留）")
                OutlinedTextField(query, { query = it }, label = { Text("按名称、语言或 ID 筛选新增音色") }, singleLine = true)
                TextButton(onClick = { selection = selection + matches.map { it.id } }) { Text("选中匹配的 ${matches.size} 项") }
                TextButton(onClick = { selection = emptySet() }) { Text("清空选择（已选 ${selection.size}）") }
                matches.take(30).forEach { s -> Row {
                    Checkbox(s.id in selection, { selected -> selection = if (selected) selection + s.id else selection - s.id })
                    Text("${s.name} · ${s.locale}\n${s.id}")
                } }
                if (matches.size > 30) Text("列表显示前 30 项，可缩小筛选范围或批量选择全部匹配项")
            }
            if (!pack.isOriginal) {
                Row { Checkbox(tuned, { tuned = it }); Text("把已保存的音色倍率和风格写入新版包") }
                Text("导出新版本（v${pack.version.toInt().toLong() + 1}），保留现有音色 ID。")
            }
            if (message.isNotEmpty()) Text(message)
        }
    }, confirmButton = { if (!pack.isOriginal) TextButton(enabled = !busy && challenge == null, onClick = {
        exportDraft()
    }) { Text("导出新版 ZIP") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } })
}
