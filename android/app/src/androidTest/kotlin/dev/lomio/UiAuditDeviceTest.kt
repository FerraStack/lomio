package dev.lomio

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionCollection
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performScrollTo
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
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.data.db.MessageRole
import dev.lomio.data.db.MessageStatus
import dev.lomio.data.db.ModelEntity
import dev.lomio.data.db.ModelSource
import dev.lomio.data.db.ModelState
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
          val suffix = if (dark) "dark" else "light"
          useThemeAgainstSystem(dark)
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
          capture("e2e_audit_settings_rotated_$suffix")

          compose.onNodeWithContentDescription("Open menu").performClick()
          drawer.performScrollToNode(hasTestTag("drawer_search_input"))
          val search = compose.onNodeWithTag("drawer_search_input")
          search.assertIsDisplayed().performClick()
          awaitIme(true)
          search.performTextReplacement("Orchard")
          val result = hasText("Orchard notes")
          // The query and a selectable hit must be on screen together, with the keyboard up.
          search.assertIsDisplayed().assertTextContains("Orchard")
          compose.waitUntil(5_000) { compose.onNode(result).isDisplayed() }
          val field = search.fetchSemanticsNode().boundsInRoot
          val hit = compose.onNode(result).fetchSemanticsNode().boundsInRoot
          assertTrue("the hit must sit below the query field: $hit under $field", hit.top >= field.bottom)
          assertTrue("the keyboard closed before the result could be selected", insets().isVisible(WindowInsetsCompat.Type.ime()))
          // A real keyboard sits over its own copy of the navigation bar: its glyph colours are the
          // keyboard's, not the app's, so contrast is recorded here and enforced on closed frames.
          capture("e2e_audit_drawer_ime_$suffix", enforceContrast = false)
          compose.onNode(result).performClick()
          // The keyboard can cover the whole short chat viewport: close it, then check the destination.
          dismissIme()
          waitForText("Plant a pear tree.")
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

  /**
   * Every navigation glyph (three buttons, or the gesture handle) keeps 3:1 against its bar on the
   * saved frame, in portrait and landscape, with the app theme opposite to the system's in both
   * directions and in both navigation modes. The landscape 3-button side bar is the case that
   * used to fail: the window behind it followed the system theme, not the app's.
   */
  @Test
  fun navigationGlyphsStayReadableForEveryThemeDirectionAndNavigationMode() {
    val c = app.container
    val previous = runBlocking { c.settings.current() }
    runBlocking { c.settings.update { it.copy(onboardingDone = true, dynamicColor = false) } }
    val initialNight = E2eShots.shell("cmd uimode night").trim().substringAfterLast(' ')
    withDeviceControls {
      try {
        for (dark in listOf(false, true)) {
          val suffix = if (dark) "dark" else "light"
          useThemeAgainstSystem(dark)
          for (navigation in listOf("threebutton", "gestural")) {
            setNavigation(navigation)
            rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
            openSettings()
            capture("e2e_audit_settings_${navigation}_$suffix")
            rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
            openSettings()
            capture("e2e_audit_settings_rotated_${navigation}_$suffix")
          }
        }
      } finally {
        if (initialNight in listOf("yes", "no", "auto")) E2eShots.shell("cmd uimode night $initialNight")
        runBlocking {
          c.settings.update { it.copy(theme = previous.theme, dynamicColor = previous.dynamicColor, onboardingDone = previous.onboardingDone) }
        }
      }
    }
  }

  /**
   * UI-02 on the real route: the four non-chat text-entry screens (message Search, Hugging Face
   * search, Settings, Model settings) are opened in MainActivity, so the production `imePadding()`
   * in LomioRoot is what keeps them clear of the real keyboard. A field is focused, the keyboard
   * is shown, and the field must sit whole above it; the frame is saved for both themes.
   */
  @Test
  fun everyNonChatTextEntryScreenKeepsItsFieldAboveTheRealKeyboard() {
    val c = app.container
    val previous = runBlocking { c.settings.current() }
    val chat = runBlocking {
      c.settings.update { it.copy(onboardingDone = true, dynamicColor = false) }
      c.db.models().upsert(auditModel)
      c.chats.create(modelId = null, title = "Keyboard check").also { c.chats.addMessage(it.id, MessageRole.USER, "Keyboard check message.") }
    }
    withDeviceControls {
      try {
        rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        for (dark in listOf(false, true)) {
          val suffix = if (dark) "dark" else "light"
          runBlocking { c.settings.update { it.copy(theme = if (dark) ThemeMode.DARK else ThemeMode.LIGHT) } }

          // Hugging Face search (Models -> search icon).
          showChatScreen(chat.id)
          openDrawerDestination("Models")
          compose.onNodeWithContentDescription("Search Hugging Face").performClick()
          focusAndAssertAboveKeyboard("hf_search", suffix, scroll = false) { it.onFirst() }
          // Model settings (Models -> tune button of the model card).
          showChatScreen(chat.id)
          openDrawerDestination("Models")
          compose.onNodeWithContentDescription("Settings for ${auditModel.displayName}").performClick()
          focusAndAssertAboveKeyboard("model_settings", suffix, scroll = true) { it.onLast() }
          // Settings.
          showChatScreen(chat.id)
          openDrawerDestination("Settings")
          waitForText("Show generation stats")
          focusAndAssertAboveKeyboard("settings", suffix, scroll = true) { it.onLast() }
          // Message search, reached through the drawer's search field.
          showChatScreen(chat.id)
          openDrawerDestination(null)
          compose.onNodeWithTag("drawer_search_input").performTextReplacement("Keyboard")
          compose.onNodeWithText("Search messages for", substring = true).performClick()
          focusAndAssertAboveKeyboard("search", suffix, scroll = false) { it.onFirst() }
        }
      } finally {
        showChatScreen(chat.id)
        runBlocking {
          c.chats.delete(chat.id)
          c.db.models().delete(auditModel.id)
          c.settings.update { it.copy(theme = previous.theme, dynamicColor = previous.dynamicColor, onboardingDone = previous.onboardingDone) }
        }
      }
    }
  }

  private val auditModel =
    ModelEntity(
      id = "audit-model",
      source = ModelSource.LOCAL,
      displayName = "Audit model 1B",
      filePath = "/data/local/tmp/none.gguf",
      sizeBytes = 700_000_000,
      state = ModelState.READY,
      bytesDone = 700_000_000,
      quant = "Q4_K_M",
      createdAt = 1,
    )

  /** Back to the chat with the keyboard closed, whatever screen the previous step left. */
  private fun showChatScreen(chatId: String) {
    dismissIme()
    openChat(chatId)
    waitForText("Keyboard check message.")
  }

  /** Opens the drawer, leaves any search view and scrolls to [destination] (or to the search field when null), then taps it. */
  private fun openDrawerDestination(destination: String?) {
    compose.onNodeWithContentDescription("Open menu").performClick()
    val drawer = compose.onNodeWithTag("drawer_viewport")
    if (compose.onAllNodesWithContentDescription("Clear search").fetchSemanticsNodes().isNotEmpty()) {
      compose.onNodeWithContentDescription("Clear search").performClick()
    }
    if (destination == null) {
      drawer.performScrollToNode(hasTestTag("drawer_search_input"))
    } else {
      drawer.performScrollToNode(hasText(destination))
      compose.onNodeWithText(destination).performClick()
    }
  }

  private fun focusAndAssertAboveKeyboard(
    screen: String,
    suffix: String,
    scroll: Boolean,
    pick: (SemanticsNodeInteractionCollection) -> SemanticsNodeInteraction,
  ) {
    val fields = compose.onAllNodes(hasSetTextAction() and !hasAnyAncestor(hasTestTag("drawer_viewport")))
    compose.waitUntil(10_000) { fields.fetchSemanticsNodes().isNotEmpty() }
    val field = pick(fields)
    if (scroll) field.performScrollTo()
    field.performClick()
    awaitIme(true)
    if (scroll) field.performScrollTo()
    val height = compose.runOnIdle { compose.activity.window.decorView.height }
    val reached =
      runCatching {
        compose.waitUntil(5_000) {
          val ime = insets().getInsets(WindowInsetsCompat.Type.ime()).bottom
          val b = field.fetchSemanticsNode().boundsInRoot
          ime > 0 && b.top >= 0f && b.bottom <= height - ime + 1f
        }
      }.isSuccess
    val b = field.fetchSemanticsNode().boundsInRoot
    val ime = insets().getInsets(WindowInsetsCompat.Type.ime()).bottom
    capture("e2e_audit_${screen}_ime_$suffix", enforceContrast = false)
    assertTrue("$screen: the focused field $b is under the keyboard (window height $height, keyboard $ime)", reached)
  }

  /** The app theme [dark]; the system theme is set to the opposite. */
  private fun useThemeAgainstSystem(dark: Boolean) {
    runBlocking { app.container.settings.update { it.copy(theme = if (dark) ThemeMode.DARK else ThemeMode.LIGHT) } }
    E2eShots.shell("cmd uimode night ${if (dark) "no" else "yes"}")
    val opposite = if (dark) Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
    compose.waitUntil(10_000) { (compose.activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == opposite }
  }

  private fun openSettings() {
    awaitStableActivity()
    if (runCatching { compose.onNodeWithText("Show generation stats").isDisplayed() }.getOrDefault(false)) return
    compose.onNodeWithContentDescription("Open menu").performClick()
    compose.onNodeWithTag("drawer_viewport").performScrollToNode(hasText("Settings"))
    compose.onNodeWithText("Settings").performClick()
    waitForText("Show generation stats")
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
          ensureChat(dark) { state.value }
          compose.onNodeWithContentDescription("Stop").assertIsDisplayed()
          if (ime) {
            compose.onNode(hasSetTextAction() and hasText("Message")).performClick()
          }
          awaitIme(ime)
          assertComposerInsets()
          val mode = if (ime) "ime" else "closed"
          capture("e2e_audit_streaming_${navigation}_${mode}_$suffix", enforceContrast = !ime)

          compose.runOnIdle { state.value = streaming.copy(isGenerating = false, error = ERROR, messages = emptyList()) }
          val snackbar = compose.onNodeWithText(ERROR)
          snackbar.assertIsDisplayed()
          val controls = compose.onNodeWithTag("composer_controls").fetchSemanticsNode().boundsInRoot
          assertTrue("error snackbar overlaps the composer", snackbar.fetchSemanticsNode().boundsInRoot.bottom <= controls.top)
          assertComposerInsets()
          capture("e2e_audit_error_${navigation}_${mode}_$suffix", enforceContrast = !ime)
        }
        dismissIme()
      }
    }

    setNavigation("threebutton")
    rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
    for (dark in listOf(false, true)) {
      val suffix = if (dark) "dark" else "light"
      showChat(dark) { streaming }
      ensureChat(dark) { streaming }
      val nav = insets().getInsets(WindowInsetsCompat.Type.navigationBars())
      assertTrue("expected a side navigation bar in landscape", nav.left > 0 || nav.right > 0)
      assertComposerInsets()
      capture("e2e_audit_composer_side_navigation_$suffix")
    }
  }

  /** The activity that holds the test's chat fixture; a recreation (overlay, rotation) drops it. */
  private var fixtureActivity: Activity? = null

  private fun currentActivity(): Activity? = runCatching<Activity> { compose.activity }.getOrNull()

  private fun showChat(dark: Boolean, state: () -> ChatUiState) {
    val activity = compose.activity
    val theme = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
    compose.runOnIdle {
      val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
      controller.isAppearanceLightStatusBars = !dark
      controller.isAppearanceLightNavigationBars = !dark
      activity.setContent {
        LomioTheme(themeMode = theme, dynamicColor = false) {
          // As MainActivity does: the window behind the bars follows the app theme.
          val background = MaterialTheme.colorScheme.background.toArgb()
          SideEffect { activity.window.setBackgroundDrawable(ColorDrawable(background)) }
          ChatScreen(state(), ChatActions())
        }
      }
    }
    fixtureActivity = activity
    compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("composer_controls").fetchSemanticsNode() }.isSuccess }
  }

  /**
   * A navigation overlay or a rotation relaunches the activity and with it the fixture, which only
   * lives on the instance it was installed on: install it again on the new instance.
   */
  private fun ensureChat(dark: Boolean, state: () -> ChatUiState) {
    awaitStableActivity()
    if (currentActivity() !== fixtureActivity) showChat(dark, state)
    compose.waitUntil(10_000) { runCatching { compose.onNodeWithContentDescription("Stop").isDisplayed() }.getOrDefault(false) }
  }

  /** The same activity instance, resumed, for a quiet interval (no relaunch in flight). */
  private fun awaitStableActivity(quietMs: Long = 1_500) {
    var seen = currentActivity()
    var since = SystemClock.uptimeMillis()
    compose.waitUntil(30_000) {
      val now = currentActivity()
      val resumed = runCatching { compose.activityRule.scenario.state == Lifecycle.State.RESUMED }.getOrDefault(false)
      if (now == null || now !== seen || !resumed) {
        seen = now
        since = SystemClock.uptimeMillis()
      }
      SystemClock.uptimeMillis() - since >= quietMs
    }
    compose.waitForIdle()
  }

  /** The bar that holds the navigation glyphs (bottom strip, or the side bar in landscape). */
  private fun navigationRegion(): Rect {
    val decor = compose.activity.window.decorView
    val (width, height) = compose.runOnIdle { decor.width to decor.height }
    val nav = insets().getInsets(WindowInsetsCompat.Type.navigationBars())
    return when {
      nav.bottom > 0 -> Rect(0, height - nav.bottom, width, height)
      nav.right > 0 -> Rect(width - nav.right, 0, width, height)
      else -> Rect(0, 0, nav.left, height)
    }
  }

  /**
   * Saves the frame and measures each navigation glyph on that saved file. The system repaints the
   * glyphs a moment after the appearance flags change, so with [enforceContrast] it re-captures
   * until every glyph (three buttons, or the gesture handle) has 3:1 against its bar, then fails
   * with the per-glyph values. Without it (keyboard open) the ratios are only logged.
   */
  private fun capture(name: String, enforceContrast: Boolean = true) {
    val region = navigationRegion()
    val horizontal = insets().getInsets(WindowInsetsCompat.Type.navigationBars()).bottom > 0
    val tappable = insets().getInsets(WindowInsetsCompat.Type.tappableElement())
    val expected = if (tappable.left + tappable.right + tappable.bottom > 0) 3 else 1
    var glyphs = emptyList<Double>()
    fun ok() = glyphs.size >= expected && glyphs.all { it >= 3.0 }
    if (enforceContrast) {
      runCatching {
        compose.waitUntil(15_000) {
          glyphs = E2eShots.captureAndMeasure(name, region, horizontal)
          ok()
        }
      }
    } else {
      glyphs = E2eShots.captureAndMeasure(name, region, horizontal)
    }
    val report = glyphs.joinToString { "%.2f".format(it) }
    Log.i("UiAuditDevice", "$name: navigation glyph contrast [$report] (expected $expected glyphs) in $region")
    if (enforceContrast) {
      assertTrue("$name: navigation glyph contrast [$report]:1 for $expected expected glyphs, each needs 3:1", ok())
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
    // The overlay relaunches the activity: wait for that, then for the window to report the mode.
    awaitStableActivity()
    compose.waitUntil(10_000) {
      val tappable = insets().getInsets(WindowInsetsCompat.Type.tappableElement())
      (tappable.left + tappable.right + tappable.bottom > 0) == (mode == "threebutton")
    }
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
