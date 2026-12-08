package app.noveltts.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoiceSelectionChange
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import java.util.Collections
import kotlin.math.roundToInt

@Composable
fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
fun SectionTitle(text: String) {
    Column {
        Text(text = text, fontWeight = FontWeight.SemiBold, color = Ink)
        HorizontalDivider(modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
fun AppIntSliderRow(
    label: String,
    value: Int,
    range: IntRange,
    valueLabel: (Int) -> String,
    onCommit: (Int) -> Unit,
    icon: AppIcon? = null,
    defaultValue: Int? = null,
    showStepButtons: Boolean = false,
    subtitle: String? = null,
    highlightValue: Boolean = false,
) {
    var draft by remember(value) { mutableStateOf(value.coerceIn(range)) }
    val commit: (Int) -> Unit = { next ->
        draft = next.coerceIn(range)
        if (draft != value) onCommit(draft)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                AppIconGlyph(icon, size = 18.dp, tint = Muted)
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = label,
                fontWeight = if (icon != null) FontWeight.SemiBold else FontWeight.Normal,
                color = Ink,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueLabel(draft),
                style = MaterialTheme.typography.labelLarge,
                color = if (highlightValue) Accent else Ink,
            )
            if (defaultValue != null) {
                TextButton(
                    onClick = { commit(defaultValue) },
                    enabled = draft != defaultValue,
                    modifier = Modifier.semantics { contentDescription = "$label 恢复默认 ${valueLabel(defaultValue)}" },
                ) { Text("重置") }
            }
        }
        if (subtitle != null) {
            Text(text = subtitle, style = MaterialTheme.typography.labelSmall, color = Muted)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (showStepButtons) {
                IconButton(onClick = { commit(draft - 1) }, enabled = draft > range.first) {
                    AppIconGlyph(AppIcon.REMOVE, contentDescription = "减小$label")
                }
            }
            Slider(
                value = draft.toFloat(),
                onValueChange = { draft = it.roundToInt().coerceIn(range) },
                onValueChangeFinished = { commit(draft) },
                valueRange = range.first.toFloat()..range.last.toFloat(),
                modifier = Modifier.weight(1f).semantics {
                    contentDescription = label
                    stateDescription = valueLabel(draft)
                },
            )
            if (showStepButtons) {
                IconButton(onClick = { commit(draft + 1) }, enabled = draft < range.last) {
                    AppIconGlyph(AppIcon.ADD, contentDescription = "增大$label")
                }
            }
        }
    }
}

@Composable
fun BatchVoiceSelectionRow(
    selectedIds: List<String>,
    addition: VoiceSelectionChange,
    canRemoveVisible: Boolean,
    onAddVisible: () -> Unit,
    onRemoveVisible: () -> Unit,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    enabled: Boolean = true,
) {
    Row {
        TextButton(
            onClick = onAddVisible,
            enabled = enabled && !addition.exceedsLimit && addition.ids != selectedIds,
        ) { Text("加入当前结果") }
        TextButton(
            onClick = onRemoveVisible,
            enabled = enabled && canRemoveVisible,
        ) { Text("移除当前结果") }
    }
    if (selectedIds.isNotEmpty()) {
        TextButton(onClick = onToggleExpanded) {
            Text(if (expanded) "收起已选（${selectedIds.size}）" else "查看已选 / 调整顺序（${selectedIds.size}）")
        }
    }
}

@Composable
fun SelectedVoiceReorderRow(
    index: Int,
    totalCount: Int,
    voice: VoiceDescriptor?,
    ids: List<String>,
    onChange: (List<String>) -> Unit,
    enabled: Boolean = true,
) {
    val label = voice?.displayName ?: "原绑定音色"
    val suffix = if (voice?.usable == true) "" else " · 暂不可用"
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("${index + 1}. $label$suffix", modifier = Modifier.weight(1f))
        IconButton(
            onClick = {
                val reordered = ids.toMutableList()
                Collections.swap(reordered, index, index - 1)
                onChange(reordered)
            },
            enabled = enabled && index > 0,
        ) { AppIconGlyph(AppIcon.CHEVRON_UP, contentDescription = "上移$label") }
        IconButton(
            onClick = {
                val reordered = ids.toMutableList()
                Collections.swap(reordered, index, index + 1)
                onChange(reordered)
            },
            enabled = enabled && index < totalCount - 1,
        ) { AppIconGlyph(AppIcon.CHEVRON_DOWN, contentDescription = "下移$label") }
        TextButton(
            onClick = { onChange(ids.filterIndexed { i, _ -> i != index }) },
            enabled = enabled,
        ) { Text("移除") }
    }
}
