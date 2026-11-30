package com.music.bitchord.ui.theme

import com.music.bitchord.data.settings.ThemeMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeModeTest {

    @Test
    fun systemThemeFollowsDeviceAppearance() {
        assertTrue(resolveDarkTheme(ThemeMode.SYSTEM, systemDarkTheme = true))
        assertFalse(resolveDarkTheme(ThemeMode.SYSTEM, systemDarkTheme = false))
    }

    @Test
    fun lightAndDarkThemesIgnoreDeviceAppearance() {
        assertFalse(resolveDarkTheme(ThemeMode.LIGHT, systemDarkTheme = true))
        assertFalse(resolveDarkTheme(ThemeMode.LIGHT, systemDarkTheme = false))
        assertTrue(resolveDarkTheme(ThemeMode.DARK, systemDarkTheme = true))
        assertTrue(resolveDarkTheme(ThemeMode.DARK, systemDarkTheme = false))
    }

    @Test
    fun pinkThemeUsesDarkSurfacesRegardlessOfDeviceAppearance() {
        assertTrue(resolveDarkTheme(ThemeMode.PINK, systemDarkTheme = true))
        assertTrue(resolveDarkTheme(ThemeMode.PINK, systemDarkTheme = false))
        assertTrue(ThemeMode.entries.contains(ThemeMode.PINK))
    }
}
