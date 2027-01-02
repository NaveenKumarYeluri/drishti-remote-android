package dev.drishti.remote.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import dev.drishti.remote.data.AccentColor
import dev.drishti.remote.data.ThemeMode

private data class AccentPalette(
    val lightPrimary: Color,
    val lightContainer: Color,
    val lightOnContainer: Color,
    val lightSecondary: Color,
    val darkPrimary: Color,
    val darkOnPrimary: Color,
    val darkContainer: Color,
    val darkOnContainer: Color,
    val darkSecondary: Color,
)

private fun paletteFor(accent: AccentColor): AccentPalette = when (accent) {
    AccentColor.Neel -> AccentPalette(
        lightPrimary = Color(0xFF4F46E5),
        lightContainer = Color(0xFFE0E7FF),
        lightOnContainer = Color(0xFF1E1B4B),
        lightSecondary = Color(0xFF7C3AED),
        darkPrimary = Color(0xFFA5B4FC),
        darkOnPrimary = Color(0xFF1E1B4B),
        darkContainer = Color(0xFF3730A3),
        darkOnContainer = Color(0xFFE0E7FF),
        darkSecondary = Color(0xFFC4B5FD),
    )

    AccentColor.Aasmani -> AccentPalette(
        lightPrimary = Color(0xFF2563EB),
        lightContainer = Color(0xFFDBEAFE),
        lightOnContainer = Color(0xFF1E3A8A),
        lightSecondary = Color(0xFF0284C7),
        darkPrimary = Color(0xFF93C5FD),
        darkOnPrimary = Color(0xFF172554),
        darkContainer = Color(0xFF1D4ED8),
        darkOnContainer = Color(0xFFDBEAFE),
        darkSecondary = Color(0xFF7DD3FC),
    )

    AccentColor.Firozi -> AccentPalette(
        lightPrimary = Color(0xFF0D9488),
        lightContainer = Color(0xFFCCFBF1),
        lightOnContainer = Color(0xFF134E4A),
        lightSecondary = Color(0xFF0891B2),
        darkPrimary = Color(0xFF5EEAD4),
        darkOnPrimary = Color(0xFF042F2E),
        darkContainer = Color(0xFF0F766E),
        darkOnContainer = Color(0xFFCCFBF1),
        darkSecondary = Color(0xFF67E8F9),
    )

    AccentColor.Panna -> AccentPalette(
        lightPrimary = Color(0xFF059669),
        lightContainer = Color(0xFFD1FAE5),
        lightOnContainer = Color(0xFF064E3B),
        lightSecondary = Color(0xFF0D9488),
        darkPrimary = Color(0xFF6EE7B7),
        darkOnPrimary = Color(0xFF022C22),
        darkContainer = Color(0xFF047857),
        darkOnContainer = Color(0xFFD1FAE5),
        darkSecondary = Color(0xFF5EEAD4),
    )

    AccentColor.Gulab -> AccentPalette(
        lightPrimary = Color(0xFFE11D48),
        lightContainer = Color(0xFFFFE4E6),
        lightOnContainer = Color(0xFF881337),
        lightSecondary = Color(0xFFDB2777),
        darkPrimary = Color(0xFFFDA4AF),
        darkOnPrimary = Color(0xFF4C0519),
        darkContainer = Color(0xFFBE123C),
        darkOnContainer = Color(0xFFFFE4E6),
        darkSecondary = Color(0xFFF9A8D4),
    )

    AccentColor.Kesari -> AccentPalette(
        lightPrimary = Color(0xFFD97706),
        lightContainer = Color(0xFFFEF3C7),
        lightOnContainer = Color(0xFF78350F),
        lightSecondary = Color(0xFFEA580C),
        darkPrimary = Color(0xFFFCD34D),
        darkOnPrimary = Color(0xFF451A03),
        darkContainer = Color(0xFFB45309),
        darkOnContainer = Color(0xFFFEF3C7),
        darkSecondary = Color(0xFFFDBA74),
    )
}

private fun lightColorsFor(accent: AccentColor): ColorScheme {
    val p = paletteFor(accent)
    return lightColorScheme(
        primary = p.lightPrimary,
        onPrimary = Color.White,
        primaryContainer = p.lightContainer,
        onPrimaryContainer = p.lightOnContainer,
        secondary = p.lightSecondary,
        onSecondary = Color.White,
        secondaryContainer = p.lightContainer,
        onSecondaryContainer = p.lightOnContainer,
        tertiary = Color(0xFF0284C7),
        onTertiary = Color.White,
        background = Color(0xFFF8FAFC),
        onBackground = Color(0xFF0F172A),
        surface = Color(0xFFF8FAFC),
        onSurface = Color(0xFF0F172A),
        surfaceVariant = Color(0xFFEEF2FF),
        onSurfaceVariant = Color(0xFF475569),
        outline = Color(0xFF94A3B8),
        outlineVariant = Color(0xFFE2E8F0),
    )
}

private fun darkColorsFor(accent: AccentColor): ColorScheme {
    val p = paletteFor(accent)
    return darkColorScheme(
        primary = p.darkPrimary,
        onPrimary = p.darkOnPrimary,
        primaryContainer = p.darkContainer,
        onPrimaryContainer = p.darkOnContainer,
        secondary = p.darkSecondary,
        onSecondary = p.darkOnPrimary,
        secondaryContainer = p.darkContainer,
        onSecondaryContainer = p.darkOnContainer,
        tertiary = Color(0xFF7DD3FC),
        onTertiary = Color(0xFF082F49),
        background = Color(0xFF0B1020),
        onBackground = Color(0xFFE2E8F0),
        surface = Color(0xFF0B1020),
        onSurface = Color(0xFFE2E8F0),
        surfaceVariant = Color(0xFF1E293B),
        onSurfaceVariant = Color(0xFFCBD5E1),
        outline = Color(0xFF64748B),
        outlineVariant = Color(0xFF1E293B),
    )
}

/**
 * Drishti Material 3 theme. Follows the selected [themeMode] (System by default) and uses
 * Android 12+ dynamic color when enabled; falls back to the selected [accentColor] preset.
 */
@Composable
fun DrishtiTheme(
    themeMode: ThemeMode = ThemeMode.System,
    dynamicColor: Boolean = true,
    accentColor: AccentColor = AccentColor.Neel,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> darkColorsFor(accentColor)
        else -> lightColorsFor(accentColor)
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = DrishtiTypography,
        content = content,
    )
}
