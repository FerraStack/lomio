package dev.lomio

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.lomio.data.settings.AppSettings
import dev.lomio.launch.LaunchAction
import dev.lomio.launch.LaunchIntents
import kotlinx.coroutines.flow.MutableStateFlow
import dev.lomio.ui.LomioRoot
import dev.lomio.ui.SettingsViewModel
import dev.lomio.ui.theme.LomioTheme
import dev.lomio.ui.theme.resolveDarkTheme

class MainActivity : ComponentActivity() {
  private val container
    get() = (application as LomioApp).container

  private val settingsVm: SettingsViewModel by viewModels {
    viewModelFactory { initializer { SettingsViewModel(container) } }
  }

  /** A shortcut or tile request not yet handled by the UI. */
  private val launch = MutableStateFlow<LaunchAction?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    // Not again after a configuration change: the request was handled the first time.
    if (savedInstanceState == null) launch.value = LaunchIntents.parse(intent)
    setContent {
      val pending by launch.collectAsStateWithLifecycle()
      val settings by settingsVm.settings.collectAsStateWithLifecycle()
      val s = settings ?: AppSettings()
      // The system bars' icon colour must follow the app's theme, not the system's: with "Dark" chosen
      // on a light-theme phone the clock and battery would otherwise be dark on dark.
      val dark = resolveDarkTheme(s.theme, isSystemInDarkTheme())
      DisposableEffect(dark) {
        enableEdgeToEdge(
          statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
          navigationBarStyle = SystemBarStyle.auto(NAV_LIGHT_SCRIM, NAV_DARK_SCRIM) { dark },
        )
        onDispose {}
      }
      LomioTheme(s.theme, dynamicColor = s.dynamicColor, palette = s.palette, blackBackground = s.blackBackground) {
        // The window behind the system bars (a landscape side bar, the strip the content insets
        // leave free) takes the app's background, not the system theme's: with the app theme opposite
        // to the system's, dark glyphs on a dark window or the reverse made the Home button unreadable.
        val windowBackground = MaterialTheme.colorScheme.background.toArgb()
        SideEffect { window.setBackgroundDrawable(ColorDrawable(windowBackground)) }
        LomioRoot(container, settingsVm, launch = pending, onLaunchHandled = { launch.value = null })
      }
    }
  }

  private companion object {
    // The scrims enableEdgeToEdge() uses by default, for the 3-button navigation bar.
    val NAV_LIGHT_SCRIM = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
    val NAV_DARK_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    // Handled right here; no setIntent(): getIntent() stays the launch intent (which is also
    // how ActivityScenario recognises this activity in instrumented tests).
    LaunchIntents.parse(intent)?.let { launch.value = it }
  }
}
