package app.noveltts.ui.common

import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import app.noveltts.ui.theme.LocalVisualPreferences

/**
 * 统一底部弹层容器：
 * - 保持顶部与水平安全区位于拖动锚点测量外层，防止弹性越界触发高度重测抖动（见 2026-12-01 笔记）；
 * - Android 12+ 且系统允许窗口模糊时启用 Layer 2 硬件背景虚化，低版本与减少透明时平滑回退到柔和压暗遮罩。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppModalBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val prefs = LocalVisualPreferences.current
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        scrimColor = Color.Black.copy(alpha = if (prefs.isDark) 0.52f else 0.28f),
        // M3 consumes top insets from the animated offset. Padding inside the sheet would change
        // its height/anchors on spring overshoot and repeatedly restart the settling animation.
        // Resolve insets in the dialog's composition; the activity may already consume them.
        modifier = modifier.composed {
            windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )
        },
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom) },
    ) {
        val view = LocalView.current
        if (!view.isInEditMode) {
            SideEffect {
                val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && prefs.glassBlurSupported) {
                    @Suppress("DEPRECATION")
                    window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    val params = window.attributes
                    if (params.blurBehindRadius != 24) {
                        params.blurBehindRadius = 24
                        window.attributes = params
                    }
                }
            }
        }
        content()
    }
}
