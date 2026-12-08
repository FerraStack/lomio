package dev.lomio

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.Box
import dev.lomio.ui.storage.STORAGE_LIST_TAG
import dev.lomio.ui.components.navigationBarSpaceItem
import dev.lomio.ui.components.listScreenInsets
import androidx.compose.material3.Text
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionCollection
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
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
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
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
import dev.lomio.data.hf.HfClient
import dev.lomio.data.hf.HfModel
import dev.lomio.ui.ROUTE_VIEWPORT_TAG
import dev.lomio.ui.models.HfActions
import dev.lomio.ui.models.HfSearchScreen
import dev.lomio.ui.models.HfUiState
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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

  /**
   * The message Delete dialog of chat A is open when a launcher shortcut opens chat B in the same
   * activity. The dialog must close (a confirm could otherwise reach B's tree), and the stored
   * messages and the shown leaf of both chats stay exactly as they were.
   */
  @Test
  fun messageDeleteDialogOfOneChatNeverChangesEitherChatWhenAShortcutSwitches() {
    val c = app.container
    val previous = runBlocking { c.settings.current() }
    val (a, b) = runBlocking {
      c.settings.update { it.copy(onboardingDone = true) }
      c.chats.create(modelId = null, title = "Orchard plan A").also {
        c.chats.addMessage(it.id, MessageRole.USER, "Plant pears by the gate.")
        c.chats.addMessage(it.id, MessageRole.ASSISTANT, "Pears need full sun.")
      } to c.chats.create(modelId = null, title = "Orchard plan B").also {
        c.chats.addMessage(it.id, MessageRole.USER, "Plant plums by the fence.")
        c.chats.addMessage(it.id, MessageRole.ASSISTANT, "Plums like clay.")
        c.chats.setPinned(it.id, true)
      }
    }
    fun snapshot(id: String) = runBlocking { c.chats.allMessages(id).map { it.id }.sorted() to c.chats.conversation(id)?.leafId }
    try {
      val before = snapshot(a.id) to snapshot(b.id)
      assertEquals(2, before.first.first.size)
      assertEquals(2, before.second.first.size)
      openChat(a.id)
      waitForText("Plant pears by the gate.")
      compose.onNodeWithText("Plant pears by the gate.").performTouchInput { longClick() }
      compose.onNodeWithText("Delete").performClick()
      compose.onNodeWithText("Delete message?").assertIsDisplayed()

      // Same intent and flags as the pinned shortcut, delivered to the already running activity.
      val activity = compose.activity
      openChat(b.id)
      waitForText("Plant plums by the fence.")
      assertTrue(activity === compose.activity)
      compose.waitForIdle()
      compose.onNodeWithText("Delete message?").assertDoesNotExist()
      assertEquals("chat A's messages and leaf are unchanged", before.first, snapshot(a.id))
      assertEquals("chat B's messages and leaf are unchanged", before.second, snapshot(b.id))
    } finally {
      runBlocking {
        c.chats.delete(a.id)
        c.chats.delete(b.id)
        c.settings.update { it.copy(onboardingDone = previous.onboardingDone) }
      }
    }
  }

  /**
   * Rename and System prompt are opened in chat A with a draft typed; a launcher shortcut then
   * opens chat B in the same activity. Neither dialog may survive into B, and the stored title and
   * system prompt of both chats stay as they were (the stale-Save write itself is covered by
   * ChatEditsTest).
   */
  @Test
  fun renameAndSystemPromptDraftsNeverReachTheChatAShortcutOpens() {
    val c = app.container
    val previous = runBlocking { c.settings.current() }
    val (a, b) = runBlocking {
      c.settings.update { it.copy(onboardingDone = true) }
      c.chats.create(modelId = null, title = "Orchard plan A").also {
        c.chats.addMessage(it.id, MessageRole.USER, "Plant pears by the gate.")
        c.chats.setSystemPrompt(it.id, "Answer as a gardener")
      } to c.chats.create(modelId = null, title = "Orchard plan B").also {
        c.chats.addMessage(it.id, MessageRole.USER, "Plant plums by the fence.")
        c.chats.setSystemPrompt(it.id, "Answer as a guide")
      }
    }
    try {
      for ((menuItem, dialogTitle) in listOf("Rename" to "Rename chat", "System prompt" to "System prompt (this chat)")) {
        openChat(a.id)
        waitForText("Plant pears by the gate.")
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText(menuItem, substring = true).performClick()
        compose.onNodeWithText(dialogTitle).assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Hijacked by the draft")
        val activity = compose.activity
        openChat(b.id)
        waitForText("Plant plums by the fence.")
        assertTrue(activity === compose.activity)
        compose.waitForIdle()
        compose.onNodeWithText(dialogTitle).assertDoesNotExist()
        compose.onNodeWithText("Save").assertDoesNotExist()
        val stored = runBlocking { c.chats.conversation(a.id) to c.chats.conversation(b.id) }
        assertEquals("Orchard plan A", stored.first?.title)
        assertEquals("Answer as a gardener", stored.first?.systemPrompt)
        assertEquals("Orchard plan B", stored.second?.title)
        assertEquals("Answer as a guide", stored.second?.systemPrompt)
      }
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
    // A long history that matches the query, newest last created: the real hits fill the drawer.
    val extras =
      runBlocking {
        c.settings.update { it.copy(onboardingDone = true, dynamicColor = false) }
        (1..25).map { c.chats.create(modelId = null, title = "Orchard note $it") }
      }
    val history = runBlocking {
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
          compose.onNode(hasText("Settings") and hasAnyAncestor(hasTestTag("drawer_viewport"))).performClick()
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
          // Scroll just enough for a destination (About) to be the first item on screen with the
          // field beneath it: entering search removes that item, and the list must not keep its
          // old index, which would sit below the field and the clear control.
          drawer.performScrollToNode(hasText("About") and hasAnyAncestor(hasTestTag("drawer_viewport")))
          val search = compose.onNodeWithTag("drawer_search_input")
          if (!search.isDisplayed()) search.performScrollTo()
          search.assertIsDisplayed()
          tapAndAwaitIme { search.performClick() }
          // Real key events, as a person typing, not a semantics shortcut.
          E2eShots.shell("input text Orchard")
          val result = hasText("Orchard notes")
          compose.waitUntil(10_000) { compose.onNode(result).isDisplayed() }
          // The query, the clear control, the message-search action and the first hit must be whole
          // (not clipped by the viewport) and above the keyboard together.
          search.assertTextContains("Orchard")
          assertTrue("the keyboard closed before the result could be selected", insets().isVisible(WindowInsetsCompat.Type.ime()))
          // The field, the clear control and the message-search action must be whole above the keyboard
          // together. The first hit must be too where the viewport has the room; a short window with a
          // tall keyboard (landscape with the gesture bar's keyboard strip leaves about 150dp) cannot
          // hold all four, and there the hit must be reachable: whole above the keyboard once scrolled to.
          val together = listOf(
            "the query field" to search,
            "the clear control" to compose.onNodeWithContentDescription("Clear search"),
            "the message-search action" to compose.onNodeWithText("Search messages for", substring = true),
          )
          val problems = together.flatMap { (what, node) -> wholeAboveKeyboard(what, node) }
          val field = search.fetchSemanticsNode().boundsInRoot
          val hit = compose.onNode(result).fetchSemanticsNode().boundsInRoot
          assertTrue("the hit must sit below the query field: $hit under $field", hit.top >= field.bottom)
          val hitFits = wholeAboveKeyboard("the first hit", compose.onNode(result)).isEmpty()
          capture("e2e_audit_drawer_ime_$suffix", enforceContrast = false)
          assertTrue("drawer search ($suffix): $problems", problems.isEmpty())
          if (!hitFits) {
            drawer.performScrollToNode(result)
            compose.waitForIdle()
            val reachable = wholeAboveKeyboard("the first hit", compose.onNode(result))
            capture("e2e_audit_drawer_ime_hit_reached_$suffix", enforceContrast = false)
            assertTrue("drawer search ($suffix): the first hit is not reachable above the keyboard: $reachable", reachable.isEmpty())
            drawer.performScrollToNode(hasTestTag("drawer_search_input"))
            compose.waitForIdle()
          }
          // (The frame above was taken with the keyboard up: a real keyboard sits over its own copy
          // of the navigation bar, so contrast is recorded there and enforced on closed frames.)
          // Clearing the query while the keyboard is up must put the navigation back in view: New chat
          // whole and, if the keyboard is still shown, above it.
          compose.onNodeWithContentDescription("Clear search").performClick()
          val newChat = compose.onNodeWithText("New chat")
          compose.waitUntil(10_000) { runCatching { newChat.isDisplayed() }.getOrDefault(false) }
          compose.waitForIdle()
          val cleared = newChat.fetchSemanticsNode()
          val clearedTop = cleared.positionInRoot.y
          val clearedBottom = clearedTop + cleared.size.height
          assertTrue(
            "New chat is cut after clearing the search: full $clearedTop..$clearedBottom, visible ${cleared.boundsInRoot.top}..${cleared.boundsInRoot.bottom}",
            abs(cleared.boundsInRoot.top - clearedTop) <= 1f && abs(cleared.boundsInRoot.bottom - clearedBottom) <= 1f,
          )
          val keyboardTop = compose.runOnIdle { compose.activity.window.decorView.height } - insets().getInsets(WindowInsetsCompat.Type.ime()).bottom
          assertTrue("New chat ($clearedTop..$clearedBottom) is under the keyboard, which starts at $keyboardTop", clearedBottom <= keyboardTop + 1f)
          capture("e2e_audit_drawer_cleared_$suffix", enforceContrast = false)
          // Type the query again to open the hit.
          drawer.performScrollToNode(hasTestTag("drawer_search_input"))
          tapAndAwaitIme { search.performClick() }
          E2eShots.shell("input text Orchard")
          compose.waitUntil(10_000) { compose.onNode(result).isDisplayed() }
          compose.onNode(result).performClick()
          // The keyboard can cover the whole short chat viewport: close it, then check the destination.
          dismissIme()
          waitForText("Plant a pear tree.")
        }
      } finally {
        if (initialNight in listOf("yes", "no", "auto")) E2eShots.shell("cmd uimode night $initialNight")
        runBlocking {
          c.chats.delete(history.id)
          extras.forEach { c.chats.delete(it.id) }
          c.settings.update { it.copy(theme = previous.theme, dynamicColor = previous.dynamicColor, onboardingDone = previous.onboardingDone) }
        }
      }
    }
  }

  /** Problems with [node] on its full (unclipped) bounds: cut by an edge, empty, or not above the keyboard. */
  private fun wholeAboveKeyboard(what: String, node: SemanticsNodeInteraction): List<String> {
    val n = runCatching { node.fetchSemanticsNode() }.getOrNull() ?: return listOf("$what is not on screen")
    val height = compose.runOnIdle { compose.activity.window.decorView.height }
    val ime = insets().getInsets(WindowInsetsCompat.Type.ime()).bottom
    val top = n.positionInRoot.y
    val bottom = top + n.size.height
    val seen = n.boundsInRoot
    val problems = mutableListOf<String>()
    if (ime <= 0) problems += "no keyboard is shown"
    if (n.size.width <= 0 || n.size.height <= 0) problems += "$what has no size"
    if (abs(seen.top - top) > 1f || abs(seen.bottom - bottom) > 1f) problems += "$what is cut: full $top..$bottom, visible ${seen.top}..${seen.bottom}"
    if (top < -1f || bottom > height - ime + 1f) problems += "$what ($top..$bottom) is not above the keyboard, which starts at ${height - ime}"
    return problems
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
        // The matched frames (system theme = app theme) are judged for every glyph in both navigation
        // modes. The opposite frames are judged for the gesture handle; the three buttons of the CI
        // emulator are drawn by the launcher's taskbar, which tints them from the system theme, so
        // `capture` records their ratios without failing (see its comment).
        for (matched in listOf(true, false)) {
          for (dark in listOf(false, true)) {
            val suffix = if (dark) "dark" else "light"
            val kind = if (matched) "matched_" else ""
            useTheme(dark, systemDark = if (matched) dark else !dark)
            for (navigation in listOf("threebutton", "gestural")) {
              setNavigation(navigation)
              rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
              openSettings()
              capture("e2e_audit_settings_$kind${navigation}_$suffix")
              rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
              openSettings()
              capture("e2e_audit_settings_rotated_$kind${navigation}_$suffix")
            }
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
   * in LomioRoot is what keeps them clear of the real keyboard. For each screen, in both themes and
   * in portrait and in a short landscape viewport, a field is focused and the keyboard shown; then,
   * on the full (unclipped) bounds, the field, the screen's viewport and the last item of the
   * scroll range (what the user must still reach) have to sit above the keyboard. The check itself
   * is proven to fail on a layout without the padding by [theKeyboardCheckFailsWithoutImePadding].
   */
  @Test
  fun everyNonChatTextEntryScreenKeepsItsFieldAndItsLastItemAboveTheRealKeyboard() {
    val c = app.container
    val previous = runBlocking { c.settings.current() }
    val chat = runBlocking {
      c.settings.update { it.copy(onboardingDone = true, dynamicColor = false) }
      c.db.models().upsert(auditModel)
      c.chats.create(modelId = null, title = "Keyboard check").also { c.chats.addMessage(it.id, MessageRole.USER, "Keyboard check message.") }
    }
    // The Hugging Face search runs on the real route, but against fixed answers instead of the
    // network: forty results, so the scroll range is real and its last item is a known one.
    val realHf = seedHfSearch(HF_HITS)
    withDeviceControls {
      try {
        for ((orientation, expected, shape) in
          listOf(
            Triple(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT, "portrait"),
            Triple(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE, "short"),
          )) {
          rotate(orientation, expected)
          for (dark in listOf(false, true)) {
            val suffix = "${shape}_${if (dark) "dark" else "light"}"
            runBlocking { c.settings.update { it.copy(theme = if (dark) ThemeMode.DARK else ThemeMode.LIGHT) } }

            // Hugging Face search (Models -> search icon).
            showChatScreen(chat.id)
            openDrawerDestination("Models")
            compose.onNodeWithContentDescription("Search Hugging Face").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(HF_HITS.first().substringAfter('/')).fetchSemanticsNodes().isNotEmpty() }
            focusAndAssertClearOfKeyboard("hf_search", suffix, scroll = false, listLast = HF_HITS.last().substringAfter('/')) { it.onFirst() }
            // Model settings (Models -> tune button of the model card).
            showChatScreen(chat.id)
            openDrawerDestination("Models")
            // The card arrives with the Room flow, and the emulator's database also holds the models of
            // the other end-to-end tests, so the audit model can be below the first screen of the list:
            // scroll to it the way assistive technology does.
            val settingsButton = hasContentDescription("Settings for ${auditModel.displayName}")
            val modelList = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyAncestor(hasTestTag(ROUTE_VIEWPORT_TAG)))
            runCatching {
              compose.waitUntil(10_000) { modelList.fetchSemanticsNodes().isNotEmpty() }
              modelList.onFirst().performScrollToNode(settingsButton)
              compose.waitUntil(5_000) { compose.onAllNodes(settingsButton).fetchSemanticsNodes().isNotEmpty() }
            }.onFailure { throw AssertionError("no card for ${auditModel.displayName} on the Models screen ($suffix); the screen:\n" + compose.onRoot().printToString(10), it) }
            compose.onNode(settingsButton).performClick()
            focusAndAssertClearOfKeyboard("model_settings", suffix, scroll = true, listLast = "") { it.onLast() }
            // Settings.
            showChatScreen(chat.id)
            openDrawerDestination("Settings")
            // Present, not displayed: in a short window the first screen of Settings does not reach it.
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Show generation stats").fetchSemanticsNodes().isNotEmpty() }
            focusAndAssertClearOfKeyboard("settings", suffix, scroll = true, listLast = "") { it.onLast() }
            // Message search, reached through the drawer's search field.
            showChatScreen(chat.id)
            openDrawerDestination(null)
            compose.onNodeWithTag("drawer_search_input").performTextReplacement("Keyboard")
            compose.onNodeWithText("Search messages for", substring = true).performClick()
            focusAndAssertClearOfKeyboard("search", suffix, scroll = false, listLast = "") { it.onFirst() }
          }
        }
      } finally {
        restoreHfClient(realHf)
        showChatScreen(chat.id)
        runBlocking {
          c.chats.delete(chat.id)
          c.db.models().delete(auditModel.id)
          c.settings.update { it.copy(theme = previous.theme, dynamicColor = previous.dynamicColor, onboardingDone = previous.onboardingDone) }
        }
      }
    }
  }

  /**
   * The keyboard check must be able to fail: the same production search screen, with a long result
   * list, hosted exactly as LomioRoot hosts it but without the keyboard padding, has to be reported
   * (its last result ends under the keyboard); with the padding it has to pass. Both themes.
   */
  @Test
  fun theKeyboardCheckFailsWithoutImePadding() = withDeviceControls {
    rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
    val hits = (1..40).map { HfModel("org/control-model-$it-GGUF", "org", 1_000L * it, it.toLong(), null, false) }
    for (dark in listOf(false, true)) {
      val suffix = if (dark) "dark" else "light"
      for (padded in listOf(false, true)) {
        val activity = compose.activity
        compose.runOnIdle {
          activity.setContent {
            LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) {
              val background = MaterialTheme.colorScheme.background.toArgb()
              SideEffect { activity.window.setBackgroundDrawable(ColorDrawable(background)) }
              // The structure of LomioRoot: the keyboard padding, then the screen's own area.
              Box(Modifier.fillMaxSize().then(if (padded) Modifier.imePadding() else Modifier)) {
                Box(Modifier.fillMaxSize().testTag(ROUTE_VIEWPORT_TAG)) {
                  // Keyed per variant: the list's scroll position is saved when a hosting is replaced and
                  // restored into the next one at the same place, which would start this one at the end.
                  key(dark, padded) { HfSearchScreen(HfUiState(results = hits), HfActions()) }
                }
              }
            }
          }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        tapAndAwaitIme { compose.onNode(hasSetTextAction()).performClick() }
        // The layout settles a moment after the keyboard reports itself shown (as in the route check).
        if (padded) runCatching { compose.waitUntil(5_000) { keyboardProblems(compose.onNode(hasSetTextAction()), list = null).isEmpty() } }
        val problems = keyboardProblems(compose.onNode(hasSetTextAction()), list = "control-model-40-GGUF")
        capture("e2e_audit_ime_control_${if (padded) "padded" else "unpadded"}_$suffix", enforceContrast = false)
        if (padded) assertTrue("the padded control must pass the check: $problems", problems.isEmpty())
        else assertTrue("the check did not notice a screen without imePadding", problems.isNotEmpty())
        dismissIme()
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
  /**
   * UI-30: a screen with a scrolling list lets it run behind the transparent navigation bar (the
   * list's viewport ends at the window's edge), and what it ends with scrolls up clear of the bar.
   * Judged with no keyboard, in portrait, with the gesture bar and with the three-button bar, in
   * both themes. [navigationBarProblems] is proven able to fail by a control (see below).
   */
  @Test
  fun listsRunBehindTheNavigationBarAndTheirEndClearsIt() {
    val c = app.container
    val previous = runBlocking { c.settings.current() }
    val chat = runBlocking {
      c.settings.update { it.copy(onboardingDone = true, dynamicColor = false) }
      c.chats.create(modelId = null, title = "Keyboard check").also { c.chats.addMessage(it.id, MessageRole.USER, "Keyboard check message.") }
    }
    val realHf = seedHfSearch(HF_HITS)
    withDeviceControls {
      try {
        rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        for (navigation in listOf("gestural", "threebutton")) {
          setNavigation(navigation)
          for (dark in listOf(false, true)) {
            val suffix = "${navigation}_${if (dark) "dark" else "light"}"
            runBlocking { c.settings.update { it.copy(theme = if (dark) ThemeMode.DARK else ThemeMode.LIGHT) } }
            fun judge(screen: String) {
              val problems = navigationBarProblems()
              capture("e2e_audit_${screen}_navbar_$suffix", enforceContrast = false)
              assertTrue("$screen ($suffix): $problems", problems.isEmpty())
            }
            fun inRoute(text: String) = hasText(text, substring = true) and hasAnyAncestor(hasTestTag(ROUTE_VIEWPORT_TAG))

            showChatScreen(chat.id)
            openDrawerDestination("Settings")
            compose.waitUntil(10_000) { compose.onAllNodes(inRoute("Show generation stats")).fetchSemanticsNodes().isNotEmpty() }
            judge("settings")

            showChatScreen(chat.id)
            openDrawerDestination("About")
            compose.waitUntil(10_000) { compose.onAllNodes(inRoute("Lomio")).fetchSemanticsNodes().isNotEmpty() }
            judge("about")

            showChatScreen(chat.id)
            openDrawerDestination("Benchmark")
            compose.waitUntil(10_000) { compose.onAllNodes(inRoute("Run")).fetchSemanticsNodes().isNotEmpty() }
            judge("benchmark")

            showChatScreen(chat.id)
            openDrawerDestination("Models")
            compose.onNodeWithContentDescription("Storage").performClick()
            compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag(STORAGE_LIST_TAG)).fetchSemanticsNodes().isNotEmpty() }
            judge("storage")

            showChatScreen(chat.id)
            openDrawerDestination("Models")
            compose.onNodeWithContentDescription("Search Hugging Face").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(HF_HITS.first().substringAfter('/')).fetchSemanticsNodes().isNotEmpty() }
            judge("hf_search")
          }
        }
        // The check can fail: a list in a Scaffold with the default insets stops at the bar (reported);
        // with the screens' insets and end space it runs behind it and ends clear of it (passes).
        for (fixed in listOf(false, true)) {
          val activity = compose.activity
          compose.runOnIdle {
            activity.setContent {
              LomioTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                val background = MaterialTheme.colorScheme.background.toArgb()
                SideEffect { activity.window.setBackgroundDrawable(ColorDrawable(background)) }
                Box(Modifier.fillMaxSize().testTag(ROUTE_VIEWPORT_TAG)) {
                  key(fixed) {
                    Scaffold(contentWindowInsets = if (fixed) listScreenInsets else ScaffoldDefaults.contentWindowInsets) { padding ->
                      LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                        items(40) { Text("Control row $it", Modifier.padding(16.dp)) }
                        if (fixed) navigationBarSpaceItem()
                      }
                    }
                  }
                }
              }
            }
          }
          compose.waitUntil(10_000) { compose.onAllNodesWithText("Control row 0").fetchSemanticsNodes().isNotEmpty() }
          val problems = navigationBarProblems()
          if (fixed) assertTrue("the fixed control must pass: $problems", problems.isEmpty())
          else assertTrue("the default-insets control must be reported: $problems", problems.any { "stops at the navigation bar" in it })
        }
      } finally {
        restoreHfClient(realHf)
        runBlocking {
          c.chats.delete(chat.id)
          c.settings.update { it.copy(theme = previous.theme, dynamicColor = previous.dynamicColor, onboardingDone = previous.onboardingDone) }
        }
      }
    }
  }

  /**
   * What is wrong with the list on screen, on full (unclipped) bounds, with no keyboard up: its
   * viewport must reach the window's end (so content passes behind the bar), and after scrolling to
   * the end its last item must end above the bar. Empty when both hold.
   */
  private fun navigationBarProblems(): List<String> {
    val height = compose.runOnIdle { compose.activity.window.decorView.height }
    val nav = insets().getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
    if (nav <= 0) return listOf("the window reports no navigation bar inset")
    if (insets().isVisible(WindowInsetsCompat.Type.ime())) return listOf("a keyboard is shown")
    val lists = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyAncestor(hasTestTag(ROUTE_VIEWPORT_TAG)))
    if (lists.fetchSemanticsNodes().isEmpty()) return listOf("the route has no scrollable list")
    val list = lists.onFirst()
    val problems = mutableListOf<String>()
    val viewport = list.fetchSemanticsNode()
    val viewportBottom = viewport.positionInRoot.y + viewport.size.height
    if (viewportBottom < height - 1f) {
      problems += "the list ends at $viewportBottom, above the window's end $height: it stops at the navigation bar (inset $nav px)"
    }
    scrollToEnd(list)
    val last = lastLeaf(list).fetchSemanticsNode()
    val lastBottom = last.positionInRoot.y + last.size.height
    if (lastBottom > height - nav + 1f) problems += "the last item ends at $lastBottom, under the navigation bar that starts at ${height - nav}"
    return problems
  }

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
      compose.onNode(hasText(destination) and hasAnyAncestor(hasTestTag("drawer_viewport"))).performClick()
    }
  }

  /**
   * Focuses the route's field, shows the keyboard and judges two states, each captured when it is
   * judged: the focused one (the field whole above the keyboard) and the reachable one (after
   * scrolling to the end of the list, the last item whole above the keyboard). [listLast] names the
   * route's list: null for a route without one, "" when the list's last item is not a known text,
   * otherwise the text of the last seeded result, which must be on screen. A route that should
   * have a list but has none (still loading, failed) is reported, not skipped.
   */
  private fun focusAndAssertClearOfKeyboard(
    screen: String,
    suffix: String,
    scroll: Boolean,
    listLast: String?,
    pick: (SemanticsNodeInteractionCollection) -> SemanticsNodeInteraction,
  ) {
    val fields = compose.onAllNodes(hasSetTextAction() and !hasAnyAncestor(hasTestTag("drawer_viewport")))
    compose.waitUntil(10_000) { fields.fetchSemanticsNodes().isNotEmpty() }
    val field = pick(fields)
    if (scroll) field.performScrollTo()
    tapAndAwaitIme { field.performClick() }
    if (scroll) field.performScrollTo()
    // The layout settles a moment after the keyboard reports itself shown.
    runCatching { compose.waitUntil(5_000) { keyboardProblems(field, list = null).isEmpty() } }
    val focused = keyboardProblems(field, list = null)
    capture("e2e_audit_${screen}_ime_focused_$suffix", enforceContrast = false)
    assertTrue("$screen ($suffix) focused: $focused", focused.isEmpty())
    if (listLast != null) {
      val reachable = keyboardProblems(field, list = listLast)
      capture("e2e_audit_${screen}_ime_reachable_$suffix", enforceContrast = false)
      assertTrue("$screen ($suffix) reachable: $reachable", reachable.isEmpty())
    }
  }

  /**
   * What is wrong with the layout while the keyboard is up, measured on full (unclipped) bounds:
   * the focused field and the screen's viewport must be whole (not truncated or empty) and end
   * above the keyboard. With [list] (not null) the route must also have a scroll range with items;
   * after scrolling to its end the last item (and, for a non-empty [list], the item with that
   * text) must be whole and above the keyboard too. Empty when all hold.
   */
  private fun keyboardProblems(field: SemanticsNodeInteraction, list: String?): List<String> {
    val height = compose.runOnIdle { compose.activity.window.decorView.height }
    val ime = insets().getInsets(WindowInsetsCompat.Type.ime()).bottom
    if (ime <= 0) return listOf("no keyboard is shown")
    val problems = mutableListOf<String>()
    // [mayExceed]: in a short room (under 360dp above the keyboard: landscape with the gesture bar's
    // keyboard strip leaves about 150dp, less the top bar) or for a node taller than half of it, such as
    // a multi-line prompt, "whole" can be out of reach for a control with its own margins; there the
    // visible part must be a line (48dp, or all of it when smaller) or more, inside the window and above the keyboard.
    fun check(what: String, node: SemanticsNodeInteraction, mayExceed: Boolean = false) {
      val n = node.fetchSemanticsNode()
      val top = n.positionInRoot.y
      val bottom = top + n.size.height
      val seen = n.boundsInRoot
      if (n.size.width <= 0 || n.size.height <= 0) {
        problems += "$what has no size"
        return
      }
      if (mayExceed && ((height - ime) < with(compose.density) { 360.dp.toPx() } || n.size.height > (height - ime) / 2f)) {
        val line = minOf(n.size.height.toFloat(), with(compose.density) { 48.dp.toPx() })
        if (seen.height < line - 1f || seen.top < -1f || seen.bottom > height - ime + 1f) {
          problems += "$what ($top..$bottom) shows less than a line of itself in the room above the keyboard: visible ${seen.top}..${seen.bottom}, the keyboard starts at ${height - ime}"
        }
        return
      }
      if (abs(seen.top - top) > 1f || abs(seen.bottom - bottom) > 1f) {
        problems += "$what is cut: full $top..$bottom, visible ${seen.top}..${seen.bottom}"
      }
      if (top < -1f || bottom > height - ime + 1f) problems += "$what ($top..$bottom) is not above the keyboard, which starts at ${height - ime}"
    }
    check("the focused field", field, mayExceed = true)
    check("the screen's viewport", compose.onNodeWithTag(ROUTE_VIEWPORT_TAG))
    if (list != null) {
      val lists = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyAncestor(hasTestTag(ROUTE_VIEWPORT_TAG)))
      if (lists.fetchSemanticsNodes().isEmpty()) {
        problems += "the route has no scrollable list to reach (still loading or failed?)"
      } else {
        val scrolling = lists.onFirst()
        scrollToEnd(scrolling)
        // The route is judged with the keyboard still up: a swipe that closed it proves nothing.
        if (!insets().isVisible(WindowInsetsCompat.Type.ime())) problems += "the keyboard closed while scrolling to the end"
        if (scrolling.onChildren().fetchSemanticsNodes().isEmpty()) problems += "the list has no items to reach"
        else {
          check("the last item of the scroll range", lastLeaf(scrolling), mayExceed = true)
          if (list.isNotEmpty()) {
            val named = compose.onAllNodesWithText(list)
            if (named.fetchSemanticsNodes().isEmpty()) problems += "the last result '$list' is not on screen at the end of the list"
            else check("the last result '$list'", named.onFirst())
          }
        }
      }
    }
    return problems
  }

  /** The last node at the end of a list's last branch: a route may wrap its rows in one column. */
  private fun lastLeaf(list: SemanticsNodeInteraction): SemanticsNodeInteraction {
    var node = list.onChildren().onLast()
    while (node.onChildren().fetchSemanticsNodes().isNotEmpty()) node = node.onChildren().onLast()
    return node
  }

  private val HF_HITS = (1..40).map { "org/audit-hit-$it-GGUF" }

  /**
   * Replaces the app's Hugging Face client with one that answers every request with [ids] as the
   * search result, and returns the original so it can be put back.
   */
  private fun seedHfSearch(ids: List<String>): HfClient {
    val body = ids.joinToString(prefix = "[", postfix = "]") { """{"id":"$it","author":"org","downloads":1000,"likes":1}""" }
    val http =
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
        }
        .build()
    val container = app.container
    val field = AppContainer::class.java.getDeclaredField("hfClient").apply { isAccessible = true }
    val original = field.get(container) as HfClient
    field.set(container, HfClient(http))
    return original
  }

  private fun restoreHfClient(original: HfClient) {
    val field = AppContainer::class.java.getDeclaredField("hfClient").apply { isAccessible = true }
    field.set(app.container, original)
  }

  /**
   * Swipes a vertical list up until its scroll range says it cannot go further. The range, not the
   * position of the last composed child: two different children can end a swipe at the same y.
   */
  private fun scrollToEnd(list: SemanticsNodeInteraction) {
    repeat(60) {
      val range = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
      if (range.value() >= range.maxValue()) return
      list.performTouchInput { swipeUp() }
      compose.waitForIdle()
      // In a window that the keyboard leaves very short a swipe can be shorter than the touch slop and
      // move nothing; the list's own scroll action moves it by a screenful regardless.
      val after = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
      if (after.value() == range.value() && after.value() < after.maxValue()) {
        list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 400f) }
        compose.waitForIdle()
      }
    }
    val range = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
    assertTrue("the list never reached its end (${range.value()} of ${range.maxValue()})", range.value() >= range.maxValue())
  }

  /** The app theme [dark]; the system theme is set to the opposite. */
  private fun useThemeAgainstSystem(dark: Boolean) = useTheme(dark, systemDark = !dark)

  /** The app theme [dark] on a system set to [systemDark]. */
  private fun useTheme(dark: Boolean, systemDark: Boolean) {
    runBlocking { app.container.settings.update { it.copy(theme = if (dark) ThemeMode.DARK else ThemeMode.LIGHT) } }
    E2eShots.shell("cmd uimode night ${if (systemDark) "yes" else "no"}")
    val wanted = if (systemDark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
    compose.waitUntil(10_000) { (compose.activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == wanted }
  }

  private fun openSettings() {
    awaitStableActivity()
    // Settings is a plain column: its rows exist even where a short (landscape) window shows only
    // the first of them, so "open" means "present", not "displayed".
    fun settingsOpen() = compose.onAllNodesWithText("Show generation stats").fetchSemanticsNodes().isNotEmpty()
    if (settingsOpen()) return
    compose.onNodeWithContentDescription("Open menu").performClick()
    compose.onNodeWithTag("drawer_viewport").performScrollToNode(hasText("Settings"))
    // The screen's own title can read "Settings" too: take the drawer's row.
    compose.onNode(hasText("Settings") and hasAnyAncestor(hasTestTag("drawer_viewport"))).performClick()
    compose.waitUntil(10_000) { settingsOpen() }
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
   * Saves the frame and measures each navigation glyph on that saved file, each in its own part of
   * the bar: Back, Home and Recents separately (3-button), or the handle in the middle (gesture).
   * A button that is missing or invisible scores 1:1, whatever else is drawn on the bar. The system
   * repaints the glyphs a moment after the appearance flags change, so with [enforceContrast] it
   * re-captures until every glyph has 3:1 against its bar, then fails with the per-glyph values.
   * Without it (keyboard open) the ratios are only logged.
   */
  private fun capture(name: String, enforceContrast: Boolean = true) {
    val region = navigationRegion()
    val horizontal = insets().getInsets(WindowInsetsCompat.Type.navigationBars()).bottom > 0
    val tappable = insets().getInsets(WindowInsetsCompat.Type.tappableElement())
    val buttons = tappable.left + tappable.right + tappable.bottom > 0
    val expected = if (buttons) 3 else 1
    val slots = if (buttons) E2eShots.BUTTON_SLOTS else E2eShots.HANDLE_SLOT
    var glyphs = emptyList<Double>()
    fun ok() = glyphs.size == expected && glyphs.all { it >= 3.0 }
    // The CI emulator draws the three buttons in the launcher's taskbar (`dumpsys window`: the
    // navigation bar window is "Taskbar"), which tints them from the system theme and ignores what the
    // app asks for: the appearance flag (also through the framework call), contrast enforcement, an
    // opaque bar colour and the hardware-keyboard setting all left a dark app on a light system at
    // 1.82:1, while a dark system gave 10.09:1 (experiment recorded in the pull request). Only a
    // three-button frame whose bar matches the system theme can therefore be judged there; the gesture
    // handle follows the app and is always judged.
    val systemNight = (compose.activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val appBarDark = compose.runOnIdle {
      val activity = compose.activity
      !WindowCompat.getInsetsController(activity.window, activity.window.decorView).isAppearanceLightNavigationBars
    }
    val platformTinted = buttons && appBarDark != systemNight
    val judge = enforceContrast && !platformTinted
    if (judge) {
      runCatching {
        compose.waitUntil(15_000) {
          dismissAnrDialog()
          glyphs = E2eShots.captureAndMeasure(name, region, horizontal, slots)
          ok()
        }
      }
    } else {
      glyphs = E2eShots.captureAndMeasure(name, region, horizontal, slots)
    }
    val report = glyphs.joinToString { "%.2f".format(it) }
    Log.i("UiAuditDevice", "$name: navigation glyph contrast [$report] (expected $expected glyphs) in $region")
    if (judge) {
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

  // While the activity is relaunched (rotation, theme, navigation mode) no compose hierarchy exists for a
  // moment: that reads as "not yet", not as a failure.
  private fun waitForText(text: String) =
    compose.waitUntil(10_000) { runCatching { compose.onNodeWithText(text).isDisplayed() }.getOrDefault(false) }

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

  /**
   * The busy CI emulator's launcher (it draws the three-button bar) sometimes stops responding, and its
   * "isn't responding" dialog then dims the app, takes the keyboard's focus and washes out the bar. Back
   * answers "Wait", as `scripts/ci/emulator-e2e.sh` does between its steps.
   */
  private fun dismissAnrDialog() {
    fun showing() = E2eShots.shell("dumpsys window").contains("Application Not Responding")
    if (!showing()) return
    // One Back only, then wait until the dialog is really gone: a second Back would reach the app.
    E2eShots.shell("input keyevent KEYCODE_BACK")
    repeat(10) {
      SystemClock.sleep(500)
      if (!showing()) return
    }
  }

  /**
   * Runs [tap] (a click on a text field) and waits for the keyboard. The emulator's keyboard
   * sometimes ignores a tap on a field that was just replaced; if it has not appeared after five
   * seconds, ask for it through the window's controller, as the field's own focus handling does.
   */
  private fun tapAndAwaitIme(tap: () -> Unit) {
    dismissAnrDialog()
    tap()
    val shown = runCatching { compose.waitUntil(5_000) { insets().isVisible(WindowInsetsCompat.Type.ime()) } }.isSuccess
    if (!shown) {
      compose.activityRule.scenario.onActivity {
        WindowCompat.getInsetsController(it.window, it.window.decorView).show(WindowInsetsCompat.Type.ime())
      }
      awaitIme(true)
    }
  }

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
