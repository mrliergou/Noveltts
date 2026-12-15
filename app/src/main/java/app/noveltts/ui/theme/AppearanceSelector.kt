package app.noveltts.ui.theme

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.noveltts.data.settings.ThemeColor
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.fluidPressScale

/** 设置外观页与顶栏主题弹层共用即时选择器；选择颜色后停留在当前上下文方便连续对比。 */
@Composable
fun AppearanceSelector(
    themeMode: ThemeMode,
    themeColor: ThemeColor,
    pureBlackDark: Boolean,
    onThemeMode: (ThemeMode) -> Unit,
    onThemeColor: (ThemeColor) -> Unit,
    onPureBlackDark: (Boolean) -> Unit,
    onReset: () -> Unit,
    compact: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val prefs = LocalVisualPreferences.current
    val dynamicSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (!compact) {
            InsetGroupedSection(contentPadding = PaddingValues(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("听书界面预览", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    Text("“风起松林，纸墨生声。”", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                    Text(
                        "正文铺在温润画布上，旁白沉静、角色点缀克制。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    Surface(color = colors.primary, contentColor = colors.onPrimary, shape = CircleShape) {
                        Text(
                            themeColor.label,
                            Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }

        InsetGroupedSection(title = "明暗模式") {
            ThemeModeSelector(themeMode, onThemeMode)
            InsetDivider(startIndent = 16.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .toggleable(
                        value = pureBlackDark,
                        role = Role.Switch,
                        onValueChange = onPureBlackDark,
                    )
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("纯黑深色（OLED）", style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                    Text(
                        "仅在夜间深色生效时将画布压至纯黑，适合暗光听书",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                Switch(checked = pureBlackDark, onCheckedChange = null)
            }
        }

        InsetGroupedSection(
            title = "主题颜色",
            footnote = if (!compact) {
                if (prefs.glassBlurSupported) "选择立即生效并保存；当前设备已开启悬浮栏毛玻璃层次。"
                else "选择立即生效并保存；当前环境自动采用高可读半透明悬浮栏。"
            } else {
                null
            },
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemeColor.entries.filter { it != ThemeColor.SYSTEM }.chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { color ->
                            val selected = themeColor == color
                            val swatch = presetColorScheme(color, dark = prefs.isDark, pureBlack = pureBlackDark)
                            val interactionSource = remember(color) { MutableInteractionSource() }
                            Column(
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 76.dp)
                                    .fluidPressScale(interactionSource, pressedScale = 0.96f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (selected) colors.primaryContainer.copy(alpha = 0.45f)
                                        else colors.surfaceContainerLow,
                                    )
                                    .then(
                                        if (selected) {
                                            Modifier.border(1.5.dp, colors.primary, RoundedCornerShape(12.dp))
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .selectable(
                                        selected = selected,
                                        interactionSource = interactionSource,
                                        indication = androidx.compose.material3.ripple(),
                                        role = Role.RadioButton,
                                        onClick = { onThemeColor(color) },
                                    )
                                    .padding(horizontal = 4.dp, vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    Modifier.size(28.dp).background(swatch.primary, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (selected) AppIconGlyph(AppIcon.CHECK, size = 16.dp, tint = swatch.onPrimary)
                                }
                                Text(color.label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }
            InsetDivider(startIndent = 16.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .selectable(
                        selected = themeColor == ThemeColor.SYSTEM,
                        enabled = dynamicSupported,
                        role = Role.RadioButton,
                        onClick = { onThemeColor(ThemeColor.SYSTEM) },
                    )
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RadioButton(themeColor == ThemeColor.SYSTEM, onClick = null, enabled = dynamicSupported)
                Column(Modifier.weight(1f)) {
                    Text(ThemeColor.SYSTEM.label, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (dynamicSupported) "使用系统提供的壁纸配色" else "需 Android 12 及以上系统",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }

        val isDefault = themeMode == ThemeMode.DEFAULT && themeColor == ThemeColor.DEFAULT && !pureBlackDark
        TextButton(onClick = onReset, enabled = !isDefault) {
            Text("恢复默认：跟随系统 · ${ThemeColor.DEFAULT.label}")
        }
    }
}
