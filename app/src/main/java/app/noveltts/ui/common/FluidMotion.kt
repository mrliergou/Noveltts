package app.noveltts.ui.common

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import app.noveltts.ui.theme.LocalVisualPreferences

/**
 * 面向物理直觉的可打断弹簧与无障碍降级参数。
 *
 * - 默认使用临界阻尼（damping = 1.0），克制、不晃眼；
 * - 仅在带拖拽初速度的交互中使用轻微欠阻尼（damping = 0.85）；
 * - 当系统关闭动画缩放时自动降级为短时线性过渡，消除位移弹跳。
 */
object FluidMotion {
    private const val REDUCED_FADE_MS = 140

    fun <T> standardSpring(reducedMotion: Boolean = false): FiniteAnimationSpec<T> =
        if (reducedMotion) tween(REDUCED_FADE_MS)
        else spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 400f)

    fun <T> snappySpring(reducedMotion: Boolean = false): FiniteAnimationSpec<T> =
        if (reducedMotion) tween(90)
        else spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 560f)

    fun <T> momentumSpring(reducedMotion: Boolean = false): FiniteAnimationSpec<T> =
        if (reducedMotion) tween(REDUCED_FADE_MS)
        else spring(dampingRatio = 0.85f, stiffness = 380f)

    fun <T> fadeSpec(): AnimationSpec<T> = tween(REDUCED_FADE_MS)
}

/**
 * 在 pointer-down 瞬间给出极轻按压缩放反馈，不等待抬手；
 * 系统关闭动画时保持 1f，不引入位移或缩放。
 */
fun Modifier.fluidPressScale(
    interactionSource: InteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 0.97f,
): Modifier = composed {
    val prefs = LocalVisualPreferences.current
    val pressed by interactionSource.collectIsPressedAsState()
    val target = if (enabled && pressed && !prefs.reducedMotion) pressedScale else 1f
    val scale by animateFloatAsState(
        targetValue = target,
        animationSpec = FluidMotion.snappySpring(prefs.reducedMotion),
        label = "fluidPressScale",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
