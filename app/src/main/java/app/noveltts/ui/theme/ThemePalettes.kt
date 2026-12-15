package app.noveltts.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import app.noveltts.data.settings.ThemeColor

private data class AccentPalette(
    val light: Color,
    val lightContainer: Color,
    val dark: Color,
    val darkContainer: Color,
)

private data class PaletteTriplet(
    val light: ColorScheme,
    val dark: ColorScheme,
    val pureBlack: ColorScheme,
)

private val presets: Map<ThemeColor, PaletteTriplet> = mapOf(
    ThemeColor.BLUE to AccentPalette(Color(0xFF2A5885), Color(0xFFD8E6F5), Color(0xFF8FBCE8), Color(0xFF1E3B58)),
    ThemeColor.INDIGO to AccentPalette(Color(0xFF52478E), Color(0xFFE6E1F8), Color(0xFFBEB4F2), Color(0xFF342C61)),
    ThemeColor.ROSE to AccentPalette(Color(0xFF8F4156), Color(0xFFF7DCE3), Color(0xFFEFA6B9), Color(0xFF5E2939)),
    ThemeColor.AMBER to AccentPalette(Color(0xFF9A4D1F), Color(0xFFF7E0CE), Color(0xFFE8A878), Color(0xFF543218)),
    ThemeColor.SLATE to AccentPalette(Color(0xFF4C575F), Color(0xFFE4E3DF), Color(0xFFB5BDC2), Color(0xFF31383D)),
).mapValues { (_, palette) ->
    val darkScheme = palette.scheme(dark = true)
    PaletteTriplet(
        light = palette.scheme(dark = false),
        dark = darkScheme,
        pureBlack = darkScheme.asPureBlackDark(),
    )
}

/** 静态色板仅构建一次；SYSTEM 不可用时按既有逻辑回落至默认书墨青，不改写已保存偏好。 */
fun presetColorScheme(color: ThemeColor, dark: Boolean, pureBlack: Boolean = false): ColorScheme {
    val triplet = presets[color]
    return when {
        !dark -> triplet?.light ?: LightColors
        pureBlack -> triplet?.pureBlack ?: PureBlackDarkColors
        else -> triplet?.dark ?: DarkColors
    }
}

private fun AccentPalette.scheme(dark: Boolean): ColorScheme {
    val base = if (dark) DarkColors else LightColors
    val primary = if (dark) this.dark else light
    val container = if (dark) darkContainer else lightContainer
    val onPrimary = if (dark) Color(0xFF121211) else Color.White
    val onContainer = if (dark) Color(0xFFECE9E2) else Color(0xFF161614)
    fun warmTint(neutral: Color, amount: Float): Color = lerp(neutral, primary, amount)
    return base.copy(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = container,
        onPrimaryContainer = onContainer,
        secondary = lerp(primary, if (dark) Color(0xFFC4BFB6) else Color(0xFF57534C), 0.28f),
        onSecondary = onPrimary,
        secondaryContainer = lerp(container, if (dark) Color(0xFF2D2B28) else Color(0xFFEAE6DD), 0.35f),
        onSecondaryContainer = onContainer,
        background = if (dark) warmTint(base.background, 0.015f) else warmTint(base.background, 0.015f),
        surface = if (dark) warmTint(base.surface, 0.02f) else Color.White,
        surfaceVariant = if (dark) warmTint(base.surfaceVariant, 0.025f) else warmTint(base.surfaceVariant, 0.025f),
        onSurfaceVariant = base.onSurfaceVariant,
        surfaceContainerLowest = if (dark) warmTint(base.surfaceContainerLowest, 0.01f) else Color.White,
        surfaceContainerLow = if (dark) warmTint(base.surfaceContainerLow, 0.015f) else warmTint(base.surfaceContainerLow, 0.015f),
        surfaceContainer = if (dark) warmTint(base.surfaceContainer, 0.02f) else warmTint(base.surfaceContainer, 0.02f),
        surfaceContainerHigh = if (dark) warmTint(base.surfaceContainerHigh, 0.025f) else warmTint(base.surfaceContainerHigh, 0.025f),
        surfaceContainerHighest = if (dark) warmTint(base.surfaceContainerHighest, 0.03f) else warmTint(base.surfaceContainerHighest, 0.03f),
        outline = if (dark) warmTint(base.outline, 0.03f) else warmTint(base.outline, 0.025f),
        outlineVariant = if (dark) warmTint(base.outlineVariant, 0.025f) else warmTint(base.outlineVariant, 0.02f),
        surfaceTint = primary,
        inversePrimary = if (dark) light else this.dark,
        primaryFixed = lightContainer,
        primaryFixedDim = this.dark,
        onPrimaryFixed = Color(0xFF161614),
        onPrimaryFixedVariant = darkContainer,
        secondaryFixed = lightContainer,
        secondaryFixedDim = this.dark,
        onSecondaryFixed = Color(0xFF161614),
        onSecondaryFixedVariant = darkContainer,
    )
}
