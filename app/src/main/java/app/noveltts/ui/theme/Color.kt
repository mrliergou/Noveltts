package app.noveltts.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color

// ---- 浅色纸墨调色板 ---------------------------------------------------------
// 温润宣纸白画布 + 纯净暖白分组面 + 炭墨文字，辅以低饱和「书墨青」默认主色。

private val InkLight = Color(0xFF1C1B19)
private val MutedLight = Color(0xFF5B574F)
private val BookJadeLight = Color(0xFF1F5E5B)
private val BookJadeSecondaryLight = Color(0xFF3D6E6B)
private val AccentLight = Color(0xFFA64B1F)
private val BackgroundLight = Color(0xFFF7F5F0)
private val SurfaceVariantLight = Color(0xFFEFECE4)
private val OutlineLight = Color(0xFFD5CFC3)
private val OutlineVariantLight = Color(0xFFE6E1D6)
private val ErrorLight = Color(0xFFB3261E)

// ---- 深色暖夜调色板 ---------------------------------------------------------
// 深暖墨底 + 轻微抬升暖炭分组面 + 羊皮暖白文字，减少夜间听书眩光。

private val InkNight = Color(0xFFECE9E2)
private val MutedNight = Color(0xFFA39E95)
private val BookJadeNight = Color(0xFF73C2BA)
private val BookJadeSecondaryNight = Color(0xFF5FA9A2)
private val AccentNight = Color(0xFFEAA476)
private val BackgroundNight = Color(0xFF111110)
private val SurfaceNight = Color(0xFF1C1B1A)
private val SurfaceVariantNight = Color(0xFF262523)
private val OutlineNight = Color(0xFF3A3733)
private val OutlineVariantNight = Color(0xFF2C2A27)
private val ErrorNight = Color(0xFFFFB4A9)

val LightColors = lightColorScheme(
    primary = BookJadeLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7ECE8),
    onPrimaryContainer = Color(0xFF0F2D2B),
    secondary = BookJadeSecondaryLight,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0ECE9),
    onSecondaryContainer = Color(0xFF163331),
    tertiary = AccentLight,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF9DEC9),
    onTertiaryContainer = Color(0xFF3A1604),
    background = BackgroundLight,
    onBackground = InkLight,
    surface = Color.White,
    onSurface = InkLight,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = MutedLight,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFAF8F4),
    surfaceContainer = Color(0xFFF2EFE8),
    surfaceContainerHigh = Color(0xFFEAE6DD),
    surfaceContainerHighest = Color(0xFFE2DDD2),
    outline = OutlineLight,
    outlineVariant = OutlineVariantLight,
    error = ErrorLight,
    onError = Color.White,
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    surfaceTint = BookJadeLight,
    inverseSurface = SurfaceNight,
    inverseOnSurface = InkNight,
    inversePrimary = BookJadeNight,
    primaryFixed = Color(0xFFD7ECE8),
    primaryFixedDim = BookJadeNight,
    onPrimaryFixed = Color(0xFF0F2D2B),
    onPrimaryFixedVariant = Color(0xFF1C4441),
    secondaryFixed = Color(0xFFE0ECE9),
    secondaryFixedDim = BookJadeSecondaryNight,
    onSecondaryFixed = Color(0xFF163331),
    onSecondaryFixedVariant = Color(0xFF233A38),
)

val DarkColors = darkColorScheme(
    primary = BookJadeNight,
    onPrimary = Color(0xFF0B2220),
    primaryContainer = Color(0xFF1C4441),
    onPrimaryContainer = Color(0xFFC7ECE7),
    secondary = BookJadeSecondaryNight,
    onSecondary = Color(0xFF0B2220),
    secondaryContainer = Color(0xFF233A38),
    onSecondaryContainer = Color(0xFFC7E5E1),
    tertiary = AccentNight,
    onTertiary = Color(0xFF2C1305),
    tertiaryContainer = Color(0xFF5A2A10),
    onTertiaryContainer = Color(0xFFF9DEC9),
    background = BackgroundNight,
    onBackground = InkNight,
    surface = SurfaceNight,
    onSurface = InkNight,
    surfaceVariant = SurfaceVariantNight,
    onSurfaceVariant = MutedNight,
    surfaceContainerLowest = Color(0xFF0C0C0B),
    surfaceContainerLow = Color(0xFF161615),
    surfaceContainer = Color(0xFF1C1B1A),
    surfaceContainerHigh = Color(0xFF242321),
    surfaceContainerHighest = Color(0xFF2E2C29),
    outline = OutlineNight,
    outlineVariant = OutlineVariantNight,
    error = ErrorNight,
    onError = Color(0xFF3A0906),
    errorContainer = Color(0xFF601410),
    onErrorContainer = Color(0xFFF9DEDC),
    surfaceTint = BookJadeNight,
    inverseSurface = Color(0xFFF2EFE8),
    inverseOnSurface = InkLight,
    inversePrimary = BookJadeLight,
    primaryFixed = Color(0xFFD7ECE8),
    primaryFixedDim = BookJadeNight,
    onPrimaryFixed = Color(0xFF0F2D2B),
    onPrimaryFixedVariant = Color(0xFF1C4441),
    secondaryFixed = Color(0xFFE0ECE9),
    secondaryFixedDim = BookJadeSecondaryNight,
    onSecondaryFixed = Color(0xFF163331),
    onSecondaryFixedVariant = Color(0xFF233A38),
)

/** 纯黑 OLED 深色覆盖：将画布压至 #000000，保留分组面的极低明度层次。 */
internal fun ColorScheme.asPureBlackDark(): ColorScheme = copy(
    background = Color.Black,
    surface = Color(0xFF121211),
    surfaceVariant = Color(0xFF1D1C1B),
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0D0D0C),
    surfaceContainer = Color(0xFF141413),
    surfaceContainerHigh = Color(0xFF1E1D1C),
    surfaceContainerHighest = Color(0xFF282725),
    outline = Color(0xFF33312E),
    outlineVariant = Color(0xFF232220),
)

val PureBlackDarkColors: ColorScheme = DarkColors.asPureBlackDark()

// ---- 语义色 -----------------------------------------------------------------
// 保持既有调用点 `color = Ink / Muted / Teal / Accent` 无损跟随 MaterialTheme。

/** 主文字色。 */
val Ink: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurface

/** 次要文字/图标色。 */
val Muted: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurfaceVariant

/** 主题辅助色（默认书墨青，用于图表、信息级日志）。 */
val Teal: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.secondary

/** 强调色（告警、重要提示文字；不随个人主题色改变语义）。 */
val Accent: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.tertiary
