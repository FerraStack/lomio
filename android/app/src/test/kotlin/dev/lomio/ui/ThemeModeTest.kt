package dev.lomio.ui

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
