package dev.lomio.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNode
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.lomio.data.db.MessageRole
import dev.lomio.data.db.ModelState
import dev.lomio.data.settings.AppSettings
import dev.lomio.data.settings.ThemeMode
import dev.lomio.domain.Fit
import dev.lomio.domain.Storage.LastUsed
import dev.lomio.domain.UiMessage
import dev.lomio.llama.GenerationStats
import dev.lomio.llama.StopReason
import dev.lomio.ui.about.AboutScreen
import dev.lomio.ui.chat.ChatActions
import dev.lomio.ui.chat.ChatScreen
import dev.lomio.ui.chat.ChatUiState
import dev.lomio.ui.chat.ModelStatus
import dev.lomio.ui.chat.PickerModel
import dev.lomio.ui.models.ModelCardState
import dev.lomio.ui.models.ModelsActions
import dev.lomio.ui.models.ModelsScreen
import dev.lomio.ui.models.ModelsUiState
import dev.lomio.ui.search.SearchActions
import dev.lomio.ui.search.SearchResult
import dev.lomio.ui.search.SearchScreen
import dev.lomio.ui.search.SearchUiState
import dev.lomio.ui.settings.SettingsScreen
import dev.lomio.ui.storage.STORAGE_LIST_TAG
import dev.lomio.ui.storage.StorageActions
import dev.lomio.ui.storage.StorageModelRow
import dev.lomio.ui.storage.StorageScreen
import dev.lomio.ui.storage.StorageUiState
import dev.lomio.ui.theme.LomioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression tests for the interface bugs fixed in the December 2026 UI audit
 * (docs/ui-audit-2026-12.md; the ids UI-nn below are that document's). Each test fails on the
 * code before the fix and writes a screenshot (light and dark where the colours matter) that CI
 * posts on the pull request.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class UiAuditTest {
  @get:Rule val compose = createComposeRule()

  private fun setContent(dark: Boolean, fontScale: Float = 1f, content: @Composable () -> Unit) {
    compose.setContent {
      CompositionLocalProvider(LocalInspectionMode provides true) {
        LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) {
          val density = LocalDensity.current
          CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) { content() }
        }
      }
    }
    compose.waitForIdle()
  }

  private fun suffix(dark: Boolean) = if (dark) "dark" else "light"

  private fun shoot(name: String, dark: Boolean, fontScale: Float = 1f, content: @Composable () -> Unit) {
    setContent(dark, fontScale, content)
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${name}_${suffix(dark)}.png")
  }

  private val model = PickerModel("m1", "Qwen3 1.7B", "Q4_K_M", 1_280_000_000, loaded = true)

  private val reply =
    UiMessage(
      "a1",
      MessageRole.ASSISTANT,
      "Garlic, broad beans and winter lettuce.",
      stats = GenerationStats(38, 0, 41, 420, 95.0, 18.3, StopReason.EOS),
      versionIndex = 1,
      versionCount = 2,
    )

  private fun chat(vararg messages: UiMessage, name: String = "Qwen3 1.7B", status: ModelStatus = ModelStatus.LOADED) =
    ChatUiState(
      conversationId = "c1",
      title = "Planning the garden",
      modelName = name,
      modelStatus = status,
      downloadedModels = listOf(model),
      messages = messages.toList(),
    )

  // UI-04: deleting a chat from the top-bar menu asked for no confirmation.
  @OptIn(ExperimentalRoborazziApi::class)
  private fun deleteChat(dark: Boolean) {
    var deleted = 0
    setContent(dark) { ChatScreen(chat(reply), ChatActions(onDelete = { deleted++ })) }
    compose.onNodeWithContentDescription("More").performClick()
    compose.onNodeWithText("Delete").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Delete chat?").assertExists()
    assertEquals("the menu item must only open the confirmation", 0, deleted)
    captureScreenRoboImage("build/outputs/roborazzi/chat_delete_chat_${suffix(dark)}.png")
    compose.onNodeWithText("Delete").performClick()
    compose.waitForIdle()
    assertEquals(1, deleted)
  }

  @Test fun deleteChatAsksFirstLight() = deleteChat(dark = false)

  @Test fun deleteChatAsksFirstDark() = deleteChat(dark = true)

  // UI-05: the trash button on a downloaded model removed the file at once.
  private val readyModel =
    ModelCardState(
      id = "m1",
      name = "Qwen3 1.7B",
      subtitle = "unsloth/Qwen3-1.7B-GGUF",
      quant = "Q4_K_M",
      sizeBytes = 1_280_000_000,
      params = 1_720_000_000,
      contextLength = 40960,
      fit = Fit.FITS,
    )

  @OptIn(ExperimentalRoborazziApi::class)
  private fun deleteModel(dark: Boolean) {
    val deleted = mutableListOf<String>()
    setContent(dark) { ModelsScreen(ModelsUiState(models = listOf(readyModel)), ModelsActions(onDelete = { deleted += it })) }
    compose.onNodeWithContentDescription("Delete Qwen3 1.7B").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Delete Qwen3 1.7B?").assertExists()
    assertTrue("the trash button must only open the confirmation", deleted.isEmpty())
    captureScreenRoboImage("build/outputs/roborazzi/models_delete_dialog_${suffix(dark)}.png")
    compose.onNodeWithText("Delete").performClick()
    compose.waitForIdle()
    assertEquals(listOf("m1"), deleted)
  }

  @Test fun deleteModelAsksFirstLight() = deleteModel(dark = false)

  @Test fun deleteModelAsksFirstDark() = deleteModel(dark = true)

  // UI-06: with many downloaded models the picker sheet could not scroll to "Manage models".
  @OptIn(ExperimentalRoborazziApi::class)
  @Test
  fun modelPickerScrollsWithManyModels() {
    val many = List(16) { PickerModel("m$it", "Model %02d".format(it), "Q4_K_M", 1_000_000_000L + it, loaded = it == 0) }
    setContent(dark = false) { ChatScreen(chat(reply).copy(downloadedModels = many), ChatActions()) }
    compose.onNodeWithContentDescription("Choose model").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Manage models").performScrollTo()
    compose.onNodeWithText("Manage models").assertIsDisplayed()
    captureScreenRoboImage("build/outputs/roborazzi/chat_model_picker_many_light.png")
  }

  // UI-07: a long model name pushed the chevron (and the state) out of the top bar.
  private fun longModelName(dark: Boolean) {
    setContent(dark) { ChatScreen(chat(reply, name = "Qwen3-Coder-30B-A3B-Instruct-UD-Q4_K_XL"), ChatActions()) }
    val chevron = compose.onNodeWithContentDescription("Choose model", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
    assertTrue("chevron has no room: $chevron", chevron.width > 0f)
    assertTrue("chevron outside the window: $chevron", chevron.right <= root.right)
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/chat_long_model_name_${suffix(dark)}.png")
  }

  @Test fun longModelNameKeepsChevronLight() = longModelName(dark = false)

  @Test fun longModelNameKeepsChevronDark() = longModelName(dark = true)

  // UI-08: the model state was a coloured dot only.
  @Test
  fun modelStateIsAvailableAsText() {
    setContent(dark = false) { ChatScreen(chat(reply), ChatActions()) }
    compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Loaded")).assertExists()
  }

  // UI-09: message action buttons were 32-36dp, below the 48dp touch target.
  @Test
  fun messageButtonsAreFortyEightDp() {
    setContent(dark = false) { ChatScreen(chat(reply), ChatActions()) }
    for (label in listOf("Copy", "Regenerate", "Share", "More actions", "Previous version", "Next version")) {
      val node = compose.onNodeWithContentDescription(label)
      node.assertTouchHeightIsEqualTo(48.dp)
      node.assertTouchWidthIsEqualTo(48.dp)
    }
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/chat_message_footer_light.png")
  }

  // UI-10: the "no models" / "load a model" pages were fixed-height and clipped in landscape.
  @Test
  @Config(qualifiers = "+land")
  fun emptyStateScrollsInLandscape() {
    setContent(dark = false) { ChatScreen(ChatUiState(), ChatActions()) }
    compose.onNode(hasScrollAction()).assertExists()
    compose.onNodeWithText("Browse models").performScrollTo().assertIsDisplayed()
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/chat_no_models_landscape_light.png")
  }

  // UI-11: search results ran the role into the text ("You:Plan ...").
  private val hit =
    SearchResult("m1", "p", "Trip plan: Kyoto", MessageRole.USER, 1_794_000_000_000L, "Plan three days in Kyoto in April")

  @Test
  fun searchResultSeparatesRoleFromText() {
    setContent(dark = false) {
      SearchScreen(SearchUiState(query = "kyoto", searched = true, results = listOf(hit)), SearchActions())
    }
    compose.onNodeWithText("You: Plan three days in Kyoto", substring = true).assertExists()
  }

  // UI-12: while a search ran, the page flashed "0 messages".
  @Test
  fun searchInFlightShowsNoCount() {
    setContent(dark = false) { SearchScreen(SearchUiState(query = "kyoto", searched = false), SearchActions()) }
    compose.onAllNodesWithText("0 messages").assertCountEquals(0)
  }

  // UI-13: the About page did not scroll, so large text cut off the licence and source lines.
  private fun aboutLargeFont(dark: Boolean) {
    setContent(dark, fontScale = 2f) { AboutScreen("1.0.0", onOpenDrawer = {}) }
    compose.onNode(hasScrollAction()).assertExists()
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/about_large_font_${suffix(dark)}.png")
  }

  @Test fun aboutScrollsLight() = aboutLargeFont(dark = false)

  @Test fun aboutScrollsDark() = aboutLargeFont(dark = true)

  // UI-14: settings switches had no label for screen readers (title and switch were separate).
  @Test
  fun settingsSwitchIsOneLabelledToggle() {
    setContent(dark = false) { SettingsScreen(AppSettings(), {}, {}) }
    compose.onNode(isToggleable() and hasText("Show generation stats")).assertExists()
    compose.onNode(isToggleable() and hasText("Dynamic color")).assertExists()
  }

  // UI-15: sliders were announced without their name.
  @Test
  fun settingsSliderIsNamed() {
    setContent(dark = false) { SettingsScreen(AppSettings(), {}, {}) }
    compose.onNodeWithContentDescription("Temperature").assertExists()
  }

  // UI-16: the download progress line was squeezed between the buttons (wrapped every few
  // characters with large text).
  private fun downloadLargeFont(dark: Boolean) {
    val downloading =
      readyModel.copy(
        id = "d1",
        name = "Gemma 3 4B it",
        subtitle = "unsloth/gemma-3-4b-it-GGUF",
        sizeBytes = 2_370_000_000,
        state = ModelState.DOWNLOADING,
        bytesDone = 1_420_000_000,
        loaded = false,
      )
    shoot("models_downloads_large_font", dark, fontScale = 1.6f) { ModelsScreen(ModelsUiState(models = listOf(downloading)), ModelsActions()) }
    compose.onNodeWithText("59%", substring = true).assertExists()
  }

  @Test fun downloadRowLargeFontLight() = downloadLargeFont(dark = false)

  @Test fun downloadRowLargeFontDark() = downloadLargeFont(dark = true)

  // UI-17: the Storage list ignored its 720dp cap and stretched across tablets.
  @Test
  @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
  fun storageListIsCappedOnTablets() {
    val state =
      StorageUiState(
        loading = false,
        volumeBytes = 128_000_000_000,
        freeBytes = 41_300_000_000,
        models = listOf(StorageModelRow("l3", "Llama 3.2 3B", "Q4_0", 1_921_909_280, LastUsed.Today, loaded = true)),
        chatsBytes = 3_400_000,
        cacheBytes = 12_600_000,
      )
    shoot("storage_tablet", dark = false) { StorageScreen(state, StorageActions()) }
    compose.onNodeWithTag(STORAGE_LIST_TAG).assertWidthIsEqualTo(720.dp)
  }
}
