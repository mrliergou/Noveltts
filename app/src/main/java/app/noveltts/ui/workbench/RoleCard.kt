package app.noveltts.ui.workbench

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.Badge
import app.noveltts.ui.theme.Ink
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

internal fun rolePlaybackSummary(rate: Float, pitch: Float, volume: Float): String =
    "语速 ${formatMultiplier(rate)} · 音调 ${formatMultiplier(pitch)} · 音量 ${formatVolumePercent(volume)}"

@Composable
internal fun RoleCard(
    name: String,
    voiceLabel: String,
    summary: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    required: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(onClickLabel = "配置$name", role = Role.Button, onClick = onClick)
                .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = name, fontWeight = FontWeight.SemiBold, color = Ink)
                    if (required) {
                        Spacer(Modifier.width(6.dp))
                        Badge(text = "必选", highlight = true)
                    }
                }
                Text(
                    text = voiceLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink,
                )
                Text(text = summary, style = MaterialTheme.typography.labelSmall, color = Muted)
            }
            AppIconGlyph(AppIcon.CHEVRON_RIGHT, size = 18.dp, tint = Muted)
        }
    }
}
