package app.noveltts.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.noveltts.data.settings.ThemeColor
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
    @Test
    fun themeModeAndThemeColorStorageRoundTripAndFallbacks() {
        assertEquals(listOf("白天", "夜间", "跟随系统"), ThemeMode.entries.map { it.label })
        assertFalse(ThemeMode.LIGHT.isDark(systemDark = true))
        assertTrue(ThemeMode.DARK.isDark(systemDark = false))
        assertTrue(ThemeMode.SYSTEM.isDark(systemDark = true))
        assertEquals(ThemeMode.DARK, ThemeMode.fromStorage("Dark"))
        assertEquals(ThemeMode.DEFAULT, ThemeMode.fromStorage("SEPIA"))

        for (color in ThemeColor.entries) {
            assertEquals(color, ThemeColor.fromStorage(" ${color.name.lowercase()} "))
        }
        assertEquals(ThemeColor.TEAL, ThemeColor.fromStorage("future"))
        assertEquals(ThemeColor.TEAL, ThemeColor.SYSTEM.effective(dynamicSupported = false))
        assertEquals(ThemeColor.SYSTEM, ThemeColor.SYSTEM.effective(dynamicSupported = true))
    }

    @Test
    fun presetPalettesMeetContrastIncludingPureBlackAndPreserveSemantics() {
        fun contrast(first: Color, second: Color): Double {
            val a = first.luminance().toDouble()
            val b = second.luminance().toDouble()
            return (max(a, b) + 0.05) / (min(a, b) + 0.05)
        }
        val failures = mutableListOf<String>()
        val modes = listOf(
            false to false,
            true to false,
            true to true,
        )
        for (color in ThemeColor.entries.filter { it != ThemeColor.SYSTEM }) {
            for ((dark, pureBlack) in modes) {
                val scheme = presetColorScheme(color, dark, pureBlack = pureBlack)
                val base = if (dark) DarkColors else LightColors
                assertEquals(base.tertiary, scheme.tertiary)
                assertEquals(base.error, scheme.error)
                assertSame(scheme, presetColorScheme(color, dark, pureBlack = pureBlack))
                if (dark && pureBlack) {
                    assertEquals(Color.Black, scheme.background)
                    assertTrue(scheme.surface.luminance() > 0f)
                }
                val pairs = with(scheme) {
                    mapOf(
                        "primary" to (onPrimary to primary),
                        "primaryContainer" to (onPrimaryContainer to primaryContainer),
                        "body" to (onSurface to surface),
                        "background" to (onBackground to background),
                        "muted" to (onSurfaceVariant to surfaceVariant),
                        "mutedOnSurface" to (onSurfaceVariant to surface),
                        "warningOnSurface" to (tertiary to surface),
                        "warningOnBackground" to (tertiary to background),
                        "error" to (onError to error),
                    )
                }
                for ((role, pair) in pairs) {
                    val ratio = contrast(pair.first, pair.second)
                    if (ratio < 4.5) failures += "$color dark=$dark pureBlack=$pureBlack $role contrast=$ratio"
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun readingTypographyEnablesTabularNumeralsAndComfortableLineHeight() {
        assertEquals("tnum", NovelTtsTypography.labelLarge.fontFeatureSettings)
        assertEquals("tnum", NovelTtsTypography.labelMedium.fontFeatureSettings)
        assertEquals("tnum", NovelTtsTypography.labelSmall.fontFeatureSettings)
        assertEquals("tnum", NovelTtsTypography.bodyMedium.tabularNumbers().fontFeatureSettings)
        assertTrue(NovelTtsTypography.bodyLarge.lineHeight.value >= NovelTtsTypography.bodyLarge.fontSize.value * 1.55f)
        assertTrue(NovelTtsTypography.bodyMedium.lineHeight.value >= NovelTtsTypography.bodyMedium.fontSize.value * 1.55f)
    }
}
