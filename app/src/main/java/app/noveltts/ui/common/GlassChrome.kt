package app.noveltts.ui.common

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.noveltts.ui.theme.LocalVisualPreferences
import kotlin.math.roundToInt

/**
 * 零依赖分层毛玻璃后景状态：
 * 由 Layer 0 主内容层在绘制时录制到 [layer]，供同级覆盖的 Layer 1 顶栏与悬浮底坞小区域裁剪模糊。
 * 仅在 Android 12+ 且系统允许窗口级模糊时激活；低版本或减少透明时零离屏开销。
 */
@Stable
class GlassBackdropState internal constructor(
    internal val layer: GraphicsLayer,
) {
    internal var originInWindow by mutableStateOf(Offset.Zero)
}

val LocalGlassBackdrop = compositionLocalOf<GlassBackdropState?> { null }

@Composable
fun rememberGlassBackdropState(): GlassBackdropState {
    val layer = rememberGraphicsLayer()
    return remember(layer) { GlassBackdropState(layer) }
}

/** 标记 Layer 0 内容层为毛玻璃采样源；须与使用 [glassChromeSurface] 的悬浮层互为兄弟节点，严禁嵌套。 */
fun Modifier.glassBackdropSource(state: GlassBackdropState): Modifier = composed {
    val prefs = LocalVisualPreferences.current
    if (!prefs.glassBlurSupported || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        this
    } else {
        this
            .onGloballyPositioned { state.originInWindow = it.positionInWindow() }
            .drawWithContent {
                state.layer.record {
                    this@drawWithContent.drawContent()
                }
                drawLayer(state.layer)
            }
    }
}

/**
 * Layer 1 悬浮玻璃铬层表面（顶栏、悬浮底部导航与播控坞）：
 * - API 31+ 且系统开启模糊：仅对本控件区域裁剪采样 [backdrop] 并施加硬件 RenderEffect 高斯模糊 + 纸墨半透明罩 + 0.5 dp 镜面高光线；
 * - API 26–30 或减少透明 / 省电降级：自动切至高可读半透明罩 + 极细发丝边界，保证文字对比度；
 * - [active] 为 false 时（如顶栏滚到最顶无内容交叠）平滑融回画布，不留硬分割线。
 */
fun Modifier.glassChromeSurface(
    backdrop: GlassBackdropState? = null,
    shape: Shape = RectangleShape,
    blurRadius: Dp = 20.dp,
    active: Boolean = true,
    specularTop: Boolean = false,
    specularBottom: Boolean = false,
): Modifier = composed {
    val prefs = LocalVisualPreferences.current
    val resolvedBackdrop = backdrop ?: LocalGlassBackdrop.current
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val alpha by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = FluidMotion.standardSpring(prefs.reducedMotion),
        label = "glassChromeAlpha",
    )
    val canBlur = prefs.glassBlurSupported &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        resolvedBackdrop != null
    val blurLayer = if (canBlur) rememberGraphicsLayer() else null
    val renderEffect = remember(blurRadius, density, canBlur) {
        if (canBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val radiusPx = with(density) { blurRadius.toPx() }.coerceAtLeast(1f)
            RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
                .asComposeRenderEffect()
        } else {
            null
        }
    }
    var chromeOrigin by remember { mutableStateOf(Offset.Zero) }

    val tintColor = if (prefs.isDark) colors.surface else colors.background
    val blurTintAlpha = if (prefs.isDark) 0.72f else 0.76f
    val fallbackTintAlpha = if (prefs.isDark) 0.90f else 0.93f
    val topSpecularColor = if (prefs.isDark) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.65f)
    val edgeHairlineColor = colors.outlineVariant.copy(alpha = if (prefs.isDark) 0.55f else 0.75f)

    this
        .clip(shape)
        .onGloballyPositioned { chromeOrigin = it.positionInWindow() }
        .drawBehind {
            if (alpha <= 0.005f) return@drawBehind
            val w = size.width.roundToInt()
            val h = size.height.roundToInt()
            val targetLayer = blurLayer
            val effect = renderEffect
            val source = resolvedBackdrop
            if (targetLayer != null && effect != null && source != null &&
                source.layer.size.width > 0 && source.layer.size.height > 0 &&
                w > 0 && h > 0
            ) {
                targetLayer.renderEffect = effect
                targetLayer.alpha = alpha
                targetLayer.record(size = IntSize(w, h)) {
                    translate(
                        left = source.originInWindow.x - chromeOrigin.x,
                        top = source.originInWindow.y - chromeOrigin.y,
                    ) {
                        drawLayer(source.layer)
                    }
                }
                drawLayer(targetLayer)
                drawRect(tintColor.copy(alpha = blurTintAlpha * alpha))
            } else {
                drawRect(tintColor.copy(alpha = fallbackTintAlpha * alpha))
            }
            val strokePx = 0.5.dp.toPx()
            if (specularTop) {
                drawLine(
                    color = topSpecularColor.copy(alpha = topSpecularColor.alpha * alpha),
                    start = Offset(0f, strokePx * 0.5f),
                    end = Offset(size.width, strokePx * 0.5f),
                    strokeWidth = strokePx,
                )
            }
            if (specularBottom) {
                drawLine(
                    color = edgeHairlineColor.copy(alpha = edgeHairlineColor.alpha * alpha),
                    start = Offset(0f, size.height - strokePx * 0.5f),
                    end = Offset(size.width, size.height - strokePx * 0.5f),
                    strokeWidth = strokePx,
                )
            }
        }
}

/** 列表滚近悬浮铬层时的短羽化渐隐遮罩（仅在内容与悬浮条交叠处使用）。 */
fun Modifier.scrollEdgeFade(
    edgeColor: Color,
    height: Dp = 14.dp,
    fromTop: Boolean = true,
    active: Boolean = true,
): Modifier = drawBehind {
    if (!active) return@drawBehind
    val fadePx = height.toPx().coerceAtMost(size.height)
    if (fadePx <= 0f) return@drawBehind
    val brush = if (fromTop) {
        Brush.verticalGradient(
            colors = listOf(edgeColor.copy(alpha = 0.85f), Color.Transparent),
            startY = 0f,
            endY = fadePx,
        )
    } else {
        Brush.verticalGradient(
            colors = listOf(Color.Transparent, edgeColor.copy(alpha = 0.85f)),
            startY = size.height - fadePx,
            endY = size.height,
        )
    }
    drawRect(brush = brush)
}
