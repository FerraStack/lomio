package dev.lomio

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.data.db.MessageRole
import dev.lomio.data.db.MessageStatus
import dev.lomio.data.settings.ThemeMode
import dev.lomio.domain.UiMessage
import dev.lomio.launch.LaunchIntents
import dev.lomio.ui.chat.ChatActions
import dev.lomio.ui.chat.ChatScreen
import dev.lomio.ui.chat.ChatUiState
import dev.lomio.ui.chat.ModelStatus
import dev.lomio.ui.theme.LomioTheme
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Captures real system bars and IME in the API 35 CI emulator. */
@RunWith(AndroidJUnit4::class)
class UiAuditDeviceTest {
  @get:Rule val compose = createAndroidComposeRule<MainActivity>()

  private val app get() = compose.activity.application as LomioApp

  @Test
  fun cancelAndSameActivityShortcutKeepBothChats() {
    val c = app.container
    val previous = runBlocking { c.settings.current() }
    val (a, b) = runBlocking {
      c.settings.update { it.copy(onboardingDone = true) }
      c.chats.create(modelId = null, title = "Orchard plan A").also {
        c.chats.addMessage(it.id, MessageRole.USER, "Plant pears by the gate.")
      } to c.chats.create(modelId = null, title = "Orchard plan B").also {
        c.chats.addMessage(it.id, MessageRole.USER, "Plant plums by the fence.")
        c.chats.setPinned(it.id, true)
      }
    }
    try {
      openChat(a.id)
      waitForText("Plant pears by the gate.")
      openDelete()
      compose.onNodeWithText("Cancel").performClick()
      compose.onNodeWithText("Delete chat?").assertDoesNotExist()

      openDelete()
      // Same intent and flags as the pinned shortcut, delivered to the already running activity.
      val activity = compose.activity
      openChat(b.id)
      waitForText("Plant plums by the fence.")
      assertTrue(activity === compose.activity)
      compose.onNodeWithText("Delete chat?").assertDoesNotExist()
      val existing = runBlocking { c.chats.observeHistory("").first().map { it.id } }
      assertTrue(a.id in existing && b.id in existing)
    } finally {
      runBlocking {
        c.chats.delete(a.id)
        c.chats.delete(b.id)
        c.settings.update { it.copy(onboardingDone = previous.onboardingDone) }
      }
    }
  }

  @Test
  fun drawerSearchWithImeAndRotationWithOppositeSystemTheme() {
    val c = app.container
    val previous = runBlocking { c.settings.current() }
    val history = runBlocking {
      c.settings.update { it.copy(onboardingDone = true, dynamicColor = false) }
      c.chats.create(modelId = null, title = "Orchard notes").also {
        c.chats.addMessage(it.id, MessageRole.USER, "Plant a pear tree.")
      }
    }
    val initialNight = E2eShots.shell("cmd uimode night").trim().substringAfterLast(' ')
    withDeviceControls {
      try {
        for (dark in listOf(false, true)) {
          val theme = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
          val suffix = if (dark) "dark" else "light"
          runBlocking { c.settings.update { it.copy(theme = theme) } }
          E2eShots.shell("cmd uimode night ${if (dark) "no" else "yes"}")
          val opposite = if (dark) Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
          compose.waitUntil(10_000) { (compose.activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == opposite }
          setNavigation(if (dark) "gestural" else "threebutton")
          rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
          openChat(history.id)
          waitForText("Plant a pear tree.")
          val drawer = compose.onNodeWithTag("drawer_viewport")
          compose.onNodeWithContentDescription("Open menu").performClick()
          drawer.performScrollToNode(hasText("Settings"))
          compose.onNodeWithText("Settings").performClick()
          waitForText("Show generation stats")

          val beforeRotation = compose.activity
          rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
          assertNotSame(beforeRotation, compose.activity)
          compose.onNodeWithText("Show generation stats").assertExists()
          val activity = compose.activity
          val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
          assertEquals(!dark, controller.isAppearanceLightStatusBars)
          assertEquals(!dark, controller.isAppearanceLightNavigationBars)
          E2eShots.capture("e2e_audit_settings_rotated_$suffix")

          compose.onNodeWithContentDescription("Open menu").performClick()
          drawer.performScrollToNode(hasTestTag("drawer_search_input"))
          val search = compose.onNodeWithTag("drawer_search_input")
          search.assertIsDisplayed().performClick()
          awaitIme(true)
          search.performTextReplacement("Orchard")
          val result = hasText("Orchard notes")
          drawer.performScrollToNode(result)
          compose.onNode(result).assertIsDisplayed()
          assertTrue("the keyboard closed before the result could be selected", insets().isVisible(WindowInsetsCompat.Type.ime()))
          E2eShots.capture("e2e_audit_drawer_ime_$suffix")
          compose.onNode(result).performClick()
          waitForText("Plant a pear tree.")
          dismissIme()
        }
      } finally {
        if (initialNight in listOf("yes", "no", "auto")) E2eShots.shell("cmd uimode night $initialNight")
        runBlocking {
          c.chats.delete(history.id)
          c.settings.update { it.copy(theme = previous.theme, dynamicColor = previous.dynamicColor, onboardingDone = previous.onboardingDone) }
        }
      }
    }
  }

  @Test
  fun composerAndErrorAvoidTheKeyboardAndSystemBars() = withDeviceControls {
    for (navigation in listOf("threebutton", "gestural")) {
      setNavigation(navigation)
      rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
      for (dark in listOf(false, true)) {
        val suffix = if (dark) "dark" else "light"
        val state = mutableStateOf(streaming)
        // A stable streaming frame and controlled failure let CI exercise all inset combinations
        // without depending on token timing. EndToEndChatTest still runs the real inference path.
        showChat(dark) { state.value }
        for (ime in listOf(false, true)) {
          compose.runOnIdle { state.value = streaming }
          compose.onNodeWithContentDescription("Stop").assertIsDisplayed()
          if (ime) {
            compose.onNode(hasSetTextAction() and hasText("Message")).performClick()
          }
          awaitIme(ime)
          assertComposerInsets()
          val mode = if (ime) "ime" else "closed"
          E2eShots.capture("e2e_audit_streaming_${navigation}_${mode}_$suffix")

          compose.runOnIdle { state.value = streaming.copy(isGenerating = false, error = ERROR, messages = emptyList()) }
          val snackbar = compose.onNodeWithText(ERROR)
          snackbar.assertIsDisplayed()
          val controls = compose.onNodeWithTag("composer_controls").fetchSemanticsNode().boundsInRoot
          assertTrue("error snackbar overlaps the composer", snackbar.fetchSemanticsNode().boundsInRoot.bottom <= controls.top)
          assertComposerInsets()
          E2eShots.capture("e2e_audit_error_${navigation}_${mode}_$suffix")
        }
        dismissIme()
      }
    }

    setNavigation("threebutton")
    rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
    for (dark in listOf(false, true)) {
      val suffix = if (dark) "dark" else "light"
      showChat(dark) { streaming }
      val nav = insets().getInsets(WindowInsetsCompat.Type.navigationBars())
      assertTrue("expected a side navigation bar in landscape", nav.left > 0 || nav.right > 0)
      assertComposerInsets()
      E2eShots.capture("e2e_audit_composer_side_navigation_$suffix")
    }
  }

  private fun showChat(dark: Boolean, state: () -> ChatUiState) {
    val activity = compose.activity
    val theme = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
    compose.runOnIdle {
      val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
      controller.isAppearanceLightStatusBars = !dark
      controller.isAppearanceLightNavigationBars = !dark
      activity.setContent {
        LomioTheme(themeMode = theme, dynamicColor = false) { ChatScreen(state(), ChatActions()) }
      }
    }
  }

  private fun openChat(id: String) {
    val activity = compose.activity
    activity.startActivity(LaunchIntents.openChat(activity, id))
  }

  private fun openDelete() {
    compose.onNodeWithContentDescription("More").performClick()
    compose.onNodeWithText("Delete").performClick()
    compose.onNodeWithText("Delete chat?").assertIsDisplayed()
  }

  private fun waitForText(text: String) =
    compose.waitUntil(10_000) { compose.onNodeWithText(text).isDisplayed() }

  private fun rotate(request: Int, expected: Int) {
    compose.activityRule.scenario.onActivity { it.requestedOrientation = request }
    compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == expected }
    compose.waitForIdle()
  }

  private fun setNavigation(mode: String) {
    val overlay = "com.android.internal.systemui.navbar.$mode"
    E2eShots.shell("cmd overlay enable-exclusive --category $overlay")
    compose.waitUntil(10_000) { E2eShots.shell("cmd overlay list android").lineSequence().any { it.trim() == "[x] $overlay" } }
    compose.waitForIdle()
  }

  private fun insets(): WindowInsetsCompat {
    val activity = compose.activity
    return compose.runOnIdle { checkNotNull(ViewCompat.getRootWindowInsets(activity.window.decorView)) }
  }

  private fun awaitIme(visible: Boolean) =
    compose.waitUntil(10_000) { insets().isVisible(WindowInsetsCompat.Type.ime()) == visible }

  private fun dismissIme() {
    compose.activityRule.scenario.onActivity {
      WindowCompat.getInsetsController(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.ime())
    }
    awaitIme(false)
  }

  private fun assertComposerInsets() {
    val activity = compose.activity
    val decor = activity.window.decorView
    val (width, height) = compose.runOnIdle { decor.width to decor.height }
    val controls = compose.onNodeWithTag("composer_controls")
    val types = WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()
    compose.waitUntil(5_000) {
      val occupied = insets().getInsets(types)
      val rect = controls.fetchSemanticsNode().boundsInRoot
      abs(rect.left - occupied.left) <= 2 &&
        abs(rect.right - (width - occupied.right)) <= 2 &&
        abs(rect.bottom - (height - occupied.bottom)) <= 2
    }
  }

  private fun withDeviceControls(block: () -> Unit) {
    val initialOrientation = compose.activity.requestedOrientation
    val activeOverlay = E2eShots.shell("cmd overlay list android").lineSequence()
      .firstOrNull { it.trim().startsWith("[x] com.android.internal.systemui.navbar.") }?.trim()?.substringAfterLast('.')
    val initialIme = E2eShots.shell("settings get secure show_ime_with_hard_keyboard").trim()
    E2eShots.shell("settings put secure show_ime_with_hard_keyboard 1")
    try {
      block()
    } finally {
      compose.activityRule.scenario.onActivity {
        WindowCompat.getInsetsController(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.ime())
        it.requestedOrientation = initialOrientation
      }
      activeOverlay?.let { E2eShots.shell("cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.$it") }
      if (initialIme == "null") E2eShots.shell("settings delete secure show_ime_with_hard_keyboard")
      else E2eShots.shell("settings put secure show_ime_with_hard_keyboard $initialIme")
    }
  }

  private companion object {
    const val ERROR = "Generation failed. The conversation was kept."
    val streaming = ChatUiState(
      conversationId = "audit-chat",
      title = "Garden notes",
      modelName = "Stories 15M",
      modelStatus = ModelStatus.LOADED,
      isGenerating = true,
      messages = listOf(
        UiMessage("audit-user", MessageRole.USER, "What grows in a small garden?"),
        UiMessage("audit-answer", MessageRole.ASSISTANT, "Start with garlic and herbs.", status = MessageStatus.STREAMING),
      ),
    )
  }
}
