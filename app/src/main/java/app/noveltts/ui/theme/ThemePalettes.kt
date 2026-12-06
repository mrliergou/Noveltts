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

private val presets = mapOf(
    ThemeColor.BLUE to AccentPalette(Color(0xFF245C96), Color(0xFFD2E4FF), Color(0xFFA3C9FF), Color(0xFF23466D)),
    ThemeColor.INDIGO to AccentPalette(Color(0xFF5346A5), Color(0xFFE8DFFF), Color(0xFFC9BEFF), Color(0xFF3B2E75)),
    ThemeColor.ROSE to AccentPalette(Color(0xFF98435E), Color(0xFFFFD9E3), Color(0xFFFFB0C8), Color(0xFF6C2D43)),
    ThemeColor.AMBER to AccentPalette(Color(0xFF805600), Color(0xFFFFDEA0), Color(0xFFEAC16C), Color(0xFF574012)),
    ThemeColor.SLATE to AccentPalette(Color(0xFF52616C), Color(0xFFDAE5EE), Color(0xFFB6C6D3), Color(0xFF35444F)),
).mapValues { (_, palette) -> palette.scheme(dark = false) to palette.scheme(dark = true) }

/** Static schemes are built once. SYSTEM falls back without rewriting the saved preference. */
fun presetColorScheme(color: ThemeColor, dark: Boolean): ColorScheme {
    val pair = presets[color]
    return if (dark) pair?.second ?: DarkColors else pair?.first ?: LightColors
}

private fun AccentPalette.scheme(dark: Boolean): ColorScheme {
    val base = if (dark) DarkColors else LightColors
    val primary = if (dark) this.dark else light
    val container = if (dark) darkContainer else lightContainer
    val onPrimary = if (dark) Color(0xFF111B21) else Color.White
    val onContainer = if (dark) Color(0xFFF0F4F6) else Color(0xFF111B21)
    fun surface(gray: Int, tint: Float): Color = lerp(Color(gray, gray, gray), primary, tint)
    return base.copy(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = container,
        onPrimaryContainer = onContainer,
        secondary = lerp(primary, if (dark) Color(0xFFBBC6CE) else Color(0xFF505C65), 0.3f),
        onSecondary = onPrimary,
        secondaryContainer = lerp(container, if (dark) Color(0xFF353B40) else Color(0xFFE4E8EB), 0.35f),
        onSecondaryContainer = onContainer,
        background = if (dark) surface(17, 0.025f) else surface(249, 0.025f),
        surface = if (dark) surface(23, 0.03f) else Color.White,
        surfaceVariant = if (dark) surface(33, 0.04f) else surface(244, 0.04f),
        onSurfaceVariant = if (dark) base.onSurfaceVariant else Color(0xFF59686C),
        surfaceContainerLowest = if (dark) surface(12, 0.02f) else Color.White,
        surfaceContainerLow = if (dark) surface(22, 0.025f) else surface(250, 0.02f),
        surfaceContainer = if (dark) surface(28, 0.03f) else surface(244, 0.03f),
        surfaceContainerHigh = if (dark) surface(35, 0.04f) else surface(238, 0.04f),
        surfaceContainerHighest = if (dark) surface(42, 0.05f) else surface(232, 0.05f),
        outline = if (dark) surface(51, 0.05f) else surface(225, 0.04f),
        outlineVariant = if (dark) surface(43, 0.04f) else surface(232, 0.03f),
        surfaceTint = primary,
        inversePrimary = if (dark) light else this.dark,
        primaryFixed = lightContainer,
        primaryFixedDim = this.dark,
        onPrimaryFixed = Color(0xFF111B21),
        onPrimaryFixedVariant = darkContainer,
        secondaryFixed = lightContainer,
        secondaryFixedDim = this.dark,
        onSecondaryFixed = Color(0xFF111B21),
        onSecondaryFixedVariant = darkContainer,
    )
}
