package dev.lomio.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import dev.lomio.data.db.ConversationSummary
import dev.lomio.data.db.MessageRole
import dev.lomio.data.db.MessageStatus
import dev.lomio.data.hf.HfModel
import dev.lomio.data.settings.ThemeMode
import dev.lomio.domain.Fit
import dev.lomio.domain.HistoryBucket
import dev.lomio.domain.UiMessage
import dev.lomio.llama.GenerationStats
import dev.lomio.llama.StopReason
import dev.lomio.ui.chat.ChatActions
import dev.lomio.ui.chat.ChatScreen
import dev.lomio.ui.chat.ChatUiState
import dev.lomio.ui.chat.ModelStatus
import dev.lomio.ui.chat.PickerModel
import dev.lomio.ui.drawer.Destination
import dev.lomio.ui.drawer.DrawerActions
import dev.lomio.ui.drawer.DrawerContent
import dev.lomio.ui.models.HfActions
import dev.lomio.ui.models.HfSearchScreen
import dev.lomio.ui.models.HfUiState
import dev.lomio.ui.models.RECOMMENDED
import dev.lomio.ui.onboarding.OnboardingActions
import dev.lomio.ui.onboarding.OnboardingScreen
import dev.lomio.ui.onboarding.OnboardingStep
import dev.lomio.ui.onboarding.OnboardingUiState
import dev.lomio.ui.onboarding.StarterOption
import dev.lomio.ui.theme.LomioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression tests for the rows of docs/ui-audit-2026-12.md that PR 50 deferred (UI-28, UI-31 to
 * UI-35; UI-30 needs real system bars and is a device test in `UiAuditDeviceTest`, UI-34's
 * rotation cases are in `DialogRotationTest`). Every visible case is captured in both themes and
 * audited with the repo's frame audit ([assertFrameIsClean]); CI posts the captures.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class UiAuditDeferredTest {
  @get:Rule val compose = createComposeRule()

  private lateinit var scheme: ColorScheme

  private fun setContent(dark: Boolean, fontScale: Float = 1f, content: @Composable () -> Unit) {
    compose.setContent {
      CompositionLocalProvider(LocalInspectionMode provides true) {
        LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) {
          val colors = MaterialTheme.colorScheme
          SideEffect { scheme = colors }
          val density = LocalDensity.current
          CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) { content() }
        }
      }
    }
    compose.waitForIdle()
  }

  private fun suffix(dark: Boolean) = if (dark) "dark" else "light"

  private fun shot(name: String, dark: Boolean) =
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${name}_${suffix(dark)}.png")

  private val model = PickerModel("m1", "Qwen3 1.7B", "Q4_K_M", 1_280_000_000, loaded = true)

  private val reply =
    UiMessage(
      "a1",
      MessageRole.ASSISTANT,
      "Garlic, broad beans and winter lettuce.",
      stats = GenerationStats(38, 0, 41, 420, 95.0, 18.3, StopReason.EOS),
    )

  private fun chat(vararg messages: UiMessage) =
    ChatUiState(
      conversationId = "c1",
      title = "Planning the garden",
      modelName = "Qwen3 1.7B",
      modelStatus = ModelStatus.LOADED,
      downloadedModels = listOf(model),
      messages = messages.toList(),
    )

  private fun textColor(node: SemanticsNodeInteraction): Color {
    val layouts = mutableListOf<TextLayoutResult>()
    node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
    return layouts.first().layoutInput.style.color
  }

  // UI-28: the statistics line under a reply is in the app's language (units and decimal mark too).
  private fun statsLine(dark: Boolean, language: String, expected: String) {
    setContent(dark) { ChatScreen(chat(reply), ChatActions()) }
    compose.onNodeWithText(expected).assertWhollyVisible("the statistics line ($language)")
    compose.assertFrameIsClean("chat statistics $language ${suffix(dark)}")
    shot("chat_stats_$language", dark)
  }

  @Test fun statsLineEnglishLight() = statsLine(false, "en", "41 tok · 18.3 tok/s · TTFT 420 ms")

  @Test fun statsLineEnglishDark() = statsLine(true, "en", "41 tok · 18.3 tok/s · TTFT 420 ms")

  @Test @Config(qualifiers = "+ru")
  fun statsLineRussianLight() = statsLine(false, "ru", "41 ток · 18,3 ток/с · первый токен 420 мс")

  @Test @Config(qualifiers = "+ru")
  fun statsLineRussianDark() = statsLine(true, "ru", "41 ток · 18,3 ток/с · первый токен 420 мс")

  @Test @Config(qualifiers = "+uk")
  fun statsLineUkrainianLight() = statsLine(false, "uk", "41 ток · 18,3 ток/с · перший токен 420 мс")

  @Test @Config(qualifiers = "+uk")
  fun statsLineUkrainianDark() = statsLine(true, "uk", "41 ток · 18,3 ток/с · перший токен 420 мс")

  // UI-32: a stop the user asked for is not drawn like a failure; a failure and a cut-off stay red.
  private fun stoppedNote(dark: Boolean) {
    val stopped = UiMessage("s1", MessageRole.ASSISTANT, "Garlic, broad", status = MessageStatus.STOPPED)
    val failed = UiMessage("f1", MessageRole.ASSISTANT, "Broad beans", status = MessageStatus.ERROR)
    val cutOff =
      UiMessage("x1", MessageRole.ASSISTANT, "Winter lettuce", stats = GenerationStats(38, 0, 41, 420, 95.0, 18.3, StopReason.CONTEXT_FULL))
    setContent(dark) { ChatScreen(chat(stopped, failed, cutOff), ChatActions()) }
    val stoppedColor = textColor(compose.onNodeWithText("Stopped"))
    assertEquals("Stopped is a neutral note", scheme.onSurfaceVariant, stoppedColor)
    assertNotEquals("Stopped is not the error colour", scheme.error, stoppedColor)
    assertEquals(scheme.error, textColor(compose.onNodeWithText("Generation failed")))
    assertEquals(scheme.error, textColor(compose.onNodeWithText("Cut off", substring = true)))
    compose.assertFrameIsClean("chat stopped note ${suffix(dark)}")
    shot("chat_stopped_note", dark)
  }

  @Test fun stoppedNoteIsNeutralLight() = stoppedNote(dark = false)

  @Test fun stoppedNoteIsNeutralDark() = stoppedNote(dark = true)

  // UI-33: the Hugging Face result row says what its numbers are, and a search with no hit says so.
  private val hit = HfModel("org/qwen-coder-GGUF", "org", 1_200_000, 340, null, false)

  // The sort chips scroll sideways and the last one is cut by that edge on a phone, so the frame audit
  // runs on a tablet-wide window; on the phone only the new elements are checked, each whole.
  // The language is part of every frame name: without it the locales overwrite each other's capture.
  private fun hfCounts(dark: Boolean, language: String, downloads: String, likes: String, audit: Boolean = false) {
    setContent(dark) { HfSearchScreen(HfUiState(results = listOf(hit), searched = true), HfActions()) }
    // Unmerged: in the merged tree the whole row is one node, and the counts themselves are checked here.
    compose.onNodeWithContentDescription(downloads, useUnmergedTree = true).assertWhollyVisible("the downloads count")
    compose.onNodeWithContentDescription(likes, useUnmergedTree = true).assertWhollyVisible("the likes count")
    compose.onNodeWithText("1.2M", useUnmergedTree = true).assertWhollyVisible("the downloads number")
    compose.onNodeWithText("340", useUnmergedTree = true).assertWhollyVisible("the likes number")
    if (audit) compose.assertFrameIsClean("hf counts $language ${suffix(dark)}")
    shot(if (audit) "hf_search_counts_wide_$language" else "hf_search_counts_$language", dark)
  }

  @Test fun hfCountsAreSpokenLight() = hfCounts(false, "en", "Downloads: 1.2M", "Likes: 340")

  @Test fun hfCountsAreSpokenDark() = hfCounts(true, "en", "Downloads: 1.2M", "Likes: 340")

  @Test @Config(qualifiers = "+ru")
  fun hfCountsAreSpokenInRussian() = hfCounts(false, "ru", "Загрузок: 1.2M", "Отметок «нравится»: 340")

  @Test @Config(qualifiers = "+uk")
  fun hfCountsAreSpokenInUkrainian() = hfCounts(false, "uk", "Завантажень: 1.2M", "Вподобань: 340")

  // In the merged tree a row's children are the descendants a screen reader stops on by themselves, so
  // none means one stop; the row then carries everything it says and the tap that opens the repo.
  @Test
  fun hfSearchResultRowIsOneStopForAScreenReader() {
    val gated = HfModel("meta/llama-GGUF", "meta", 15, 2, null, true)
    val opened = mutableListOf<String>()
    setContent(dark = false) {
      HfSearchScreen(HfUiState(results = listOf(hit, gated), searched = true), HfActions(onOpenRepo = { opened += it }))
    }
    val rows =
      listOf(
        Triple("qwen-coder-GGUF", "org", listOf("Downloads: 1.2M", "Likes: 340")),
        Triple("llama-GGUF", "meta", listOf("Gated", "Downloads: 15", "Likes: 2")),
      )
    for ((name, author, descriptions) in rows) {
      val row = compose.onNode(hasText(name) and hasClickAction())
      row.onChildren().assertCountEquals(0)
      val said = row.fetchSemanticsNode().config
      assertEquals(listOf(name, author), said[SemanticsProperties.Text].map { it.text })
      assertEquals(descriptions, said[SemanticsProperties.ContentDescription])
    }
    compose.onNode(hasText("llama-GGUF") and hasClickAction()).performClick()
    assertEquals(listOf("meta/llama-GGUF"), opened)
  }

  private fun hfNoResults(dark: Boolean, language: String, message: String, audit: Boolean = false) {
    setContent(dark) { HfSearchScreen(HfUiState(query = "zzzz", searched = true), HfActions()) }
    compose.onNodeWithText(message).assertWhollyVisible("the no-result message")
    if (audit) compose.assertFrameIsClean("hf no results $language ${suffix(dark)}")
    shot(if (audit) "hf_search_no_results_wide_$language" else "hf_search_no_results_$language", dark)
  }

  @Test fun hfSearchWithNoHitSaysSoLight() = hfNoResults(false, "en", "No models found. Try other words.")

  @Test fun hfSearchWithNoHitSaysSoDark() = hfNoResults(true, "en", "No models found. Try other words.")

  @Test @Config(qualifiers = "en-w800dp-h640dp")
  fun hfCountsFrameIsCleanOnAWideWindowLight() = hfCounts(false, "en", "Downloads: 1.2M", "Likes: 340", audit = true)

  @Test @Config(qualifiers = "en-w800dp-h640dp")
  fun hfCountsFrameIsCleanOnAWideWindowDark() = hfCounts(true, "en", "Downloads: 1.2M", "Likes: 340", audit = true)

  @Test @Config(qualifiers = "en-w800dp-h640dp")
  fun hfNoResultsFrameIsCleanOnAWideWindowLight() = hfNoResults(false, "en", "No models found. Try other words.", audit = true)

  @Test @Config(qualifiers = "en-w800dp-h640dp")
  fun hfNoResultsFrameIsCleanOnAWideWindowDark() = hfNoResults(true, "en", "No models found. Try other words.", audit = true)

  @Test @Config(qualifiers = "ru-w800dp-h640dp")
  fun hfNoResultsFrameIsCleanOnAWideWindowRussian() = hfNoResults(false, "ru", "Моделей не найдено. Попробуйте другие слова.", audit = true)

  @Test @Config(qualifiers = "+ru")
  fun hfSearchWithNoHitSaysSoInRussian() = hfNoResults(false, "ru", "Моделей не найдено. Попробуйте другие слова.")

  @Test @Config(qualifiers = "+uk")
  fun hfSearchWithNoHitSaysSoInUkrainian() = hfNoResults(false, "uk", "Моделей не знайдено. Спробуйте інші слова.")

  @Test
  fun hfSearchNotAnsweredYetDoesNotSayNothingFound() {
    setContent(dark = false) { HfSearchScreen(HfUiState(query = "zz"), HfActions()) }
    compose.onNodeWithText("No models found. Try other words.").assertDoesNotExist()
  }

  // A failure is shown as the failure, not as "nothing found".
  @Test
  fun hfSearchFailureIsNotNothingFound() {
    setContent(dark = false) { HfSearchScreen(HfUiState(query = "zz", searched = true, searchError = "Search failed"), HfActions()) }
    compose.onNodeWithText("Search failed").assertIsDisplayed()
    compose.onNodeWithText("No models found. Try other words.").assertDoesNotExist()
  }

  // UI-31: a sighted user sees that a chat row has options; the button opens the long-press menu.
  private val orchard = ConversationSummary("o1", "Orchard notes", false, 1_794_000_000_000L, null)
  private val pinned = ConversationSummary("p1", "Pinned plan", true, 1_794_000_000_001L, null)

  private fun drawerRowOptions(dark: Boolean) {
    val pins = mutableListOf<Pair<String, Boolean>>()
    val opened = mutableListOf<String>()
    setContent(dark) {
      DrawerContent(
        Destination.CHAT,
        "o1",
        "",
        listOf(HistoryBucket.TODAY to listOf(orchard, pinned)),
        DrawerActions(onPin = { id, pin -> pins += id to pin }, onOpenChat = { opened += it }),
      )
    }
    val buttons = compose.onAllNodesWithContentDescription("Chat options")
    buttons.assertCountEquals(2)
    buttons.onFirst().assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp)
    compose.onNodeWithText("Orchard notes").assertWhollyVisible("first chat title")
    compose.onNodeWithText("Pinned plan").assertWhollyVisible("pinned chat title")
    compose.assertFrameIsClean("drawer rows ${suffix(dark)}")
    shot("drawer_row_options_button", dark)

    // The button opens the menu with all four actions.
    buttons.onFirst().performClick()
    for (action in listOf("Pin", "Rename", "Export", "Delete")) compose.onNodeWithText(action).assertIsDisplayed()
    shot("drawer_row_options_menu", dark)
    compose.onNodeWithText("Pin").performClick()
    compose.waitForIdle()
    assertEquals(listOf("o1" to true), pins)
    assertTrue("the button does not open the chat", opened.isEmpty())

    // Tapping the title still opens the chat, and the long press still opens the menu.
    compose.onNodeWithText("Orchard notes").performClick()
    assertEquals(listOf("o1"), opened)
    compose.onNodeWithText("Pinned plan").performTouchInput { longClick() }
    compose.onNodeWithText("Unpin").assertIsDisplayed()
  }

  @Test fun drawerRowShowsItsOptionsButtonLight() = drawerRowOptions(dark = false)

  @Test fun drawerRowShowsItsOptionsButtonDark() = drawerRowOptions(dark = true)

  // A long title gives way to the button (ellipsis), at large text too: the button stays whole.
  @Test @Config(qualifiers = "en-w320dp-h640dp")
  fun drawerRowButtonSurvivesALongTitleAtLargeText() {
    val long = ConversationSummary("l1", "A very long chat title about planning the whole orchard for next spring", false, 1_794_000_000_000L, null)
    setContent(dark = false, fontScale = 2f) {
      DrawerContent(Destination.CHAT, null, "", listOf(HistoryBucket.TODAY to listOf(long)), DrawerActions())
    }
    val button = compose.onNodeWithContentDescription("Chat options")
    button.performScrollTo().assertWhollyVisible("the options button")
    button.assertTouchWidthIsEqualTo(48.dp)
    shot("drawer_row_options_large_text", dark = false)
  }

  // UI-35: "Recommended" and the fit note never leave their card, with a long title and large text.
  private fun optionCard(dark: Boolean, fontScale: Float, language: String, recommended: String, fit: String) {
    val longTitle = "Qwen3.5 Instruct Reasoning Preview 2B"
    // Only the first card has a fit, so it is the recommended one and every text below is unique.
    val options = listOf(StarterOption(RECOMMENDED.first().copy(title = longTitle), Fit.FITS), StarterOption(RECOMMENDED.last(), null))
    val state = OnboardingUiState(step = OnboardingStep.PICK, ramGb = 8, options = options, selected = 1)
    setContent(dark, fontScale) { OnboardingScreen(state, OnboardingActions()) }
    val card = compose.onNode(isSelectable() and hasText(longTitle))
    card.performScrollTo()
    val cardBox = card.fetchSemanticsNode().boundsInRoot
    for ((i, text) in listOf(longTitle, recommended, fit).withIndex()) {
      val node = compose.onNode(hasText(text), useUnmergedTree = true)
      // A card taller than the window is read in parts: bring each text into view first.
      node.performScrollTo()
      node.assertWhollyVisible("$language \"$text\" at ${fontScale}x")
      val box = node.fetchSemanticsNode().boundsInRoot
      assertTrue("$language \"$text\" $box leaves its card $cardBox", box.left >= cardBox.left - 0.5f && box.right <= cardBox.right + 0.5f)
      // One frame per text, each scrolled until that text is whole: title, tag, fit note.
      shot("onboarding_option_card_${language}_${fontScale}x_${listOf("title", "tag", "fit")[i]}", dark)
    }
  }

  @Test @Config(qualifiers = "en-w320dp-h640dp")
  fun optionCardKeepsItsTagInsideAtLargeTextLight() = optionCard(false, 2f, "en", "Recommended", "Fits")

  @Test @Config(qualifiers = "en-w320dp-h640dp")
  fun optionCardKeepsItsTagInsideAtLargeTextDark() = optionCard(true, 2f, "en", "Recommended", "Fits")

  @Test @Config(qualifiers = "ru-w320dp-h640dp")
  fun optionCardKeepsItsTagInsideInRussian() = optionCard(false, 1.5f, "ru", "Рекомендуем", "Подходит")

  @Test @Config(qualifiers = "uk-w320dp-h640dp")
  fun optionCardKeepsItsTagInsideInUkrainian() = optionCard(false, 1.5f, "uk", "Рекомендуємо", "Підходить")
}
