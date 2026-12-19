package dev.lomio.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.lomio.data.settings.Palette
import dev.lomio.ui.theme.scheme
import dev.lomio.ui.theme.withBlackBackground
import dev.lomio.data.settings.ThemeMode
import dev.lomio.ui.theme.resolveDarkTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The status/navigation bar icon colour is derived from this (UI audit UI-03): it must follow
 * the app's own theme choice, not only the system's.
 */
class ThemeModeTest {
  @Test
  fun paletteTextRemainsReadableOnLightDarkAndBlackSurfaces() {
    fun legible(a: Color, b: Color) {
      val light = maxOf(a.luminance(), b.luminance())
      val dark = minOf(a.luminance(), b.luminance())
      assertTrue("$a against $b", (light + 0.05f) / (dark + 0.05f) >= 4.5f)
    }
    for (palette in Palette.entries) {
      for (s in listOf(palette.scheme(false), palette.scheme(true), palette.scheme(true).withBlackBackground(true))) {
        legible(s.primary, s.surface)
        legible(s.onPrimary, s.primary)
        legible(s.onPrimaryContainer, s.primaryContainer)
        legible(s.onSecondaryContainer, s.secondaryContainer)
        legible(s.onSurface, s.surfaceContainerHigh)
        legible(s.onSurfaceVariant, s.surfaceVariant)
      }
      assertTrue(palette.scheme(true).withBlackBackground(true).surface == Color.Black)
    }
  }

  @Test
  fun systemModeFollowsTheSystem() {
    assertTrue(resolveDarkTheme(ThemeMode.SYSTEM, systemDark = true))
    assertFalse(resolveDarkTheme(ThemeMode.SYSTEM, systemDark = false))
  }

  @Test
  fun explicitChoiceWinsOverTheSystem() {
    assertTrue(resolveDarkTheme(ThemeMode.DARK, systemDark = false))
    assertFalse(resolveDarkTheme(ThemeMode.LIGHT, systemDark = true))
  }
}
