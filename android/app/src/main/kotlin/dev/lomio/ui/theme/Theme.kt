package dev.lomio.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import dev.lomio.data.settings.Palette
import dev.lomio.data.settings.ThemeMode

// One accent color (RESEARCH.md §9): Material 3 tonal scheme from teal seed #006A6A. Every
// role is set so nothing falls back to the library's purple baseline.
internal val LightScheme =
  lightColorScheme(
    primary = Color(0xFF006A6A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF9CF1F0),
    onPrimaryContainer = Color(0xFF002020),
    secondary = Color(0xFF4A6363),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCCE8E7),
    onSecondaryContainer = Color(0xFF051F1F),
    tertiary = Color(0xFF4B607C),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD3E4FF),
    onTertiaryContainer = Color(0xFF041C35),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF9FAFC),
    onBackground = Color(0xFF1A212B),
    surface = Color(0xFFF9FAFC),
    onSurface = Color(0xFF1A212B),
    surfaceVariant = Color(0xFFDAE5E4),
    onSurfaceVariant = Color(0xFF3F4948),
    outline = Color(0xFF6F7979),
    outlineVariant = Color(0xFFBEC9C8),
    inverseSurface = Color(0xFF2B3231),
    inverseOnSurface = Color(0xFFECF2F1),
    inversePrimary = Color(0xFF80D5D4),
    surfaceTint = Color(0xFF006A6A),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEEF2F6),
    surfaceContainer = Color(0xFFE6EDF3),
    surfaceContainerHigh = Color(0xFFE0E7EF),
    surfaceContainerHighest = Color(0xFFE0E6EE),
    surfaceDim = Color(0xFFD5DBDA),
    surfaceBright = Color(0xFFF9FAFC),
  )

internal val DarkScheme =
  darkColorScheme(
    primary = Color(0xFF80D5D4),
    onPrimary = Color(0xFF003737),
    primaryContainer = Color(0xFF004F4F),
    onPrimaryContainer = Color(0xFF9CF1F0),
    secondary = Color(0xFFB0CCCB),
    onSecondary = Color(0xFF1B3534),
    secondaryContainer = Color(0xFF324B4B),
    onSecondaryContainer = Color(0xFFCCE8E7),
    tertiary = Color(0xFFB3C8E8),
    onTertiary = Color(0xFF1C314B),
    tertiaryContainer = Color(0xFF334863),
    onTertiaryContainer = Color(0xFFD3E4FF),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF10141B),
    onBackground = Color(0xFFE0E6EE),
    surface = Color(0xFF10141B),
    onSurface = Color(0xFFE0E6EE),
    surfaceVariant = Color(0xFF3F4948),
    onSurfaceVariant = Color(0xFFBEC9C8),
    outline = Color(0xFF889392),
    outlineVariant = Color(0xFF3F4948),
    inverseSurface = Color(0xFFE0E6EE),
    inverseOnSurface = Color(0xFF2B3231),
    inversePrimary = Color(0xFF006A6A),
    surfaceTint = Color(0xFF80D5D4),
    surfaceContainerLowest = Color(0xFF0B0F15),
    surfaceContainerLow = Color(0xFF1A212B),
    surfaceContainer = Color(0xFF202935),
    surfaceContainerHigh = Color(0xFF272F3B),
    surfaceContainerHighest = Color(0xFF313A47),
    surfaceDim = Color(0xFF10141B),
    surfaceBright = Color(0xFF343A3A),
  )

/** Whether the app draws dark: the user's choice, or the system's when set to follow it. */
fun resolveDarkTheme(themeMode: ThemeMode, systemDark: Boolean): Boolean =
  when (themeMode) {
    ThemeMode.SYSTEM -> systemDark
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
  }

@Composable
fun LomioTheme(
  themeMode: ThemeMode = ThemeMode.SYSTEM,
  dynamicColor: Boolean = true,
  palette: Palette = Palette.LAGOON,
  blackBackground: Boolean = false,
  content: @Composable () -> Unit,
) {
  val dark = resolveDarkTheme(themeMode, isSystemInDarkTheme())
  val colors =
    when {
      dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
        val ctx = LocalContext.current
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
      }
      else -> palette.scheme(dark)
    }
  MaterialTheme(colorScheme = colors.withBlackBackground(dark && blackBackground), content = content)
}
