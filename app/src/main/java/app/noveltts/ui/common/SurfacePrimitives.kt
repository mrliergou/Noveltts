package app.noveltts.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted

/** 悬浮顶栏与底坞占用的内容安全边距，供全屏滚动页面平滑滑过玻璃铬层下方。 */
val LocalChromePadding = compositionLocalOf { PaddingValues(0.dp) }

/** 底栏重选当前根页时递增的信号；页面监听后平滑回顶，不清空当前筛选或草稿。 */
val LocalTabReselectTick = compositionLocalOf { 0 }

/**
 * Apple 风格内嵌分组容器（取代带 1 dp 描边的 SectionCard）：
 * - 依靠画布（background）与分组面（surface）的微弱明度差建立层级，无外描边；
 * - 组题置于容器外上方且无下划线；脚注置于容器外下方。
 */
@Composable
fun InsetGroupedSection(
    modifier: Modifier = Modifier,
    title: String? = null,
    footnote: String? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = Muted,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            )
        }
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(contentPadding),
                content = content,
            )
        }
        if (!footnote.isNullOrBlank()) {
            Text(
                text = footnote,
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp),
            )
        }
    }
}

/** 组内发丝分隔线：从文字左缘起始内缩（有前导图标时用 52 dp，无图标时用 16 dp）。 */
@Composable
fun InsetDivider(startIndent: Dp = 16.dp) {
    HorizontalDivider(
        modifier = Modifier.padding(start = startIndent),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f),
    )
}

/** 标准内嵌分组导航/操作行：最小行高 52 dp、前导图标占固定 28 dp 槽位、支持即时按压反馈。 */
@Composable
fun InsetListRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leadingIcon: AppIcon? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingText: String? = null,
    showChevron: Boolean = true,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .fluidPressScale(interactionSource, enabled = enabled, pressedScale = 0.985f)
            .clickable(
                interactionSource = interactionSource,
                indication = androidx.compose.material3.ripple(),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (leadingContent != null) {
            Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                leadingContent()
            }
        } else if (leadingIcon != null) {
            Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                AppIconGlyph(
                    icon = leadingIcon,
                    size = 20.dp,
                    tint = if (enabled) Muted else Muted.copy(alpha = 0.5f),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) Ink else Muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enabled) Muted else Muted.copy(alpha = 0.65f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!trailingText.isNullOrBlank()) {
            Text(
                text = trailingText,
                style = MaterialTheme.typography.labelLarge,
                color = Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showChevron) {
            AppIconGlyph(icon = AppIcon.CHEVRON_RIGHT, size = 16.dp, tint = Muted.copy(alpha = 0.8f))
        }
    }
}

/**
 * 编辑式平面阅读容器：直接铺在纸墨画布上，不加卡片边框与阴影，
 * 用于朗读正文与书页式分段流。
 */
@Composable
fun EditorialReadingSurface(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

/** 宽屏/横屏居中限宽容器（默认 680 dp），防止正文与关联操作被拉伸到屏幕两端。 */
@Composable
fun WideContentContainer(
    modifier: Modifier = Modifier,
    maxWidth: Dp = 680.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().widthIn(max = maxWidth),
            content = content,
        )
    }
}
