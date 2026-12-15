package app.noveltts.ui.workbench

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noveltts.ui.PreviewSegment
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.FluidMotion
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.fluidPressScale
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.LocalVisualPreferences
import app.noveltts.ui.theme.Muted

/**
 * 书页式连续分段流：去卡片套盒，直接铺在纸墨画布上；
 * 仅当前播放段呈现轻主题底晕与左侧 3 dp 细竖线指示，右侧保留独立 48×48 dp 试听热区。
 */
@Composable
fun PreviewRow(
    segment: PreviewSegment,
    index: Int,
    isPlaying: Boolean,
    onPreview: () -> Unit,
    isPreviewing: Boolean = isPlaying,
    isPausedCurrent: Boolean = false,
    showDivider: Boolean = true,
) {
    val prefs = LocalVisualPreferences.current
    val colors = MaterialTheme.colorScheme
    val speaker = segment.roleName ?: if (segment.isDialogue) "对话" else "旁白"
    val hasRole = segment.roleName != null
    val highlighted = isPlaying || isPausedCurrent
    val spoken = listOf(
        "第 ${index + 1} 段",
        if (isPausedCurrent) "已暂停" else if (isPlaying) "播放中" else "",
        speaker,
        (if (segment.uncertain) "不确定，" else "") + segment.explanation,
        segment.text,
    ).filter { it.isNotBlank() }.joinToString("，")

    val colorSpec = FluidMotion.snappySpring<Color>(prefs.reducedMotion)
    val bg by animateColorAsState(
        targetValue = when {
            isPlaying -> colors.primary.copy(alpha = 0.09f)
            isPausedCurrent -> colors.surfaceVariant.copy(alpha = 0.50f)
            else -> Color.Transparent
        },
        animationSpec = colorSpec,
        label = "previewRowBg",
    )
    val barColor by animateColorAsState(
        targetValue = when {
            isPlaying -> colors.primary
            isPausedCurrent -> Muted.copy(alpha = 0.65f)
            else -> Color.Transparent
        },
        animationSpec = colorSpec,
        label = "previewRowBar",
    )
    val previewInteraction = remember { MutableInteractionSource() }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .clip(RoundedCornerShape(12.dp))
                .background(bg)
                .padding(vertical = 8.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.Top,
        ) {
            // 当前播放段左侧 3 dp 竖线指示（播报中主题色、已暂停柔和灰）；非当前段保持对齐不跳位。
            Box(
                modifier = Modifier
                    .padding(top = 4.dp, bottom = 4.dp, end = 8.dp)
                    .width(3.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(barColor),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) { contentDescription = spoken },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "${index + 1}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isPlaying) colors.primary else Muted,
                    )
                    Text(
                        text = speaker,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (hasRole || isPlaying) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (hasRole) colors.primary else Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .then(
                                if (hasRole) {
                                    Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(colors.primary.copy(alpha = 0.10f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                } else {
                                    Modifier
                                },
                            ),
                    )
                    Text(
                        text = segment.voiceName,
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = segment.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink,
                )
                if (segment.explanation.isNotBlank() || segment.uncertain) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (segment.uncertain) {
                            AppIconGlyph(AppIcon.INFO, size = 13.dp, tint = Accent)
                            Spacer(Modifier.width(4.dp))
                            Text(text = "不确定 · ", style = MaterialTheme.typography.labelSmall, color = Accent)
                        }
                        Text(
                            text = segment.explanation,
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            IconButton(
                onClick = onPreview,
                interactionSource = previewInteraction,
                modifier = Modifier
                    .fluidPressScale(previewInteraction, pressedScale = 0.92f)
                    .semantics {
                        contentDescription = if (isPreviewing) "停止试听第 ${index + 1} 段" else "试听第 ${index + 1} 段"
                    },
            ) {
                AppIconGlyph(
                    icon = if (isPreviewing) AppIcon.STOP else AppIcon.PLAY,
                    size = 18.dp,
                    tint = if (isPreviewing) colors.primary else Muted,
                )
            }
        }
        if (showDivider && !highlighted) {
            InsetDivider(startIndent = 16.dp)
        }
    }
}
