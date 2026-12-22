package com.music.bitchord.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.pow
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeColorsContrastTest {

    @Test
    fun darkThemeTextRolesMeetNormalTextContrast() {
        assertReadable("dark primary", DarkColors.onPrimary, DarkColors.primary)
        assertReadable("dark secondary", DarkColors.onSecondary, DarkColors.secondary)
        assertReadable("dark tertiary", DarkColors.onTertiary, DarkColors.tertiary)
        assertReadable("dark primary container", DarkColors.onPrimaryContainer, DarkColors.primaryContainer)
        assertReadable("dark secondary container", DarkColors.onSecondaryContainer, DarkColors.secondaryContainer)
        assertReadable("dark tertiary container", DarkColors.onTertiaryContainer, DarkColors.tertiaryContainer)
        assertReadable("dark background", DarkColors.onBackground, DarkColors.background)
        assertReadable("dark surface", DarkColors.onSurface, DarkColors.surface)
        assertReadable("dark surface variant", DarkColors.onSurfaceVariant, DarkColors.surfaceVariant)
        assertReadable("dark error", DarkColors.onError, DarkColors.error)
    }

    @Test
    fun lightThemeTextRolesMeetNormalTextContrast() {
        assertReadable("light primary", LightColors.onPrimary, LightColors.primary)
        assertReadable("light secondary", LightColors.onSecondary, LightColors.secondary)
        assertReadable("light tertiary", LightColors.onTertiary, LightColors.tertiary)
        assertReadable("light primary container", LightColors.onPrimaryContainer, LightColors.primaryContainer)
        assertReadable("light secondary container", LightColors.onSecondaryContainer, LightColors.secondaryContainer)
        assertReadable("light tertiary container", LightColors.onTertiaryContainer, LightColors.tertiaryContainer)
        assertReadable("light background", LightColors.onBackground, LightColors.background)
        assertReadable("light surface", LightColors.onSurface, LightColors.surface)
        assertReadable("light surface variant", LightColors.onSurfaceVariant, LightColors.surfaceVariant)
        assertReadable("light error", LightColors.onError, LightColors.error)
    }

    private fun assertReadable(role: String, foreground: Color, background: Color) {
        val ratio = contrastRatio(foreground, background)
        assertTrue(
            "$role contrast ratio was $ratio; expected at least $MIN_NORMAL_TEXT_CONTRAST:1",
            ratio >= MIN_NORMAL_TEXT_CONTRAST,
        )
    }

    private fun contrastRatio(foreground: Color, background: Color): Double {
        val first = relativeLuminance(foreground)
        val second = relativeLuminance(background)
        return (maxOf(first, second) + 0.05) / (minOf(first, second) + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        fun linearize(component: Float): Double {
            val value = component.toDouble()
            return if (value <= 0.04045) {
                value / 12.92
            } else {
                ((value + 0.055) / 1.055).pow(2.4)
            }
        }

        return 0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)
    }

    private companion object {
        const val MIN_NORMAL_TEXT_CONTRAST = 4.5
    }
}
