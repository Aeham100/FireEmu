package com.fireemu.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.fireemu.core.settings.ThemeMode

/**
 * Material 3 Expressive theme for FireEmu.
 *
 * Brand palette: a deep flame orange primary on warm neutrals, tuned for
 * both light and dark system themes. Expressive motion (spring-based
 * MotionScheme) is used for shared-element and container motion.
 */

private val LightScheme = lightColorScheme(
    primary = Color(0xFF9A3B00),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDBCB),
    onPrimaryContainer = Color(0xFF331100),
    secondary = Color(0xFF7A4A2B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDBC3),
    onSecondaryContainer = Color(0xFF2C1503),
    tertiary = Color(0xFF5F6227),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE2E9B9),
    onTertiaryContainer = Color(0xFF1B1E00),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFFF8F4),
    onBackground = Color(0xFF211A14),
    surface = Color(0xFFFFF8F4),
    onSurface = Color(0xFF211A14),
    surfaceVariant = Color(0xFFF3DED2),
    onSurfaceVariant = Color(0xFF524439),
    outline = Color(0xFF857366),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFFFBF7),
    surfaceContainer = Color(0xFFFAEEE6),
    surfaceContainerHigh = Color(0xFFF4E8DE),
    surfaceContainerHighest = Color(0xFFEEE1D7)
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFFFB27D),
    onPrimary = Color(0xFF552100),
    primaryContainer = Color(0xFF7A3400),
    onPrimaryContainer = Color(0xFFFFDBCB),
    secondary = Color(0xFFFFBD96),
    onSecondary = Color(0xFF452A08),
    secondaryContainer = Color(0xFF5E3F21),
    onSecondaryContainer = Color(0xFFFFDBC3),
    tertiary = Color(0xFFC6CF8E),
    onTertiary = Color(0xFF2E3304),
    tertiaryContainer = Color(0xFF474C17),
    onTertiaryContainer = Color(0xFFE2E9B9),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF18110C),
    onBackground = Color(0xFFEEE1D7),
    surface = Color(0xFF18110C),
    onSurface = Color(0xFFEEE1D7),
    surfaceVariant = Color(0xFF524439),
    onSurfaceVariant = Color(0xFFD6C3B7),
    outline = Color(0xFF9E8D80),
    surfaceContainerLowest = Color(0xFF100A06),
    surfaceContainerLow = Color(0xFF211A14),
    surfaceContainer = Color(0xFF281E17),
    surfaceContainerHigh = Color(0xFF33281F),
    surfaceContainerHighest = Color(0xFF3E3229)
)

@Composable
fun FireEmuTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        motionScheme = MotionScheme.expressive(),
        content = content
    )
}
