package app.noveltts.ui.workbench

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noveltts.domain.BuiltInRole
import app.noveltts.domain.RolePlaybackSettings
import app.noveltts.engine.api.SynthesisParameters
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.AppModalBottomSheet
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.VoiceField
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private const val STEP = 0.05f
private val RATE_RANGE = 0.25f..4f
private val PITCH_RANGE = 0.25f..2f
private val VOLUME_RANGE = 0f..1f
private const val BUILT_IN_SHEET_HEIGHT = 0.7f

private fun snap(value: Float): Float = (value * 20f).roundToInt() / 20f

/**
 * 内置默认角色（旁白 / 默认对话）配置底部弹窗：音色 + 语速/音调/音量倍率。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RoleConfigSheet(
    role: BuiltInRole,
    state: MainUiState,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
) {
    val initial = remember {
        when (role) {
            BuiltInRole.NARRATOR -> state.builtInRoles.narrator
            BuiltInRole.DIALOGUE -> state.builtInRoles.dialogue
        }
    }
    val initialVoiceId = remember { initial.voiceId }
    var voiceId by rememberSaveable { mutableStateOf(initialVoiceId) }
    var rate by rememberSaveable { mutableStateOf(initial.rate) }
    var pitch by rememberSaveable { mutableStateOf(initial.pitch) }
    var volume by rememberSaveable { mutableStateOf(initial.volume) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmClose by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val dirty = voiceId != initialVoiceId || rate != initial.rate || pitch != initial.pitch || volume != initial.volume

    DisposableEffect(Unit) { onDispose { viewModel.stopPreview() } }

    val previewVoice = state.voices.firstOrNull { it.systemName == voiceId && it.usable }
    val previewing = previewVoice != null && state.previewVoiceId == previewVoice.systemName

    val save: () -> Unit = {
        saving = true
        error = null
        scope.launch {
            try {
                val failure = runCatching {
                    if (voiceId == initialVoiceId) viewModel.updateBuiltInMultipliers(role, rate, pitch, volume)
                    else viewModel.updateBuiltInRole(role, RolePlaybackSettings(voiceId, rate, pitch, volume))
                }.exceptionOrNull()?.let { it.message ?: "保存失败，请重试。" }
                if (failure == null) onDismiss() else error = failure
            } finally {
                saving = false
            }
        }
    }

    val requestDismiss: () -> Unit = { if (!saving) { if (dirty) confirmClose = true else onDismiss() } }
    val latestDirty by rememberUpdatedState(dirty)
    val confirmSheetChange = remember {
        { value: SheetValue ->
            when {
                value != SheetValue.Hidden -> true
                saving -> false
                latestDirty -> { confirmClose = true; false }
                else -> true
            }
        }
    }
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = confirmSheetChange,
    )
    AppModalBottomSheet(onDismissRequest = requestDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(BUILT_IN_SHEET_HEIGHT)
                .imePadding(),
        ) {
            Text(
                text = if (role == BuiltInRole.NARRATOR) "旁白设置" else "默认对话设置",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Ink,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                VoiceField(
                    label = "音色",
                    voiceId = voiceId,
                    voices = state.voices,
                    onSelect = { voiceId = it },
                    onPreview = { voice -> viewModel.previewVoice(voice, rate, pitch, volume) },
                    onStopPreview = viewModel::stopPreview,
                    previewVoiceId = state.previewVoiceId,
                    previewStatus = state.statusMessage,
                    previewError = state.previewError,
                )

                val effectiveRate = SynthesisParameters.rate(SynthesisParameters.globalRate(state.speed) * rate * (previewVoice?.defaultSpeed ?: 1f))
                val effectivePitch = SynthesisParameters.pitch(SynthesisParameters.globalPitch(state.pitch) * pitch * (previewVoice?.defaultPitch ?: 1f))
                val effectiveVolume = SynthesisParameters.volume(SynthesisParameters.globalVolume(state.volume) * volume * (previewVoice?.defaultVolume ?: 1f))
                Text(
                    "叠加后实际值：语速 ${formatMultiplier(effectiveRate)} · 音调 ${formatMultiplier(effectivePitch)} · 音量 ${formatVolumePercent(effectiveVolume)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                )
                MultiplierRow(
                    icon = AppIcon.SPEED,
                    label = "语速",
                    value = rate,
                    range = RATE_RANGE,
                    valueText = formatMultiplier(rate),
                    stateText = "语速 ${formatMultiplier(rate).removeSuffix("×")} 倍",
                    stepText = "0.05",
                    onChange = { rate = it },
                )
                MultiplierRow(
                    icon = AppIcon.TUNE,
                    label = "音调",
                    value = pitch,
                    range = PITCH_RANGE,
                    valueText = formatMultiplier(pitch),
                    stateText = "音调 ${formatMultiplier(pitch).removeSuffix("×")} 倍",
                    stepText = "0.05",
                    onChange = { pitch = it },
                )
                MultiplierRow(
                    icon = AppIcon.VOLUME,
                    label = "音量",
                    value = volume,
                    range = VOLUME_RANGE,
                    valueText = formatVolumePercent(volume),
                    stateText = "音量 ${formatVolumePercent(volume)}",
                    stepText = "5%",
                    onChange = { volume = it },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = { rate = 1f; pitch = 1f; volume = 1f },
                        enabled = rate != 1f || pitch != 1f || volume != 1f,
                    ) {
                        AppIconGlyph(AppIcon.REFRESH, size = 18.dp)
                        Spacer(Modifier.width(4.dp))
                        Text("恢复默认")
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = {
                            if (previewing) viewModel.stopPreview()
                            else previewVoice?.let { viewModel.previewVoice(it, rate, pitch, volume) }
                        },
                        enabled = previewVoice != null,
                    ) {
                        AppIconGlyph(if (previewing) AppIcon.STOP else AppIcon.PLAY, size = 18.dp)
                        Spacer(Modifier.width(4.dp))
                        Text(if (previewing) "停止试听" else "试听")
                    }
                }
                Text(
                    text = state.previewError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    minLines = 2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                error?.let { Text(text = it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Spacer(Modifier.heightIn(min = 4.dp))
            }
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = requestDismiss, enabled = !saving) { Text("取消") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = save, enabled = !saving) {
                    AppIconGlyph(AppIcon.CHECK, size = 18.dp)
                    Spacer(Modifier.width(4.dp))
                    Text(if (saving) "正在保存…" else "保存")
                }
            }
        }
    }

    if (confirmClose) {
        ConfirmDialog(
            title = "放弃修改？",
            message = "尚未保存的修改将丢失。",
            confirmLabel = "放弃",
            dangerous = true,
            onConfirm = { confirmClose = false; onDismiss() },
            onDismiss = { confirmClose = false },
        )
    }
}

@Composable
private fun MultiplierRow(
    icon: AppIcon,
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    stateText: String,
    stepText: String,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIconGlyph(icon, size = 18.dp, tint = Muted)
            Spacer(Modifier.width(6.dp))
            Text(label, fontWeight = FontWeight.SemiBold, color = Ink, modifier = Modifier.weight(1f))
            Text(text = valueText, style = MaterialTheme.typography.labelLarge, color = Ink)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepButton(
                symbol = "−",
                description = "${label}减少 $stepText",
                enabled = value > range.start,
                onClick = { onChange(snap(value - STEP).coerceIn(range)) },
            )
            Slider(
                value = value.coerceIn(range),
                onValueChange = { onChange(snap(it).coerceIn(range)) },
                valueRange = range,
                modifier = Modifier
                    .weight(1f)
                    .semantics { stateDescription = stateText },
            )
            StepButton(
                symbol = "+",
                description = "${label}增加 $stepText",
                enabled = value < range.endInclusive,
                onClick = { onChange(snap(value + STEP).coerceIn(range)) },
            )
        }
    }
}

@Composable
private fun StepButton(symbol: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(0.dp),
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .semantics { contentDescription = description },
    ) {
        Text(text = symbol, style = MaterialTheme.typography.titleLarge, modifier = Modifier.clearAndSetSemantics { })
    }
}
