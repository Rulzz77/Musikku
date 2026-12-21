package com.music.bitchord.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppFont
import com.music.bitchord.data.settings.ThemeMode

// Apple Music's signature red. No longer the primary accent, but kept for the
// spots (Replay's rank badge) that want that specific red regardless of theme.
val AccentRed = Color(0xFFFA2D48)

internal val DarkColors = darkColorScheme(
    // Midnight Silver: restrained silver-sage accents over deep charcoal surfaces.
    primary = Color(0xFF8D9A94),
    onPrimary = Color(0xFF151B18),
    primaryContainer = Color(0xFF34413B),
    onPrimaryContainer = Color(0xFFDCE3DE),
    secondary = Color(0xFFA8B2AC),
    onSecondary = Color(0xFF202824),
    secondaryContainer = Color(0xFF303A35),
    onSecondaryContainer = Color(0xFFE0E6E2),
    tertiary = Color(0xFFC5CFC9),
    onTertiary = Color(0xFF202824),
    tertiaryContainer = Color(0xFF414B45),
    onTertiaryContainer = Color(0xFFE5EAE7),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    background = Color(0xFF111512),
    onBackground = Color(0xFFE9ECE8),
    surface = Color(0xFF191F1C),
    onSurface = Color(0xFFE9ECE8),
    surfaceVariant = Color(0xFF252D29),
    onSurfaceVariant = Color(0xFFC0C9C3),
    outline = Color(0xFF65716A),
    outlineVariant = Color(0xFF3D4741),
    inverseSurface = Color(0xFFE9ECE8),
    inverseOnSurface = Color(0xFF222925),
    inversePrimary = Color(0xFF526159),
)

internal val LightColors = lightColorScheme(
    // A matching cool silver-gray appearance for users who prefer Light mode.
    primary = Color(0xFF5E6D64),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE3DE),
    onPrimaryContainer = Color(0xFF1B2520),
    secondary = Color(0xFF68776F),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE1E7E3),
    onSecondaryContainer = Color(0xFF222D27),
    tertiary = Color(0xFF68776F), // White label text now meets normal-text contrast.
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE8ECE9),
    onTertiaryContainer = Color(0xFF252E29),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    background = Color(0xFFF3F5F3),
    onBackground = Color(0xFF1C2420),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1C2420),
    surfaceVariant = Color(0xFFE7EBE8),
    onSurfaceVariant = Color(0xFF4F5C55),
    outline = Color(0xFFCBD3CE),
    outlineVariant = Color(0xFFDCE2DE),
    inverseSurface = Color(0xFF29332D),
    inverseOnSurface = Color(0xFFE9ECE8),
    inversePrimary = Color(0xFF8D9A94),
)

/** A softer rose palette with the same deep surfaces as the standard dark theme. */
private val PinkColors = darkColorScheme(
    primary = Color(0xFFFF83B5),
    onPrimary = Color(0xFF4B102A),
    primaryContainer = Color(0xFF6B2C47),
    onPrimaryContainer = Color(0xFFFFD9E7),
    secondary = Color(0xFFE7B3C9),
    onSecondary = Color(0xFF3D1D2B),
    secondaryContainer = Color(0xFF563344),
    onSecondaryContainer = Color(0xFFFFD9E7),
    tertiary = Color(0xFFD8B5FF),
    onTertiary = Color(0xFF35134E),
    tertiaryContainer = Color(0xFF50316B),
    onTertiaryContainer = Color(0xFFF0DCFF),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    background = Color(0xFF130B11),
    onBackground = Color(0xFFFFF0F5),
    surface = Color(0xFF1C121A),
    onSurface = Color(0xFFFFF0F5),
    surfaceVariant = Color(0xFF34232F),
    onSurfaceVariant = Color(0xFFD7B8C8),
    outline = Color(0xFF805B70),
    outlineVariant = Color(0xFF513A48),
    inverseSurface = Color(0xFFF3E5EC),
    inverseOnSurface = Color(0xFF33242D),
    inversePrimary = Color(0xFF9D315D),
)

/** Pink is a dark appearance; System follows Android while Light and Dark are explicit. */
internal fun resolveDarkTheme(mode: ThemeMode, systemDarkTheme: Boolean): Boolean = when (mode) {
    ThemeMode.SYSTEM -> systemDarkTheme
    ThemeMode.LIGHT -> false
    ThemeMode.DARK, ThemeMode.PINK -> true
}

/** System sans-serif remains the default and preserves the historic preference. */
val SFProDisplay = FontFamily.SansSerif

/*
 * Legacy keeps its original type scale and spacing, but uses the system family.
 */
val SFProDisplayLegacy = FontFamily.SansSerif

// Offline, bundled variable fonts from Google Fonts (SIL Open Font License 1.1).
private val InterFontFamily = FontFamily(
    Font(R.font.inter_variable, FontWeight.Normal),
    Font(R.font.inter_variable, FontWeight.Medium),
    Font(R.font.inter_variable, FontWeight.SemiBold),
    Font(R.font.inter_variable, FontWeight.Bold),
)
private val ManropeFontFamily = FontFamily(
    Font(R.font.manrope_variable, FontWeight.Normal),
    Font(R.font.manrope_variable, FontWeight.Medium),
    Font(R.font.manrope_variable, FontWeight.SemiBold),
    Font(R.font.manrope_variable, FontWeight.Bold),
    Font(R.font.manrope_variable, FontWeight.ExtraBold),
)

// The default type scale, retained after replacing the bundled font with system sans-serif.
private val BitChordTypography = Typography(
    displayLarge = TextStyle(fontWeight = FontWeight.W800, fontSize = 34.sp, letterSpacing = (-0.65).sp, lineHeight = 40.sp),
    displayMedium = TextStyle(fontWeight = FontWeight.W800, fontSize = 30.sp, letterSpacing = (-0.45).sp, lineHeight = 36.sp),
    displaySmall = TextStyle(fontWeight = FontWeight.W700, fontSize = 26.sp, letterSpacing = (-0.3).sp, lineHeight = 32.sp),
    headlineLarge = TextStyle(fontWeight = FontWeight.W800, fontSize = 28.sp, letterSpacing = (-0.45).sp, lineHeight = 34.sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.W700, fontSize = 22.sp, letterSpacing = (-0.2).sp, lineHeight = 28.sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.W700, fontSize = 20.sp, letterSpacing = (-0.15).sp, lineHeight = 26.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.W700, fontSize = 19.sp, letterSpacing = (-0.1).sp, lineHeight = 24.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.W600, fontSize = 16.sp, letterSpacing = 0.05.sp, lineHeight = 21.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.W600, fontSize = 14.sp, letterSpacing = 0.1.sp, lineHeight = 19.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.W400, fontSize = 16.sp, letterSpacing = 0.1.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.W400, fontSize = 14.sp, letterSpacing = 0.15.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.W400, fontSize = 12.sp, letterSpacing = 0.2.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.W600, fontSize = 14.sp, letterSpacing = 0.15.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.W600, fontSize = 12.sp, letterSpacing = 0.3.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.W600, fontSize = 11.sp, letterSpacing = 0.35.sp, lineHeight = 14.sp),
).withFamily(SFProDisplay)

// Heavy, tight typography — the original scale [AppFont.LEGACY] restores.
private val LegacyTypography = Typography(
    displayLarge = TextStyle(fontWeight = FontWeight.W800, fontSize = 34.sp, letterSpacing = (-0.8).sp),
    headlineLarge = TextStyle(fontWeight = FontWeight.W800, fontSize = 30.sp, letterSpacing = (-0.7).sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.W700, fontSize = 22.sp, letterSpacing = (-0.4).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.W700, fontSize = 20.sp, letterSpacing = (-0.3).sp),
    titleMedium = TextStyle(fontWeight = FontWeight.W600, fontSize = 16.sp, letterSpacing = (-0.2).sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.W400, fontSize = 16.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.W400, fontSize = 14.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.W600, fontSize = 12.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.W600, fontSize = 11.sp),
).withFamily(SFProDisplayLegacy)

/** Applies [family] to every style in the scale, so nothing is left on Roboto. */
private fun Typography.withFamily(family: FontFamily) = Typography(
    displayLarge = displayLarge.copy(fontFamily = family),
    displayMedium = displayMedium.copy(fontFamily = family),
    displaySmall = displaySmall.copy(fontFamily = family),
    headlineLarge = headlineLarge.copy(fontFamily = family),
    headlineMedium = headlineMedium.copy(fontFamily = family),
    headlineSmall = headlineSmall.copy(fontFamily = family),
    titleLarge = titleLarge.copy(fontFamily = family),
    titleMedium = titleMedium.copy(fontFamily = family),
    titleSmall = titleSmall.copy(fontFamily = family),
    bodyLarge = bodyLarge.copy(fontFamily = family),
    bodyMedium = bodyMedium.copy(fontFamily = family),
    bodySmall = bodySmall.copy(fontFamily = family),
    labelLarge = labelLarge.copy(fontFamily = family),
    labelMedium = labelMedium.copy(fontFamily = family),
    labelSmall = labelSmall.copy(fontFamily = family),
)

/** Returns the real face selected in Settings, also used by the live preview. */
fun AppFont.composeFontFamily(): FontFamily = when (this) {
    AppFont.DEFAULT, AppFont.LEGACY -> FontFamily.SansSerif
    AppFont.INTER -> InterFontFamily
    AppFont.MANROPE -> ManropeFontFamily
}

@Composable
fun BitChordTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    font: AppFont = AppFont.DEFAULT,
    pinkTheme: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        pinkTheme -> PinkColors
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = when (font) {
            AppFont.DEFAULT -> BitChordTypography
            AppFont.LEGACY -> LegacyTypography
            AppFont.INTER -> BitChordTypography.withFamily(InterFontFamily)
            AppFont.MANROPE -> BitChordTypography.withFamily(ManropeFontFamily)
        },
    ) {
        // Main pages are drawn over the window background rather than inside a
        // Surface. Give unstyled Text and Icon content the matching foreground
        // instead of the platform default, which can disappear on Dark/Pink.
        CompositionLocalProvider(
            LocalContentColor provides colorScheme.onBackground,
            content = content,
        )
    }
}

/**
 * Draws the status and navigation bar glyphs dark or light.
 *
 * `enableEdgeToEdge()` decides this from the *system* dark-mode setting, which
 * is the wrong input the moment the in-app theme disagrees with it: Light theme
 * on a phone in dark mode left white icons on a white bar, invisible. The bars
 * have to follow the content the app is actually painting. The player supplies
 * its own stable light-icon value and paints contrast behind it; every other
 * surface follows the theme. Hence a parameter rather than reading it here.
 */
@Composable
fun SystemBarIcons(dark: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    val window = findWindow(view) ?: return
    SideEffect {
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = dark
            isAppearanceLightNavigationBars = dark
        }
    }
}

