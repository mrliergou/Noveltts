package app.noveltts.ui.theme

import android.animation.ValueAnimator
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import app.noveltts.data.settings.ThemeColor

/**
 * 当前主题与无障碍视觉环境快照：
 * - [reducedMotion] 反映系统是否关闭动画缩放；
 * - [glassBlurSupported] 反映设备与系统设置是否允许硬件后景毛玻璃（API 31+、非省电、未关闭窗口模糊）。
 */
@Immutable
data class VisualPreferences(
    val isDark: Boolean = false,
    val pureBlackDark: Boolean = false,
    val reducedMotion: Boolean = false,
    val glassBlurSupported: Boolean = false,
)

val LocalVisualPreferences = staticCompositionLocalOf { VisualPreferences() }

private val LightNavBarFallbackScrim = AndroidColor.argb(0x66, 0x11, 0x11, 0x10)

/**
 * 应用主题：按 [themeMode]、[themeColor] 与 [pureBlackDark] 解析配色，接入中文排印，
 * 并以 Edge-to-Edge 透明系统栏取代实色裁切。
 */
@Composable
fun NovelTtsTheme(
    themeMode: ThemeMode = ThemeMode.DEFAULT,
    themeColor: ThemeColor = ThemeColor.DEFAULT,
    pureBlackDark: Boolean = false,
    content: @Composable () -> Unit,
) {
    val dark = themeMode.isDark(isSystemInDarkTheme())
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val colorScheme = remember(themeColor, dark, pureBlackDark, context, configuration) {
        val effectiveColor = themeColor.effective(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        val base = presetColorScheme(effectiveColor, dark, pureBlack = pureBlackDark)
        if (effectiveColor == ThemeColor.SYSTEM && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val dynamic = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            val resolved = if (dark && pureBlackDark) dynamic.asPureBlackDark() else dynamic
            // 告警与错误色不随壁纸动态配色改变语义。
            resolved.copy(
                tertiary = base.tertiary, onTertiary = base.onTertiary,
                tertiaryContainer = base.tertiaryContainer, onTertiaryContainer = base.onTertiaryContainer,
                error = base.error, onError = base.onError,
                errorContainer = base.errorContainer, onErrorContainer = base.onErrorContainer,
            )
        } else {
            base
        }
    }
    val visualPreferences = remember(dark, pureBlackDark, context, configuration) {
        val reducedMotion = !ValueAnimator.areAnimatorsEnabled()
        val powerSave = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
        val systemBlurAllowed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            context.getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled == true
        VisualPreferences(
            isDark = dark,
            pureBlackDark = dark && pureBlackDark,
            reducedMotion = reducedMotion,
            glassBlurSupported = systemBlurAllowed && !powerSave,
        )
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        val activity = view.context as? ComponentActivity
        DisposableEffect(activity, dark) {
            activity?.enableEdgeToEdge(
                statusBarStyle = if (dark) {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, LightNavBarFallbackScrim)
                },
                navigationBarStyle = if (dark) {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, LightNavBarFallbackScrim)
                },
            )
            onDispose {}
        }
    }
    CompositionLocalProvider(LocalVisualPreferences provides visualPreferences) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = NovelTtsTypography,
            content = content,
        )
    }
}
