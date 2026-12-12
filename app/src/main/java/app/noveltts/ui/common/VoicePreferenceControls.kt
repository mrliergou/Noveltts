package app.noveltts.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.domain.GenderHintMatch
import app.noveltts.domain.VoicePreference
import app.noveltts.domain.VoiceSelectionMode
import app.noveltts.ui.theme.Muted

val VoicePreference.label: String get() = when (this) {
    VoicePreference.UNSPECIFIED -> "未指定"
    VoicePreference.MALE -> "男声"
    VoicePreference.FEMALE -> "女声"
    VoicePreference.ANY -> "不限"
}

fun voiceGenderLabel(gender: Int): String = when (gender) {
    1 -> "男声"
    2 -> "女声"
    else -> "未标注"
}

fun effectiveVoicePreference(preference: VoicePreference, hint: GenderHintMatch?): VoicePreference =
    if (preference != VoicePreference.UNSPECIFIED) preference else hint?.preference ?: VoicePreference.UNSPECIFIED

fun voicePreferenceLabel(preference: VoicePreference, hint: GenderHintMatch?): String = when {
    preference != VoicePreference.UNSPECIFIED -> "配音偏好：${preference.label} · 手动"
    hint != null -> "配音偏好：${hint.preference.label} · 规则建议"
    else -> "配音偏好：未指定"
}

fun voiceBindingText(id: String, voices: List<VoiceDescriptor>): String {
    if (id.isBlank()) return "暂未分配"
    val voice = voices.firstOrNull { it.systemName == id }
        ?: return "$id · 未标注 · 不可用"
    val stateSuffix = when {
        voice.usable -> ""
        !voice.userEnabled -> " · 已隐藏"
        else -> " · 不可用"
    }
    return "${voice.displayName} · ${voiceGenderLabel(voice.gender)}$stateSuffix"
}

fun roleVoiceSummary(ids: List<String>, mode: VoiceSelectionMode, voices: List<VoiceDescriptor>): String {
    val actual = ids.filter(String::isNotBlank)
    if (mode != VoiceSelectionMode.ROUND_ROBIN || actual.size <= 1) return voiceBindingText(actual.firstOrNull().orEmpty(), voices)
    val byId = voices.associateBy { it.systemName }
    val genders = actual.groupingBy { voiceGenderLabel(byId[it]?.gender ?: -1) }.eachCount()
    val hiddenCount = actual.count { byId[it]?.userEnabled == false }
    val hiddenSuffix = if (hiddenCount > 0) "（含 $hiddenCount 个已隐藏）" else ""
    return "轮转 ${actual.size} 个声音 · " + genders.entries.joinToString(" / ") { "${it.key} ${it.value}" } + hiddenSuffix
}

fun voicePreferenceStatus(
    preference: VoicePreference,
    ids: List<String>,
    voices: List<VoiceDescriptor>,
    includeNormal: Boolean = true,
): String? {
    val actual = ids.filter(String::isNotBlank)
    if (actual.isEmpty()) return if (includeNormal) "暂未分配声音" else null
    val selected = actual.map { id -> voices.firstOrNull { it.systemName == id } }
    if (selected.any { it?.usable != true }) return "原声音暂不可用，绑定仍保留"
    val gender = preference.gender ?: return if (!includeNormal) null else when (preference) {
        VoicePreference.ANY -> "不限男女"
        else -> "偏好未指定，仍可正常配音"
    }
    if (selected.any { it!!.gender in 1..2 && it.gender != gender })
        return if (actual.size == 1) "与配音偏好不同" else "部分声音与配音偏好不同"
    if (selected.any { it!!.gender !in 1..2 }) return "声音分类未标注，暂无法判断是否符合偏好"
    return if (includeNormal) "符合配音偏好" else null
}

@Composable
fun VoicePreferenceControls(
    preference: VoicePreference,
    onChange: (VoicePreference) -> Unit,
    enabled: Boolean = true,
    hint: GenderHintMatch? = null,
) {
    val effective = effectiveVoicePreference(preference, hint)
    val title = voicePreferenceLabel(preference, hint)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (preference != VoicePreference.UNSPECIFIED) TextButton(
                onClick = { onChange(VoicePreference.UNSPECIFIED) }, enabled = enabled,
            ) { Text(if (hint != null) "恢复规则建议" else "清除偏好") }
        }
        FilterChipRow(
            options = listOf(VoicePreference.MALE, VoicePreference.FEMALE, VoicePreference.ANY).map { it to it.label },
            selected = effective, onSelect = onChange, enabled = enabled,
        )
        when {
            preference != VoicePreference.UNSPECIFIED && hint != null ->
                Text("已采用手动偏好，规则（${hint.detail}）不会覆盖。", style = MaterialTheme.typography.bodySmall, color = Muted)
            preference == VoicePreference.UNSPECIFIED && hint != null ->
                Text("依据：${hint.detail}；点击上方选项可设为手动偏好。", style = MaterialTheme.typography.bodySmall, color = Muted)
            preference == VoicePreference.UNSPECIFIED ->
                Text("暂无规则提示，仍可正常分配声音。", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

@Composable
fun VoiceBindingSummary(
    title: String,
    ids: List<String>,
    voices: List<VoiceDescriptor>,
    preference: VoicePreference,
    mode: VoiceSelectionMode = VoiceSelectionMode.FIXED,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = Muted)
        Text(roleVoiceSummary(ids, mode, voices), style = MaterialTheme.typography.bodyMedium)
        val active = if (mode == VoiceSelectionMode.ROUND_ROBIN) ids else ids.take(1)
        voicePreferenceStatus(preference, active, voices)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}
