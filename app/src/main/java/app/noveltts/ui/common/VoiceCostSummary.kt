package app.noveltts.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalUriHandler
import app.noveltts.data.voicepack.VoiceCostInfo

@Composable
internal fun VoiceCostSummary(info: VoiceCostInfo) {
    var expanded by remember { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    TextButton(onClick = { expanded = true }) {
        Text(info.label + (info.checkedOn?.let { " · 核对 $it" } ?: ""), style = MaterialTheme.typography.labelSmall)
    }
    if (expanded) AlertDialog(onDismissRequest = { expanded = false }, title = { Text("费用与使用条件") }, text = {
        Column {
            Text(info.conditions)
            info.checkedOn?.let { Text("公开政策核对：$it · 非实时账号额度", style = MaterialTheme.typography.bodySmall) }
            info.reference?.let { url -> TextButton({ runCatching { uriHandler.openUri(url) } }) { Text("查看官方说明") } }
        }
    }, confirmButton = { TextButton({ expanded = false }) { Text("知道了") } })
}

internal val LocalManageSounds = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun ManageSoundsButton(source: String = "", beforeOpen: () -> Unit = {}) {
    val open = LocalManageSounds.current
    if (open != null) TextButton(onClick = { beforeOpen(); open(source) }) { Text("管理声音") }
}
