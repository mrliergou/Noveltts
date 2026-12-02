package app.noveltts.ui.online

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.noveltts.data.online.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Only the visible editor owns the plaintext reference; none of this state is saveable. */
@Composable
internal fun SavedKeyControls(identity: SavedKeyIdentity, vm: OnlineServicesViewModel) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val gate = remember { SavedKeyReadGate() }
    var info by remember { mutableStateOf<SavedKeyInfo?>(null) }
    var revealed by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf(false) }
    var readJob by remember { mutableStateOf<Job?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var active by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    fun hide() {
        gate.invalidate()
        readJob?.cancel()
        readJob = null
        revealed = null
        reading = false
        message = ""
    }
    DisposableEffect(lifecycle, identity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) { active = true; refresh++ }
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) { active = false; hide() }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); hide() }
    }
    LaunchedEffect(identity, refresh, active) {
        if (active) {
            val ticket = gate.next()
            info = null
            val result = vm.savedKeyInfo(identity)
            if (gate.accepts(ticket) && vm.ownsSavedKey(identity)) info = result
        }
    }
    fun read(copy: Boolean) {
        val stamp = info?.stamp ?: return
        if (!active || !vm.ownsSavedKey(identity)) return
        val ticket = gate.next()
        reading = true
        message = ""
        readJob = scope.launch {
            val result = vm.readSavedKey(identity, stamp)
            if (!gate.accepts(ticket) || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !vm.ownsSavedKey(identity)) return@launch
            reading = false
            val value = result.value
            if (result.status != SavedKeyStatus.SAVED || value == null) {
                revealed = null
                info = SavedKeyInfo(result.status)
            } else if (copy) {
                val copied = runCatching {
                    val clip = ClipData.newPlainText("API Key", value)
                    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
                }.isSuccess
                message = if (copied) "已复制，可粘贴到自己的密码管理器。" else "复制失败，请重试。"
            } else revealed = value
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(info?.status?.message ?: "正在检查已保存 Key…", style = MaterialTheme.typography.bodySmall)
        if (info?.status == SavedKeyStatus.SAVED) {
            Text(revealed ?: "••••••••", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = active && !reading, onClick = { if (revealed != null) hide() else read(false) }) {
                    Text(if (revealed != null) "隐藏" else "显示已保存 Key")
                }
                TextButton(enabled = active && !reading, onClick = { read(true) }) { Text("复制已保存 Key") }
            }
        } else if (info != null) TextButton(enabled = active, onClick = { hide(); refresh++ }) { Text("重新检查") }
        if (reading) Text("正在读取…", style = MaterialTheme.typography.bodySmall)
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
    }
}
