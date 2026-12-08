package app.noveltts.ui.packs

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.noveltts.data.voicepack.*
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.FilterChipRow
import app.noveltts.ui.common.voiceGenderLabel
import kotlinx.coroutines.launch

@Composable
internal fun VoiceOverrideEditor(voice: VoiceDescriptor, original: VoiceOverride?, viewModel: MainViewModel, onDismiss: () -> Unit) {
    var alias by rememberSaveable(voice.systemName) { mutableStateOf(original?.alias.orEmpty()) }
    var favorite by rememberSaveable(voice.systemName) { mutableStateOf(original?.favorite ?: false) }
    var enabled by rememberSaveable(voice.systemName) { mutableStateOf(original?.enabled ?: true) }
    var rate by rememberSaveable(voice.systemName) { mutableStateOf(original?.rate?.toString().orEmpty()) }
    var pitch by rememberSaveable(voice.systemName) { mutableStateOf(original?.pitch?.toString().orEmpty()) }
    var volume by rememberSaveable(voice.systemName) { mutableStateOf(original?.volume?.toString().orEmpty()) }
    val base = viewModel.uiState.value.packs.firstOrNull { it.id == voice.packId }?.voices?.firstOrNull {
        it.code == voice.voiceCode && it.engineCode == voice.engineCode
    }
    var gender by rememberSaveable(voice.systemName) { mutableStateOf(original?.gender) }
    var style by rememberSaveable(voice.systemName) { mutableStateOf(original?.style) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = { if (!saving) onDismiss() }, title = { Text("音色配置") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(voice.displayName)
            Text("声音分类", style = MaterialTheme.typography.titleSmall)
            FilterChipRow(listOf(1 to "男声", 2 to "女声", -1 to "未标注"),
                (gender ?: base?.gender)?.takeIf { it == 1 || it == 2 } ?: -1, { gender = it }, enabled = !saving)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("来源：${voiceGenderLabel(base?.gender ?: -1)}", style = MaterialTheme.typography.bodySmall)
                if (gender != null) TextButton(onClick = { gender = null }, enabled = !saving) { Text("恢复来源标签") }
            }
            voice.connection?.let { cfg ->
                val prosody = cfg.auth == "azure-key" || cfg.auth == "baidu-token"
                val rateMode = if (prosody || "{rate}" in cfg.fields.values) "服务支持" else "本地无变调处理"
                val pitchMode = if (prosody || "{pitch}" in cfg.fields.values) "可调" else "保持原声"
                Text("语速可调（$rateMode）· 音调$pitchMode · 音量可调")
            }
            Text("留空继承包默认值。倍率还会叠加角色和全局参数，最终范围：语速 0.25–4，音调 0.25–2，音量 0–1。配置对下一份计划或继续朗读生效。", style = MaterialTheme.typography.bodySmall)
            if (voice.styles.isNotEmpty()) {
                var menu by remember { mutableStateOf(false) }
                Box {
                    TextButton(onClick = { menu = true }) { Text("风格 · " + (style?.ifEmpty { "常规" } ?: "继承")) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        (listOf(null, "") + voice.styles).forEach { s ->
                            DropdownMenuItem(text = { Text(s?.ifEmpty { "常规" } ?: "继承") }, onClick = { style = s; menu = false })
                        }
                    }
                }
            }
            OutlinedTextField(alias, { alias = it.take(120) }, label = { Text("别名") }, singleLine = true)
            Row { Checkbox(favorite, { favorite = it }); Text("收藏") }
            Row { Checkbox(enabled, { enabled = it }); Text("启用（停用保留角色引用）") }
            OutlinedTextField(rate, { rate = it }, label = { Text("默认语速（继承 ${voice.defaultSpeed}）") }, singleLine = true)
            OutlinedTextField(pitch, { pitch = it }, label = { Text("默认音调（有效上限 2）") }, singleLine = true)
            OutlinedTextField(volume, { volume = it }, label = { Text("默认音量（0–1）") }, singleLine = true)
            if (voice.usable) TextButton(onClick = {
                fun value(input: String, fallback: Float, limits: ClosedFloatingPointRange<Float>) =
                    (if (input.isBlank()) fallback else input.toFloatOrNull())?.takeIf { it in limits }
                val speed = value(rate, base?.speed ?: voice.defaultSpeed, 0.25f..4f)
                val tone = value(pitch, base?.pitch ?: voice.defaultPitch, 0.25f..2f)
                val gain = value(volume, base?.volume ?: voice.defaultVolume, 0f..1f)
                if (speed == null || tone == null || gain == null) error = "请先输入有效倍率"
                else viewModel.previewVoice(voice.copy(defaultSpeed = speed, defaultPitch = tone, defaultVolume = gain,
                    style = if (style == null) base?.style else style?.takeIf { it in voice.styles }))
            }) { Text("试听当前参数") }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        TextButton(enabled = !saving, onClick = {
            fun parse(value: String): Float? = if (value.isBlank()) null else requireNotNull(value.toFloatOrNull()) { "请输入有效倍率，或留空继承" }
            val draft = runCatching { VoiceOverride(alias.trim().ifEmpty { null }, favorite, enabled, parse(rate), parse(pitch), parse(volume), style, gender).also { it.validate() } }
            draft.onFailure { error = it.message }.onSuccess { value ->
                saving = true
                scope.launch {
                    viewModel.saveVoiceOverride(voice.systemName, value, original).fold(
                        onSuccess = { onDismiss() }, onFailure = { error = it.message })
                    saving = false
                }
            }
        }) { Text(if (saving) "保存中…" else "保存") }
    }, dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text("取消") } })
}
