package app.noveltts.ui.common

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.LocalVisualPreferences
import app.noveltts.ui.theme.Muted
import app.noveltts.ui.theme.ThemeMode
import kotlin.math.cos
import kotlin.math.sin

/**
 * 氛围与音效的四态 + 异常态指示模型（顶栏与设置首页共用，保证空间一致性）。
 *
 * - 全关：灰音符（[anyOn] == false）；
 * - 仅切章开：亮音符；
 * - 仅背景音乐开：亮音符 + 右上微型双声波角标；
 * - 两者全开：亮音符 + 右上微型双声波角标 + 柔和圆形底晕（[bothOn] == true）；
 * - 背景音乐已开但歌单为空 / 缺权限 / 播放出错：右上角标转暖橙警告色（[bgmWarning] == true）。
 */
data class AmbienceIndicator(
    val chapterSfxOn: Boolean,
    val bgmOn: Boolean,
    val bgmIssue: Boolean,
) {
    val anyOn: Boolean get() = chapterSfxOn || bgmOn
    val bothOn: Boolean get() = chapterSfxOn && bgmOn
    val showBgmBadge: Boolean get() = bgmOn
    val bgmWarning: Boolean get() = bgmOn && bgmIssue

    val contentDescription: String
        get() = when {
            !anyOn -> "氛围与音效，未开启"
            chapterSfxOn && bgmWarning -> "氛围与音效，切章音效已开启，背景音乐需要检查"
            bothOn -> "氛围与音效，切章音效与背景音乐均已开启"
            chapterSfxOn -> "氛围与音效，切章音效已开启"
            bgmWarning -> "氛围与音效，背景音乐需要检查"
            else -> "氛围与音效，背景音乐已开启"
        }

    companion object {
        fun resolve(
            chapterSfxEnabled: Boolean,
            bgmEnabled: Boolean,
            bgmTrackCount: Int,
            bgmMissingPermissionCount: Int,
            bgmLastError: String?,
        ): AmbienceIndicator = AmbienceIndicator(
            chapterSfxOn = chapterSfxEnabled,
            bgmOn = bgmEnabled,
            bgmIssue = bgmEnabled && (bgmTrackCount == 0 || bgmMissingPermissionCount > 0 || !bgmLastError.isNullOrBlank()),
        )
    }
}

/** 运行类入口（如 HTTP 转发）的三态图标语义：未启用灰 / 运行中主题亮 / 异常暖橙。 */
enum class RuntimeIconState {
    OFF,
    ACTIVE,
    WARNING,
}

internal fun resolveForwardIconState(
    enabled: Boolean,
    running: Boolean,
    applying: Boolean,
    error: String?,
): RuntimeIconState = when {
    !enabled && !running -> RuntimeIconState.OFF
    running -> RuntimeIconState.ACTIVE
    applying -> RuntimeIconState.OFF
    !error.isNullOrBlank() || enabled -> RuntimeIconState.WARNING
    else -> RuntimeIconState.OFF
}

/**
 * 氛围与音效自绘 4 态 + 异常态图标（24 dp 统一网格、1.8 dp 笔画）。
 *
 * 状态切换通过平滑色值过渡呈现，不添加常驻循环动画。
 */
@Composable
fun AmbienceStatusGlyph(
    indicator: AmbienceIndicator,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    showContainerHalo: Boolean = true,
) {
    val prefs = LocalVisualPreferences.current
    val colorSpec = FluidMotion.snappySpring<Color>(prefs.reducedMotion)
    val noteTint by animateColorAsState(
        targetValue = if (indicator.anyOn) MaterialTheme.colorScheme.primary else Muted,
        animationSpec = colorSpec,
        label = "ambienceNoteTint",
    )
    val badgeTint by animateColorAsState(
        targetValue = if (indicator.bgmWarning) Accent else MaterialTheme.colorScheme.primary,
        animationSpec = colorSpec,
        label = "ambienceBadgeTint",
    )
    val haloColor by animateColorAsState(
        targetValue = if (indicator.bothOn && showContainerHalo) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
        } else {
            Color.Transparent
        },
        animationSpec = colorSpec,
        label = "ambienceHaloColor",
    )

    val haloPadding = if (size <= 20.dp) 6.dp else 10.dp
    val containerSize = if (showContainerHalo) size + haloPadding else size
    Box(
        modifier = modifier
            .size(containerSize)
            .clip(CircleShape)
            .background(haloColor),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val factor = this.size.minDimension / 24f
            scale(factor, factor, pivot = Offset.Zero) {
                drawAmbienceGlyph(
                    noteColor = noteTint,
                    badgeColor = badgeTint,
                    showBgmBadge = indicator.showBgmBadge,
                    bgmWarning = indicator.bgmWarning,
                )
            }
        }
    }
}

private fun DrawScope.drawAmbienceGlyph(
    noteColor: Color,
    badgeColor: Color,
    showBgmBadge: Boolean,
    bgmWarning: Boolean,
) {
    val stroke = Stroke(width = 1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    // 有右上角标时音符略向左下移位，留出呼吸空间防止重叠糊像素。
    val dx = if (showBgmBadge) -2.2f else 0f
    val dy = if (showBgmBadge) 1.0f else 0f

    // 音符竖杆与旗尾
    drawLine(
        color = noteColor,
        start = Offset(14.6f + dx, 5.2f + dy),
        end = Offset(14.6f + dx, 16.0f + dy),
        strokeWidth = 1.85f,
        cap = StrokeCap.Round,
    )
    drawPath(
        path = Path().apply {
            moveTo(14.6f + dx, 5.2f + dy)
            quadraticTo(18.6f + dx, 6.2f + dy, 18.6f + dx, 9.8f + dy)
        },
        color = noteColor,
        style = stroke,
    )
    // 音符圆头
    drawCircle(
        color = noteColor,
        radius = 2.65f,
        center = Offset(12.0f + dx, 16.6f + dy),
    )

    if (showBgmBadge) {
        val badgeStroke = Stroke(width = 1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        if (bgmWarning) {
            // 异常态：右上清晰感叹小点 + 外弧提示（暖橙），一眼识别歌单为空或权限缺失。
            drawLine(
                color = badgeColor,
                start = Offset(19.2f, 3.6f),
                end = Offset(19.2f, 7.6f),
                strokeWidth = 1.8f,
                cap = StrokeCap.Round,
            )
            drawCircle(
                color = badgeColor,
                radius = 1.15f,
                center = Offset(19.2f, 10.2f),
            )
        } else {
            // 正常 BGM 态：右上微型双声波，象征持续伴播的背景音乐。
            drawArc(
                color = badgeColor,
                startAngle = -68f,
                sweepAngle = 112f,
                useCenter = false,
                topLeft = Offset(14.2f, 3.8f),
                size = Size(5.4f, 5.4f),
                style = badgeStroke,
            )
            drawArc(
                color = badgeColor,
                startAngle = -68f,
                sweepAngle = 112f,
                useCenter = false,
                topLeft = Offset(13.0f, 1.8f),
                size = Size(8.8f, 8.8f),
                style = badgeStroke,
            )
        }
    }
}

/**
 * 顶栏「主题」按钮的昼夜模式微型图形：用当前主题色 [tint] 绘制，
 * 既保留配色色板识别，又直觉表达浅色（太阳）、深色（弯月，纯黑加细外环）、跟随系统（半圆对比）。
 */
@Composable
fun ThemeModeGlyph(
    themeMode: ThemeMode,
    pureBlackDark: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val factor = this.size.minDimension / 24f
        scale(factor, factor, pivot = Offset.Zero) {
            val stroke = Stroke(width = 2.0f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            when (themeMode) {
                ThemeMode.LIGHT -> {
                    drawCircle(color = tint, radius = 4.6f, center = Offset(12f, 12f))
                    for (i in 0 until 8) {
                        val angle = Math.toRadians(i * 45.0)
                        val cx = cos(angle).toFloat()
                        val sy = sin(angle).toFloat()
                        drawLine(
                            color = tint,
                            start = Offset(12f + cx * 7.6f, 12f + sy * 7.6f),
                            end = Offset(12f + cx * 10.4f, 12f + sy * 10.4f),
                            strokeWidth = 2.0f,
                            cap = StrokeCap.Round,
                        )
                    }
                }

                ThemeMode.DARK -> {
                    val moon = Path().apply {
                        moveTo(15.8f, 4.6f)
                        cubicTo(10.6f, 4.4f, 6.2f, 8.5f, 6.2f, 13.6f)
                        cubicTo(6.2f, 17.9f, 9.7f, 20.6f, 14.0f, 20.4f)
                        cubicTo(16.6f, 20.3f, 18.7f, 19.0f, 19.9f, 17.0f)
                        cubicTo(16.2f, 17.6f, 12.6f, 14.8f, 12.6f, 10.9f)
                        cubicTo(12.6f, 8.3f, 13.9f, 6.0f, 15.8f, 4.6f)
                        close()
                    }
                    drawPath(path = moon, color = tint)
                    if (pureBlackDark) {
                        drawCircle(
                            color = tint.copy(alpha = 0.55f),
                            radius = 10.8f,
                            center = Offset(12f, 12f),
                            style = Stroke(width = 1.2f),
                        )
                    }
                }

                ThemeMode.SYSTEM -> {
                    drawCircle(
                        color = tint,
                        radius = 8.8f,
                        center = Offset(12f, 12f),
                        style = stroke,
                    )
                    drawArc(
                        color = tint,
                        startAngle = -90f,
                        sweepAngle = 180f,
                        useCenter = true,
                        topLeft = Offset(3.8f, 3.8f),
                        size = Size(16.4f, 16.4f),
                    )
                }
            }
        }
    }
}

/** 设置首页等处共用的三态前导图标（安静灰 / 主题亮+柔和微点 / 暖橙警告）。 */
@Composable
fun StatefulLeadingIcon(
    icon: AppIcon,
    state: RuntimeIconState,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    val prefs = LocalVisualPreferences.current
    val targetTint = when (state) {
        RuntimeIconState.OFF -> Muted
        RuntimeIconState.ACTIVE -> MaterialTheme.colorScheme.primary
        RuntimeIconState.WARNING -> Accent
    }
    val tint by animateColorAsState(
        targetValue = targetTint,
        animationSpec = FluidMotion.snappySpring(prefs.reducedMotion),
        label = "statefulLeadingIconTint",
    )
    Box(modifier = modifier.size(size + 4.dp), contentAlignment = Alignment.Center) {
        AppIconGlyph(icon = icon, size = size, tint = tint)
        if (state != RuntimeIconState.OFF) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(tint),
            )
        }
    }
}
