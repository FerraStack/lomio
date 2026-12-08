package dev.lomio.ui

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import dev.lomio.R
import dev.lomio.data.settings.ThemeMode
import dev.lomio.domain.ExitNotice
import dev.lomio.domain.ExitNoticeController
import dev.lomio.domain.ExitReasons
import dev.lomio.domain.ExitRecord
import dev.lomio.ui.chat.ChatActions
import dev.lomio.ui.chat.ChatScreen
import dev.lomio.ui.chat.ChatUiState
import dev.lomio.ui.onboarding.OnboardingActions
import dev.lomio.ui.onboarding.OnboardingScreen
import dev.lomio.ui.onboarding.OnboardingUiState
import dev.lomio.ui.theme.LomioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The exit notice and the first run: the app reads its exit history on the first foreground, which
 * can be while it is still loading its settings or in onboarding. Neither draws the notice, so
 * neither may use it up. The root's own phase rule, the real chat screen and the real controller.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ExitNoticeOnboardingTest {
  @get:Rule val compose = createComposeRule()

  private val context: Context = ApplicationProvider.getApplicationContext()
  private val prefs get() = context.getSharedPreferences("exit_notice_onboarding_test", Context.MODE_PRIVATE)
  private val crash = ExitRecord(1_800_000_000_000L, ExitReasons.REASON_CRASH_NATIVE, pid = 9)

  @Before
  fun clean() {
    prefs.edit().clear().commit()
    ExitNoticeController(prefs, { emptyList() }).checkOnce() // the baseline
  }

  /** What a process started now would show: it reads the stored state and draws nothing. */
  private fun nextLaunchWouldShow() = ExitNoticeController(prefs, { listOf(crash) }).also { it.checkOnce() }.notice.value

  @Test
  fun loadingAndOnboardingLeaveTheNoticeUnusedAndTheChatMarksItWhenItDrawsIt() {
    val controller = ExitNoticeController(prefs, { listOf(crash) }).also { it.checkOnce() }
    var phase by mutableStateOf(rootPhase(onboardingDone = null, hasModels = null, onboardingStarted = false))
    compose.setContent {
      CompositionLocalProvider(LocalInspectionMode provides true) {
        LomioTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
          val notice by controller.notice.collectAsState()
          if (phase == RootPhase.ONBOARDING) {
            OnboardingScreen(OnboardingUiState(), OnboardingActions())
          } else {
            ChatScreen(ChatUiState(exitNotice = notice).drawnIn(phase), ChatActions(onExitNoticeShown = controller::markShown))
          }
        }
      }
    }
    val text = context.getString(R.string.exit_notice_native_crash)

    compose.waitForIdle()
    compose.onNodeWithText(text).assertDoesNotExist()
    assertEquals(ExitNotice.NATIVE_CRASH, nextLaunchWouldShow())

    phase = rootPhase(onboardingDone = false, hasModels = false, onboardingStarted = false)
    compose.waitForIdle()
    compose.onNodeWithText(text).assertDoesNotExist()
    assertEquals(ExitNotice.NATIVE_CRASH, nextLaunchWouldShow())

    phase = rootPhase(onboardingDone = true, hasModels = false, onboardingStarted = false)
    compose.waitForIdle()
    compose.onNodeWithText(text).assertExists()
    assertNull("drawn once, it is handled", nextLaunchWouldShow())
  }

  @Test
  fun thePhaseRuleKeepsOnboardingUpOnlyOnAFirstRun() {
    assertEquals(RootPhase.LOADING, rootPhase(null, true, false))
    assertEquals(RootPhase.LOADING, rootPhase(false, null, false))
    assertEquals(RootPhase.ONBOARDING, rootPhase(false, false, false))
    assertEquals(RootPhase.ONBOARDING, rootPhase(false, true, true))
    assertEquals(RootPhase.APP, rootPhase(false, true, false))
    assertEquals(RootPhase.APP, rootPhase(true, null, false))
  }
}
