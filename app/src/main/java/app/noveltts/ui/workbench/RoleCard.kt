package app.noveltts.ui.workbench

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.domain.BuiltInRole
import app.noveltts.domain.RolePlaybackSettings
import app.noveltts.ui.MainUiState
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.FluidMotion
import app.noveltts.ui.common.fluidPressScale
import app.noveltts.ui.common.networkLabel
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.LocalVisualPreferences
import app.noveltts.ui.theme.Muted
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** 倍率显示：一位小数能表示时用一位（1.2×），否则两位（1.25×）。 */
internal fun formatMultiplier(value: Float): String {
    val tenths = value * 10f
    val pattern = if (abs(tenths - tenths.roundToInt()) < 0.001f) "%.1f" else "%.2f"
    return String.format(Locale.ROOT, pattern, value) + "×"
}

internal fun formatVolumePercent(value: Float): String = "${(value * 100f).roundToInt()}%"

internal fun RolePlaybackSettings.adjustmentLabel(): String = buildList {
    if (volume == 0f) add("静音")
    if (rate != 1f) add("语速 ${formatMultiplier(rate)}")
    if (pitch != 1f) add("音调 ${formatMultiplier(pitch)}")
    if (volume != 0f && volume != 1f) add("音量 ${formatVolumePercent(volume)}")
}.joinToString(" · ")

/** 依据内容区宽度切换布局，分屏或大字时给音色与来源留出完整一行。 */
@Composable
internal fun WorkbenchRoles(state: MainUiState, onConfigure: (BuiltInRole) -> Unit) {
    val voices = state.voices
    val roles = state.builtInRoles
    val narrator = remember(voices, roles.narrator.voiceId) { voices.firstOrNull { it.systemName == roles.narrator.voiceId } }
    val dialogue = remember(voices, roles.dialogue.voiceId) { voices.firstOrNull { it.systemName == roles.dialogue.voiceId } }
    val reading = state.isSpeaking && !state.isPaused && !state.isPreview

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        val stacked = scale >= 1.3f || maxWidth < 316.dp * scale.coerceAtLeast(1f)
        @Composable
        fun Voices(modifier: Modifier) {
            RoleCard(
                name = "旁白",
                icon = AppIcon.BOOK,
                voice = narrator,
                settings = roles.narrator,
                speaking = reading && !state.playbackIsDialogue,
                stacked = stacked,
                modifier = modifier,
                onClick = { onConfigure(BuiltInRole.NARRATOR) },
            )
            RoleCard(
                name = "默认对话",
                icon = AppIcon.PERSON,
                voice = dialogue,
                settings = roles.dialogue,
                speaking = reading && state.playbackIsDialogue,
                stacked = stacked,
                modifier = modifier,
                onClick = { onConfigure(BuiltInRole.DIALOGUE) },
            )
        }
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Voices(Modifier.fillMaxWidth())
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Voices(Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}

@Composable
private fun RoleCard(
    name: String,
    icon: AppIcon,
    voice: VoiceDescriptor?,
    settings: RolePlaybackSettings,
    speaking: Boolean,
    stacked: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val adjustment = settings.adjustmentLabel()
    val status = when {
        voice == null && settings.voiceId.isBlank() -> "选择音色"
        voice == null -> "音色不可用"
        !voice.userEnabled -> "已隐藏"
        !voice.usable -> "暂不可用"
        else -> null
    }
    val surface by animateColorAsState(
        targetValue = if (speaking) colors.primaryContainer else colors.surface,
        animationSpec = FluidMotion.snappySpring(LocalVisualPreferences.current.reducedMotion),
        label = "roleSurface",
    )
    val ink = if (speaking) colors.onPrimaryContainer else Ink
    val secondary = if (speaking) colors.onPrimaryContainer else Muted
    val card = modifier
        .fluidPressScale(interaction, pressedScale = 0.985f)
        .clip(RoundedCornerShape(16.dp))
        .background(surface)
        .clickable(
            interactionSource = interaction,
            indication = androidx.compose.material3.ripple(),
            role = Role.Button,
            onClickLabel = "配置${name}音色",
            onClick = onClick,
        )
        .semantics { if (speaking) stateDescription = "正在朗读" }
        .padding(14.dp)

    @Composable
    fun Symbol() {
        Box(
            Modifier.size(if (stacked) 40.dp else 32.dp)
                .background(if (speaking) colors.primary else colors.primaryContainer, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            AppIconGlyph(icon, size = 20.dp, tint = if (speaking) colors.onPrimary else colors.onPrimaryContainer)
            if (speaking) {
                Box(Modifier.align(Alignment.TopEnd).size(7.dp).clip(CircleShape).background(colors.onPrimary))
            }
        }
    }

    @Composable
    fun Details() {
        Text(
            text = voice?.displayName ?: status.orEmpty(),
            style = MaterialTheme.typography.titleLarge,
            letterSpacing = 0.sp,
            color = when {
                voice != null -> ink
                settings.voiceId.isBlank() -> colors.primary
                else -> Accent
            },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (voice != null) {
            Text(
                text = listOfNotNull(status, voice.networkLabel, voice.packName).joinToString(" · "),
                color = if (status == null) secondary else Accent,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (adjustment.isNotEmpty()) {
            Text(
                text = adjustment,
                style = MaterialTheme.typography.labelSmall,
                color = if (settings.volume == 0f) Accent else secondary,
            )
        }
    }

    if (stacked) {
        Row(card, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Symbol()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, style = MaterialTheme.typography.titleMedium, color = ink)
                Details()
            }
            AppIconGlyph(AppIcon.CHEVRON_RIGHT, size = 18.dp, tint = secondary)
        }
    } else {
        Column(card, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Symbol()
                Text(name, style = MaterialTheme.typography.titleMedium, color = ink, modifier = Modifier.weight(1f))
                AppIconGlyph(AppIcon.CHEVRON_RIGHT, size = 16.dp, tint = secondary)
            }
            Spacer(Modifier.height(4.dp))
            Details()
        }
    }
}
