package app.noveltts.ui.theme

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.noveltts.data.settings.ThemeColor
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph

/** The toolbar and settings edit the same saved values; selecting a color keeps the picker open. */
@Composable
fun AppearanceSelector(
    themeMode: ThemeMode,
    themeColor: ThemeColor,
    onThemeMode: (ThemeMode) -> Unit,
    onThemeColor: (ThemeColor) -> Unit,
    onReset: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dynamicSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("配色预览", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Text("让文字自然发声", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Surface(color = colors.primary, contentColor = colors.onPrimary, shape = CircleShape) {
                    Text("主题色", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        Text("明暗模式", style = MaterialTheme.typography.titleSmall)
        ThemeModeSelector(themeMode, onThemeMode)
        Text("主题颜色", style = MaterialTheme.typography.titleSmall)
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemeColor.entries.filter { it != ThemeColor.SYSTEM }.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { color ->
                        val selected = themeColor == color
                        val swatch = presetColorScheme(color, dark = false)
                        Column(
                            Modifier.weight(1f).heightIn(min = 80.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .border(
                                    if (selected) 2.dp else 1.dp,
                                    if (selected) colors.primary else colors.outlineVariant,
                                    RoundedCornerShape(12.dp),
                                )
                                .selectable(selected, role = Role.RadioButton, onClick = { onThemeColor(color) })
                                .padding(horizontal = 4.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(Modifier.size(28.dp).background(swatch.primary, CircleShape), contentAlignment = Alignment.Center) {
                                if (selected) AppIconGlyph(AppIcon.CHECK, size = 18.dp, tint = swatch.onPrimary)
                            }
                            Text(color.label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .selectable(
                        selected = themeColor == ThemeColor.SYSTEM, enabled = dynamicSupported,
                        role = Role.RadioButton, onClick = { onThemeColor(ThemeColor.SYSTEM) },
                    )
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RadioButton(themeColor == ThemeColor.SYSTEM, onClick = null, enabled = dynamicSupported)
                Column(Modifier.weight(1f)) {
                    Text(ThemeColor.SYSTEM.label, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (dynamicSupported) "使用系统提供的壁纸配色"
                        else if (themeColor == ThemeColor.SYSTEM) "需要 Android 12 及以上；当前使用青绿，已保留选择"
                        else "需要 Android 12 及以上",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    )
                }
            }
        }
        Text("选择立即生效并保存；明暗模式与颜色可分别设置。", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        TextButton(onClick = onReset, enabled = themeMode != ThemeMode.DEFAULT || themeColor != ThemeColor.DEFAULT) {
            Text("恢复默认：跟随系统 · 青绿")
        }
    }
}
