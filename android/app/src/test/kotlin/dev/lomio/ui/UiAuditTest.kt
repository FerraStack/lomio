package dev.lomio.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.lomio.R
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onFirst
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import dev.lomio.data.db.ConversationSummary
import dev.lomio.data.db.MessageStatus
import dev.lomio.data.hf.HfFile
import dev.lomio.data.hf.HfModel
import dev.lomio.ui.models.HfFileRow
import dev.lomio.domain.HistoryBucket
import dev.lomio.ui.bench.BENCH_CONTENT_TAG
import dev.lomio.ui.bench.BenchProfile
import dev.lomio.ui.bench.BenchUiState
import dev.lomio.ui.bench.BenchmarkScreen
import dev.lomio.ui.chat.COMPOSER_KEYBOARD_OPTIONS
import dev.lomio.ui.components.LocalPermanentDrawer
import dev.lomio.ui.drawer.Destination
import dev.lomio.ui.drawer.DrawerActions
import dev.lomio.ui.drawer.DrawerContent
import dev.lomio.ui.models.HfActions
import dev.lomio.ui.models.HfSearchScreen
import dev.lomio.ui.models.HfUiState
import dev.lomio.ui.models.MODELS_ADD_TAG
import dev.lomio.ui.models.MODEL_SETTINGS_CONTENT_TAG
import dev.lomio.ui.settings.TOKEN_KEYBOARD_OPTIONS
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
import dev.lomio.ui.models.ModelSettingsActions
import dev.lomio.ui.models.ModelSettingsScreen
import dev.lomio.ui.models.ModelSettingsUiState
import dev.lomio.ui.models.ModelsActions
import dev.lomio.ui.models.ModelsScreen
import dev.lomio.ui.models.ModelsUiState
import dev.lomio.ui.models.RECOMMENDED
import dev.lomio.ui.models.RecommendedCardState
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
import dev.lomio.ui.storage.freeLegendOutline
import dev.lomio.ui.theme.LomioTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression tests for the interface bugs fixed in the December 2026 UI audit
 * (docs/ui-audit-2026-12.md; the ids UI-nn below are that document's). CI posts the captures
 * on the pull request.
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
    val deleted = mutableListOf<String>()
    setContent(dark) { ChatScreen(chat(reply), ChatActions(onDelete = { deleted += it })) }
    openDelete()
    assertTrue("the menu item must only open the confirmation", deleted.isEmpty())
    captureScreenRoboImage("build/outputs/roborazzi/chat_delete_chat_${suffix(dark)}.png")
    compose.onNodeWithText("Delete").performClick()
    compose.waitForIdle()
    assertEquals(listOf("c1"), deleted)
  }

  private fun openDelete() {
    compose.onNodeWithContentDescription("More").performClick()
    compose.onNodeWithText("Delete").performClick()
    compose.onNodeWithText("Delete chat?").assertIsDisplayed()
  }

  @Test
  fun cancelAndChatSwitchNeverDelete() {
    val selected = mutableStateOf(chat(reply))
    val deleted = mutableListOf<String>()
    setContent(dark = false) {
      ChatScreen(selected.value, ChatActions(onDelete = { deleted += it }))
    }
    openDelete()
    compose.onNodeWithText("Cancel").performClick()
    compose.onNodeWithText("Delete chat?").assertDoesNotExist()
    openDelete()
    // A launcher shortcut can update the ID before Room delivers the new title.
    compose.runOnIdle { selected.value = selected.value.copy(conversationId = "c2") }
    compose.onNodeWithText("Delete chat?").assertDoesNotExist()
    compose.runOnIdle { selected.value = selected.value.copy(title = "Planning the trip") }
    openDelete()
    compose.onNodeWithText("“Planning the trip” and all its messages", substring = true).assertIsDisplayed()
    compose.onNodeWithText("Cancel").performClick()
    assertTrue(deleted.isEmpty())
  }

  // UI-36: an edit started in one chat must not follow the user into another chat.
  @Test
  fun editStateIsDroppedWhenAnotherChatOpens() {
    val selected = mutableStateOf(chat(UiMessage("q1", MessageRole.USER, "Plan the garden beds"), reply))
    val edits = mutableListOf<Pair<String, String>>()
    val sends = mutableListOf<String>()
    setContent(dark = false) {
      ChatScreen(selected.value, ChatActions(onEdit = { id, text -> edits += id to text }, onSend = { sends += it }))
    }
    compose.onNodeWithText("Plan the garden beds").performTouchInput { longClick() }
    compose.onNodeWithText("Edit").performClick()
    val banner = "Editing message · sends as a new version"
    compose.onNodeWithText(banner).assertIsDisplayed()

    // Another existing chat opens (drawer or shortcut) without leaving the chat screen.
    compose.runOnIdle {
      selected.value =
        selected.value.copy(conversationId = "c2", messages = listOf(UiMessage("b1", MessageRole.USER, "Plan the orchard")))
    }
    compose.waitForIdle()
    compose.onNodeWithText(banner).assertDoesNotExist()
    compose.onNode(hasSetTextAction()).performTextInput("A new question")
    compose.onNodeWithContentDescription("Send").performClick()
    assertTrue("a stale edit was submitted into the other chat: $edits", edits.isEmpty())
    assertEquals(listOf("A new question"), sends)
  }

  private fun switchToChatTwo(selected: androidx.compose.runtime.MutableState<ChatUiState>) {
    compose.runOnIdle {
      selected.value =
        selected.value.copy(conversationId = "c2", title = "Planning the trip", messages = listOf(UiMessage("b1", MessageRole.USER, "Plan the orchard")))
    }
    compose.waitForIdle()
  }

  // The message-delete dialog names a message of the chat it was opened in. A shortcut switch must
  // close it; confirming afterwards must not reach the other chat. Same chat: Delete still works.
  @OptIn(ExperimentalRoborazziApi::class)
  private fun messageDeleteScenario(dark: Boolean) {
    val selected = mutableStateOf(chat(UiMessage("q1", MessageRole.USER, "Plan the garden beds"), reply))
    val deleted = mutableListOf<String>()
    setContent(dark) { ChatScreen(selected.value, ChatActions(onDeleteMessage = { chatId, id -> deleted += "$chatId/$id" })) }
    fun openMessageDelete() {
      compose.onNodeWithText("Plan the garden beds").performTouchInput { longClick() }
      compose.onNodeWithText("Delete").performClick()
      compose.onNodeWithText("Delete message?").assertIsDisplayed()
    }
    openMessageDelete()
    captureScreenRoboImage("build/outputs/roborazzi/chat_delete_message_dialog_${suffix(dark)}.png")
    switchToChatTwo(selected)
    compose.onNodeWithText("Delete message?").assertDoesNotExist()
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/chat_after_switch_${suffix(dark)}.png")
    assertTrue("nothing may be deleted by a dialog of another chat: $deleted", deleted.isEmpty())
    // Back in the original chat the dialog stays closed, and a new one still deletes its message.
    compose.runOnIdle { selected.value = chat(UiMessage("q1", MessageRole.USER, "Plan the garden beds"), reply) }
    compose.waitForIdle()
    compose.onNodeWithText("Delete message?").assertDoesNotExist()
    openMessageDelete()
    compose.onAllNodesWithText("Delete").onLast().performClick()
    compose.waitForIdle()
    assertEquals("the delete names the chat the dialog was opened in", listOf("c1/q1"), deleted)
  }

  @Test fun messageDeleteDialogClosesOnChatSwitchLight() = messageDeleteScenario(dark = false)

  @Test fun messageDeleteDialogClosesOnChatSwitchDark() = messageDeleteScenario(dark = true)

  // System prompt and Rename dialogs keep a draft; saving after a switch wrote it into the other chat.
  @OptIn(ExperimentalRoborazziApi::class)
  private fun textDialogClosesOnSwitch(menuItem: String, dialogTitle: String, name: String, dark: Boolean) {
    val selected = mutableStateOf(chat(UiMessage("q1", MessageRole.USER, "Plan the garden beds"), reply))
    val renames = mutableListOf<String>()
    val prompts = mutableListOf<String>()
    setContent(dark) {
      ChatScreen(
        selected.value,
        ChatActions(onRename = { chatId, t -> renames += "$chatId/$t" }, onSetSystemPrompt = { chatId, p -> prompts += "$chatId/$p" }),
      )
    }
    compose.onNodeWithContentDescription("More").performClick()
    compose.onNodeWithText(menuItem, substring = true).performClick()
    compose.onNodeWithText(dialogTitle).assertIsDisplayed()
    captureScreenRoboImage("build/outputs/roborazzi/${name}_dialog_${suffix(dark)}.png")
    switchToChatTwo(selected)
    compose.onNodeWithText(dialogTitle).assertDoesNotExist()
    compose.onNodeWithText("Save").assertDoesNotExist()
    assertTrue("a draft from the other chat was saved: $renames $prompts", renames.isEmpty() && prompts.isEmpty())
    // Switching back must not resurrect the stale dialog either.
    compose.runOnIdle { selected.value = chat(UiMessage("q1", MessageRole.USER, "Plan the garden beds"), reply) }
    compose.waitForIdle()
    compose.onNodeWithText(dialogTitle).assertDoesNotExist()
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${name}_after_switch_back_${suffix(dark)}.png")
  }

  // Save hands the receiver the chat the dialog was opened in, so a Save that is delivered after the
  // chat switched (ChatEditsTest) can be told apart from one for the open chat.
  private fun textDialogSaveNamesItsChat(menuItem: String, dialogTitle: String, sink: (List<String>, List<String>) -> List<String>) {
    val renames = mutableListOf<String>()
    val prompts = mutableListOf<String>()
    setContent(dark = false) {
      ChatScreen(
        chat(reply),
        ChatActions(onRename = { chatId, t -> renames += "$chatId/$t" }, onSetSystemPrompt = { chatId, p -> prompts += "$chatId/$p" }),
      )
    }
    compose.onNodeWithContentDescription("More").performClick()
    compose.onNodeWithText(menuItem, substring = true).performClick()
    compose.onNodeWithText(dialogTitle).assertIsDisplayed()
    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("Spring")
    compose.onNodeWithText("Save").performClick()
    compose.waitForIdle()
    val saved = sink(renames, prompts)
    assertEquals(1, saved.size)
    assertTrue("saved as ${saved.single()}", saved.single().startsWith("c1/") && saved.single().endsWith("Spring"))
    assertTrue("the other write must stay untouched: $renames $prompts", (renames + prompts).size == 1)
  }

  @Test fun renameSaveNamesItsChat() = textDialogSaveNamesItsChat("Rename", "Rename chat") { r, _ -> r }

  @Test
  fun systemPromptSaveNamesItsChat() = textDialogSaveNamesItsChat("System prompt", "System prompt (this chat)") { _, p -> p }

  @Test fun renameDialogClosesOnChatSwitchLight() = textDialogClosesOnSwitch("Rename", "Rename chat", "chat_rename", dark = false)

  @Test fun renameDialogClosesOnChatSwitchDark() = textDialogClosesOnSwitch("Rename", "Rename chat", "chat_rename", dark = true)

  @Test
  fun systemPromptDialogClosesOnChatSwitchLight() =
    textDialogClosesOnSwitch("System prompt", "System prompt (this chat)", "chat_system_prompt", dark = false)

  @Test
  fun systemPromptDialogClosesOnChatSwitchDark() =
    textDialogClosesOnSwitch("System prompt", "System prompt (this chat)", "chat_system_prompt", dark = true)

  // The Hugging Face repo that is open while a search failure is held: the repo's files stay on
  // screen and the failure does not take over the repo pane.
  private fun hfRepoDuringSearchFailure(dark: Boolean) {
    val file = HfFile("org/qwen-coder-GGUF", "qwen-coder-Q4_K_M.gguf", 4_000_000_000, null)
    setContent(dark) {
      HfSearchScreen(
        HfUiState(
          query = "qwen coder",
          repo = "org/qwen-coder-GGUF",
          files = listOf(HfFileRow(file, Fit.FITS, alreadyAdded = false)),
          searchError = "Couldn't reach Hugging Face",
        ),
        HfActions(),
      )
    }
    compose.onNodeWithText("qwen-coder-Q4_K_M.gguf").assertIsDisplayed()
    compose.onNodeWithText("Couldn't reach Hugging Face").assertDoesNotExist()
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/hf_repo_during_search_failure_${suffix(dark)}.png")
  }

  @Test fun hfRepoDuringSearchFailureLight() = hfRepoDuringSearchFailure(dark = false)

  @Test fun hfRepoDuringSearchFailureDark() = hfRepoDuringSearchFailure(dark = true)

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

  @Test
  fun modelSuggestionsSwitchToCodingWithoutStartingADownload() {
    val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
    val entries = RECOMMENDED.take(1) + dev.lomio.ui.models.RecommendedCatalog.load(context, coding = true)
    val requests = mutableListOf<String>()
    val catalog = ModelsUiState(recommended = entries.map { RecommendedCardState(it, Fit.FITS, false) })
    setContent(true) {
      ModelsScreen(catalog, ModelsActions(onDownloadRecommended = { requests += it.title }))
    }
    compose.onNodeWithText(entries.first().title).assertExists()
    compose.onNodeWithText("For coding").performClick()
    compose.onNodeWithText("Qwen2.5 Coder 0.5B").assertIsDisplayed()
    compose.onNodeWithText(entries.first().title).assertDoesNotExist()
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/models_for_coding_dark.png")
    assertTrue(requests.isEmpty())
    compose.onNodeWithText("General").performClick()
    compose.onNodeWithText(entries.first().title).assertExists()
  }

  @OptIn(ExperimentalRoborazziApi::class)
  @Test
  fun exportIsUnderModelDetailsAndNeedsAnExplicitFileChoice() {
    val requested = mutableListOf<String>()
    val selected = mutableListOf<Int>()
    val file = dev.lomio.data.transfer.ExportPart(java.io.File("tiny.gguf"), 12345678, null, false)
    val model = readyModel.copy(filePath = "tiny.gguf")
    val opened = androidx.compose.runtime.mutableStateOf(false)
    setContent(true) {
      ModelsScreen(ModelsUiState(models = listOf(model)), ModelsActions(onExport = { requested += it; opened.value = true }))
      if (opened.value) dev.lomio.ui.models.ModelExportDialog(
        dev.lomio.ui.models.ModelExportState(model.id, listOf(file)), {},
      ) { selected += it }
    }
    compose.onNodeWithText("Export GGUF").assertDoesNotExist()
    compose.onNodeWithText(model.name).performClick()
    compose.onNodeWithText("Export GGUF").performClick()
    assertEquals(listOf(model.id), requested)
    assertTrue(selected.isEmpty())
    captureScreenRoboImage("build/outputs/roborazzi/models_export_gguf.png")
    compose.onNodeWithText("tiny.gguf").performClick()
    assertEquals(listOf(0), selected)
  }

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
  private fun modelPicker(dark: Boolean) {
    val many = List(16) { PickerModel("m$it", "Model %02d".format(Locale.ROOT, it), "Q4_K_M", 1_000_000_000L + it, loaded = it == 0) }
    setContent(dark) { ChatScreen(chat(reply).copy(downloadedModels = many), ChatActions()) }
    compose.onNodeWithContentDescription("Choose model").performClick()
    val expand = SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)
    if (compose.onAllNodes(expand).fetchSemanticsNodes().isNotEmpty()) {
      compose.onNode(expand).performSemanticsAction(SemanticsActions.Expand)
    }
    compose.onNodeWithText("Manage models").assertIsDisplayed()
    compose.onNodeWithText("Model 00").assertIsDisplayed()
    compose.onNodeWithTag("chat_picker_search").assertIsDisplayed()
    captureScreenRoboImage("build/outputs/roborazzi/chat_model_picker_open_${suffix(dark)}.png")
    compose.onNodeWithTag("chat_picker_models").performScrollToNode(hasText("Model 15"))
    compose.onNodeWithText("Model 15").assertIsDisplayed()
    compose.onNodeWithText("Manage models").assertIsDisplayed()
    captureScreenRoboImage("build/outputs/roborazzi/chat_model_picker_many_${suffix(dark)}.png")
  }

  @Test
  fun filteringThePickerDoesNotChangeTheModelUntilATap() {
    val picked = mutableListOf<String>()
    val models = List(8) {
      PickerModel("m$it", "Local $it", if (it == 6) "Q8_0" else "Q4_K_M", 500_000_000L, loaded = it == 7)
    }
    setContent(dark = true) {
      ChatScreen(chat(reply).copy(downloadedModels = models), ChatActions(onLoadModel = { picked += it }))
    }
    compose.onNodeWithContentDescription("Choose model").performClick()
    compose.onNodeWithTag("chat_picker_search").performTextInput("missing")
    compose.onNodeWithText("No matching models").assertIsDisplayed()
    compose.onNodeWithContentDescription("Clear search").performClick()
    compose.onNodeWithText("Local 7").assertIsDisplayed()
    compose.onNodeWithTag("chat_picker_search").performTextInput("q8")
    compose.onNodeWithText("Local 7").assertDoesNotExist()
    assertTrue(picked.isEmpty())
    compose.onNodeWithText("Local 6").performClick()
    assertEquals(listOf("m6"), picked)
  }

  @Test fun modelPickerScrollsWithManyModelsLight() = modelPicker(dark = false)

  @Test fun modelPickerScrollsWithManyModelsDark() = modelPicker(dark = true)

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

  // UI-09: versioned replies must fit six independent 48dp targets on narrow phones.
  private fun messageButtons(dark: Boolean, width: Int) {
    var regenerated: String? = null
    setContent(dark, fontScale = 2f) {
      ChatScreen(
        chat(reply.copy(versionIndex = 10, versionCount = 23)),
        ChatActions(onRegenerate = { regenerated = it }),
      )
    }
    val targets = listOf("Copy", "Regenerate", "Share", "More actions", "Previous version", "Next version")
      .map { label ->
        val node = compose.onNodeWithContentDescription(label)
        node.assertIsDisplayed().assertIsEnabled()
        node.assertTouchHeightIsEqualTo(48.dp)
        node.assertTouchWidthIsEqualTo(48.dp)
        node.fetchSemanticsNode().boundsInRoot
      }
    targets.forEachIndexed { i, target ->
      targets.drop(i + 1).forEach { other ->
        assertTrue("overlapping controls: $target and $other", !target.overlaps(other))
      }
    }
    compose.onNodeWithText("11/23").assertIsDisplayed()
    compose.onNodeWithContentDescription("Regenerate").performClick()
    assertEquals("a1", regenerated)
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/chat_message_footer_${width}_${suffix(dark)}.png")
  }

  @Test @Config(qualifiers = "en-w320dp-h640dp")
  fun messageButtonsAt320Light() = messageButtons(dark = false, width = 320)

  @Test @Config(qualifiers = "en-w320dp-h640dp")
  fun messageButtonsAt320Dark() = messageButtons(dark = true, width = 320)

  @Test @Config(qualifiers = "en-w360dp-h640dp")
  fun messageButtonsAt360Light() = messageButtons(dark = false, width = 360)

  @Test @Config(qualifiers = "en-w360dp-h640dp")
  fun messageButtonsAt360Dark() = messageButtons(dark = true, width = 360)

  // UI-10: the "no models" / "load a model" pages were fixed-height and clipped in landscape.
  private fun emptyStateScrolls(dark: Boolean) {
    setContent(dark, fontScale = 2f) { ChatScreen(ChatUiState(), ChatActions()) }
    compose.onNode(hasScrollAction()).assertExists()
    compose.onNodeWithText("Browse models").performScrollTo().assertIsDisplayed()
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/chat_no_models_landscape_${suffix(dark)}.png")
  }

  @Test @Config(qualifiers = "+land")
  fun emptyStateScrollsInLandscapeLight() = emptyStateScrolls(dark = false)

  @Test @Config(qualifiers = "+land")
  fun emptyStateScrollsInLandscapeDark() = emptyStateScrolls(dark = true)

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

  // UI-12: a pending search never shows a count or clickable rows for the prior query.
  private fun searchTransition(dark: Boolean) {
    val state = mutableStateOf(SearchUiState(query = "kyoto"))
    setContent(dark) { SearchScreen(state.value, SearchActions()) }
    compose.onAllNodesWithText("0 messages").assertCountEquals(0)
    compose.runOnIdle { state.value = SearchUiState("kyoto", listOf(hit), searched = true) }
    compose.onNodeWithText(hit.chatTitle).assertIsDisplayed()
    compose.runOnIdle { state.value = SearchUiState("risotto", listOf(hit), searched = false) }
    compose.onNodeWithText(hit.chatTitle).assertDoesNotExist()
    compose.onAllNodesWithText("1 message").assertCountEquals(0)
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/search_pending_after_hits_${suffix(dark)}.png")
    compose.runOnIdle { state.value = SearchUiState("risotto", searched = true) }
    compose.onNodeWithText("No messages match “risotto”").assertIsDisplayed()
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/search_settled_no_match_${suffix(dark)}.png")
  }

  @Test fun searchInFlightShowsNoCountOrStaleHitsLight() = searchTransition(dark = false)

  @Test fun searchInFlightShowsNoCountOrStaleHitsDark() = searchTransition(dark = true)

  @Test
  fun pocketPalRequiresAChoiceAndOpensOnlyTheRequestedHubFile() {
    var selected: dev.lomio.data.transfer.HubModel? = null
    var imports = 0
    setContent(dark = false) {
      ModelsScreen(ModelsUiState(), ModelsActions(onPocketPal = { selected = it }, onImport = { imports++ }))
    }
    compose.onNodeWithTag(MODELS_ADD_TAG).assertContentDescriptionEquals("Add model").performClick()
    compose.onNodeWithText("From PocketPal AI").performClick()
    compose.onNode(hasSetTextAction()).performTextInput("owner/model/a-Q4_0.gguf")
    assertEquals(null, selected)
    compose.onNodeWithText("Find model").performClick()
    assertEquals("owner/model/a-Q4_0.gguf", selected?.label)
    assertEquals(0, imports)
    compose.onNodeWithTag(MODELS_ADD_TAG).performClick()
    compose.onNodeWithText("From PocketPal AI").performClick()
    compose.onNodeWithText("Choose a GGUF file").performScrollTo().performClick()
    assertEquals(1, imports)
  }

  @Test
  fun manualPaletteWinsOverWallpaperAndCanUseBlackSurfaces() {
    val state = mutableStateOf(AppSettings())
    setContent(dark = true) { SettingsScreen(state.value, { change -> state.value = change(state.value) }, {}) }
    compose.onNodeWithText("Iris").performScrollTo().performClick()
    compose.onNodeWithText("Black background").performScrollTo().performClick()
    compose.runOnIdle {
      assertEquals(dev.lomio.data.settings.Palette.IRIS, state.value.palette)
      assertEquals(false, state.value.dynamicColor)
      assertEquals(true, state.value.blackBackground)
    }
  }

  @Test
  fun aboutIncludesOfflineCredits() {
    setContent(dark = true) { AboutScreen("1.3.0", onOpenDrawer = {}) }
    compose.onNodeWithText("PocketPal AI on GitHub ↗").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("Credits and licenses").performScrollTo().performClick()
    compose.onNodeWithText("2024 Asghar Ghorbani", substring = true).assertExists()
    compose.onNodeWithText("The ggml authors", substring = true).assertExists()
  }

  // UI-13: show the licence and source lines at the bottom on a short screen.
  private fun aboutLargeFont(dark: Boolean) {
    setContent(dark, fontScale = 2f) { AboutScreen("1.0.0", onOpenDrawer = {}) }
    compose.onNode(hasScrollAction()).assertExists()
    compose.onNodeWithText("Inference:", substring = true).performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("Source and issues:", substring = true).performScrollTo().assertIsDisplayed()
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/about_large_font_${suffix(dark)}.png")
  }

  @Test @Config(qualifiers = "w640dp-h320dp-land")
  fun aboutScrollsLight() = aboutLargeFont(dark = false)

  @Test @Config(qualifiers = "w640dp-h320dp-land")
  fun aboutScrollsDark() = aboutLargeFont(dark = true)

  // UI-14: settings switches had no label for screen readers (title and switch were separate).
  @Test
  fun settingsSwitchIsOneLabelledToggle() {
    setContent(dark = false) { SettingsScreen(AppSettings(), {}, {}) }
    compose.onNode(isToggleable() and hasText("Show generation stats")).assertExists()
    compose.onNode(isToggleable() and hasText("Dynamic color")).assertExists()
  }

  // UI-14 / UI-22: the whole override row (label, source, full sentence, reset) must be visible at
  // the end of its scroll, not just the reset button, also with large text on a small phone.
  private fun modelMmap(dark: Boolean, fontScale: Float = 1f, shot: String = "model_settings_mmap_override") {
    val state = mutableStateOf(ModelSettingsUiState(modelId = "m1", name = "Qwen3 1.7B"))
    var subtitle = ""
    var back = ""
    setContent(dark, fontScale) {
      val resources = LocalContext.current.resources
      subtitle = resources.getString(R.string.ms_mmap_sub)
      back = resources.getString(R.string.action_back)
      ModelSettingsScreen(state.value, ModelSettingsActions(onLoad = { state.value = state.value.copy(load = it) }))
    }
    val label = "Memory-map the model file"
    val toggle = compose.onNode(isToggleable() and hasText(label))
    toggle.performScrollTo().assertIsOn()
    compose.onNodeWithText(label, useUnmergedTree = true).performTouchInput { click() }
    toggle.assertIsOff()
    assertEquals(false, state.value.load.useMmap)
    val reset = compose.onNodeWithContentDescription("Reset $label to the global value")
    reset.performScrollTo().assertIsDisplayed()
    val sentence = compose.onNodeWithText(subtitle, useUnmergedTree = true)
    sentence.performScrollTo()
    val barBottom = compose.onNodeWithContentDescription(back).fetchSemanticsNode().boundsInRoot.bottom
    assertWhole("label and sentence row", toggle, barBottom)
    assertWhole("full sentence", sentence, barBottom)
    assertWhole("reset button", reset, barBottom)
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${shot}_${suffix(dark)}.png")
    reset.performClick().assertDoesNotExist()
    toggle.assertIsOn()
    assertNull(state.value.load.useMmap)
  }

  /** Every edge of [node] lies inside the window and below [top] (a pinned bar). */
  private fun assertWhole(what: String, node: SemanticsNodeInteraction, top: Float = 0f) {
    val b = node.fetchSemanticsNode().boundsInRoot
    val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
    assertTrue(
      "$what is cut by the window or a bar: $b in $root, top limit $top",
      b.top >= top - 0.5f && b.bottom <= root.bottom + 0.5f && b.left >= -0.5f && b.right <= root.right + 0.5f,
    )
  }

  @Test fun modelMmapOverrideLight() = modelMmap(dark = false)

  @Test fun modelMmapOverrideDark() = modelMmap(dark = true)

  @Test @Config(qualifiers = "en-w320dp-h640dp")
  fun modelMmapOverrideLargeFontLight() = modelMmap(dark = false, fontScale = 1.6f, shot = "model_settings_mmap_large_font")

  @Test @Config(qualifiers = "en-w320dp-h640dp")
  fun modelMmapOverrideLargeFontDark() = modelMmap(dark = true, fontScale = 1.6f, shot = "model_settings_mmap_large_font")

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
  private fun storageTablet(dark: Boolean) {
    val state =
      StorageUiState(
        loading = false,
        volumeBytes = 128_000_000_000,
        freeBytes = 41_300_000_000,
        models = listOf(StorageModelRow("l3", "Llama 3.2 3B", "Q4_0", 1_921_909_280, LastUsed.Today, loaded = true)),
        chatsBytes = 3_400_000,
        cacheBytes = 12_600_000,
      )
    shoot("storage_tablet", dark) {
      val scheme = MaterialTheme.colorScheme
      val marker = freeLegendOutline(scheme).luminance()
      for (behind in listOf(scheme.surfaceContainer, scheme.surfaceContainerHighest)) {
        val luminance = behind.luminance()
        val contrast = (maxOf(marker, luminance) + 0.05f) / (minOf(marker, luminance) + 0.05f)
        assertTrue("Free marker contrast is $contrast:1", contrast >= 3f)
      }
      StorageScreen(state, StorageActions())
    }
    compose.onNodeWithTag(STORAGE_LIST_TAG).assertWidthIsEqualTo(720.dp)
  }

  @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
  fun storageTabletLight() = storageTablet(dark = false)

  @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
  fun storageTabletDark() = storageTablet(dark = true)

  // UI-16: the localized paused and queued lines must not compete with the action buttons.
  private fun localizedDownloads(dark: Boolean, locale: String) {
    val paused = readyModel.copy(id = "paused", name = "Gemma 3 4B it", state = ModelState.PAUSED, bytesDone = 768_000_000)
    val queued = readyModel.copy(id = "queued", name = "Qwen3 1.7B", state = ModelState.QUEUED)
    var queuedLabel = ""
    var pausedLabel = ""
    var pauseAction = ""
    var cancelAction = ""
    setContent(dark, fontScale = 1.6f) {
      val resources = LocalContext.current.resources
      pauseAction = resources.getString(R.string.action_pause)
      cancelAction = resources.getString(R.string.action_cancel)
      queuedLabel = resources.getString(R.string.models_queued)
      pausedLabel = resources.getString(R.string.models_progress_paused, 60, "", "").substringAfterLast("·").trim()
      // The production row order: the queue is followed by the recommended cards.
      ModelsScreen(
        ModelsUiState(models = listOf(paused, queued), recommended = RECOMMENDED.map { RecommendedCardState(it, Fit.FITS, added = false) }),
        ModelsActions(),
      )
    }
    compose.onNodeWithText(pausedLabel, substring = true).assertIsDisplayed()
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${locale}_models_paused_large_font_${suffix(dark)}.png")
    // Bring the queued row into view the way assistive technology and focus do (no extra swipes):
    // its status and both actions must be whole (measured from their full, unclipped bounds, since
    // a node's clipped bounds always look inside the list), inside the list's viewport, and that
    // viewport must end above the Add model button, so nothing the list shows can be under it.
    compose.onNode(hasScrollAction()).performScrollToNode(hasText(queuedLabel))
    compose.waitForIdle()
    val list = compose.onNode(hasScrollAction()).fetchSemanticsNode().boundsInRoot
    // The status line is judged as its own text, not as the whole card that merges it.
    val status = whole(compose.onNodeWithText(queuedLabel, useUnmergedTree = true))
    val pause = whole(compose.onNodeWithText(pauseAction))
    val cancel = whole(compose.onAllNodesWithText(cancelAction).onLast())
    // The label is merged into the button, so the localized text is not a node of its own: use the tag.
    val add = whole(compose.onNodeWithTag(MODELS_ADD_TAG))
    compose.onNodeWithText(pauseAction).assertIsDisplayed()
    compose.onAllNodesWithText(cancelAction).onLast().assertIsDisplayed()
    assertTrue("status is cut at the top of the list: $status $list", status.top >= list.top)
    assertTrue("status runs into Pause: $status $pause", status.bottom <= pause.top)
    for ((name, box) in listOf("Pause" to pause, "Cancel" to cancel)) {
      assertTrue("$name is cut at the top of the list: $box $list", box.top >= list.top)
      assertTrue("$name is cut at the bottom of the list: $box $list", box.bottom <= list.bottom)
      assertTrue("$name is cut at the sides of the list: $box $list", box.left >= list.left && box.right <= list.right)
      assertTrue("$name sits under the Add model button: $box $add", box.bottom <= add.top)
    }
    assertTrue("the list (${list.bottom}) runs under the Add model button (${add.top})", list.bottom <= add.top)
    // The queued frame is the one just measured: status, Pause and Cancel whole, button clear.
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${locale}_models_queued_large_font_${suffix(dark)}.png")
    // And the end of the list, as its own frame: the last recommended card is whole above the button too.
    val lastTitle = RECOMMENDED.last().title
    compose.onNode(hasScrollAction()).performScrollToNode(hasText(lastTitle))
    compose.waitForIdle()
    // The title as its own text: the card that merges it can be taller than the viewport at this size.
    val last = whole(compose.onAllNodesWithText(lastTitle, useUnmergedTree = true).onFirst())
    assertTrue("the last card's title ($last) is under the Add model button (${add.top})", last.bottom <= add.top)
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${locale}_models_last_card_large_font_${suffix(dark)}.png")
  }

  /** A node's full bounds in the root, not clipped to its scroll container like `boundsInRoot`. */
  private data class Whole(val left: Float, val top: Float, val right: Float, val bottom: Float)

  private fun whole(node: SemanticsNodeInteraction): Whole {
    val n = node.fetchSemanticsNode()
    val at = n.positionInRoot
    return Whole(at.x, at.y, at.x + n.size.width, at.y + n.size.height)
  }

  @Test @Config(qualifiers = "ru-w320dp-h640dp")
  fun russianDownloadsLight() = localizedDownloads(dark = false, locale = "ru")

  @Test @Config(qualifiers = "ru-w320dp-h640dp")
  fun russianDownloadsDark() = localizedDownloads(dark = true, locale = "ru")

  @Test @Config(qualifiers = "uk-w320dp-h640dp")
  fun ukrainianDownloadsLight() = localizedDownloads(dark = false, locale = "uk")

  @Test @Config(qualifiers = "uk-w320dp-h640dp")
  fun ukrainianDownloadsDark() = localizedDownloads(dark = true, locale = "uk")

  /** A node's rectangle on the screen, popups included (a popup's own root starts at 0,0). */
  private fun onScreen(node: SemanticsNodeInteraction): Whole {
    val n = node.fetchSemanticsNode()
    val at = n.layoutInfo.coordinates.positionOnScreen()
    return Whole(at.x, at.y, at.x + n.size.width, at.y + n.size.height)
  }

  // UI-16 follow-up: the Add model button sits in a full-width footer, but its menu must open beside
  // the button (wrap-content anchor), not beside the footer's start edge.
  @OptIn(ExperimentalRoborazziApi::class)
  private fun modelsAddMenuBesideItsButton(dark: Boolean, shape: String) {
    setContent(dark) { ModelsScreen(ModelsUiState(models = listOf(readyModel)), ModelsActions()) }
    compose.onNodeWithTag(MODELS_ADD_TAG).performClick()
    compose.waitForIdle()
    // An open popup is a second root: the first one is the activity window.
    val window = compose.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().boundsInRoot
    val button = onScreen(compose.onNodeWithTag(MODELS_ADD_TAG))
    val items = listOf("Search Hugging Face", "Import local file", "From PocketPal AI").map { onScreen(compose.onNodeWithText(it)) }
    val menu = Whole(items.minOf { it.left }, items.minOf { it.top }, items.maxOf { it.right }, items.maxOf { it.bottom })
    val centre = (button.left + button.right) / 2
    assertTrue("the menu ($menu) does not reach over the button ($button)", menu.left <= centre && menu.right >= centre)
    assertTrue("the menu ($menu) ends before the button's end edge ($button)", menu.right >= button.right - 1f)
    assertTrue("the menu ($menu) leaves the window ($window)", menu.left >= 0f && menu.right <= window.right + 1f)
    val gap = with(compose.density) { 24.dp.toPx() }
    assertTrue("the menu ($menu) is not directly above or below the button ($button)", menu.bottom <= button.top + 1f && button.top - menu.bottom <= gap || menu.top >= button.bottom - 1f && menu.top - button.bottom <= gap)
    captureScreenRoboImage("build/outputs/roborazzi/models_add_menu_${shape}_${suffix(dark)}.png")
  }

  @Test fun modelsAddMenuOpensBesideItsButtonOnAPhoneLight() = modelsAddMenuBesideItsButton(dark = false, shape = "phone")

  @Test fun modelsAddMenuOpensBesideItsButtonOnAPhoneDark() = modelsAddMenuBesideItsButton(dark = true, shape = "phone")

  @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
  fun modelsAddMenuOpensBesideItsButtonOnATabletLight() = modelsAddMenuBesideItsButton(dark = false, shape = "tablet")

  @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
  fun modelsAddMenuOpensBesideItsButtonOnATabletDark() = modelsAddMenuBesideItsButton(dark = true, shape = "tablet")

  // UI-26: while a query is typed the drawer is a search view: the field, the first hit and the
  // message-search row are visible together in the short viewport left above a landscape keyboard.
  private val orchard = ConversationSummary("o1", "Orchard notes", false, 1_794_000_000_000L, null)

  private fun drawerSearch(dark: Boolean) {
    setContent(dark) {
      DrawerContent(Destination.CHAT, "o1", "Orchard", listOf(HistoryBucket.TODAY to listOf(orchard)), DrawerActions())
    }
    compose.onNodeWithText("Settings").assertDoesNotExist()
    val field = compose.onNodeWithTag("drawer_search_input")
    field.assertTextContains("Orchard")
    val hit = compose.onNodeWithText("Orchard notes")
    assertWhole("query field", field)
    assertWhole("first hit", hit)
    assertTrue(
      "the hit must sit below the field",
      hit.fetchSemanticsNode().boundsInRoot.top >= field.fetchSemanticsNode().boundsInRoot.bottom,
    )
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/drawer_search_short_viewport_${suffix(dark)}.png")
  }

  @Test @Config(qualifiers = "en-w800dp-h240dp")
  fun drawerSearchKeepsQueryAndHitTogetherLight() = drawerSearch(dark = false)

  @Test @Config(qualifiers = "en-w800dp-h240dp")
  fun drawerSearchKeepsQueryAndHitTogetherDark() = drawerSearch(dark = true)

  // UI-26 follow-up: really type a query, find message search right under the field, leave the
  // search view with the clear button, and open a hit; the navigation must be back each time.
  private fun drawerSearchTypedExitAndSelect(dark: Boolean, permanent: Boolean) {
    val query = mutableStateOf("")
    val opened = mutableListOf<String>()
    // A long history: the hits and the history rows below the field fill the viewport, so a list
    // that kept the field anchored on exit would leave the navigation offscreen above it.
    val history = listOf(HistoryBucket.TODAY to listOf(orchard) + (1..30).map { ConversationSummary("c$it", "Chat $it", false, 1_794_000_000_000L - it, null) })
    setContent(dark) {
      val drawer: @Composable () -> Unit = {
        DrawerContent(
          Destination.CHAT,
          null,
          query.value,
          history,
          DrawerActions(onSearch = { query.value = it }, onOpenChat = { opened += it }),
        )
      }
      if (permanent) CompositionLocalProvider(LocalPermanentDrawer provides true) { drawer() } else drawer()
    }
    val field = compose.onNodeWithTag("drawer_search_input")
    compose.onNodeWithText("New chat").assertIsDisplayed()
    compose.onNodeWithContentDescription("Clear search").assertDoesNotExist()
    // On the short phone the field starts offscreen below the navigation: scroll to it like a user.
    compose.onNodeWithTag("drawer_viewport").performScrollToNode(hasTestTag("drawer_search_input"))
    compose.waitForIdle()

    field.performTextInput("Orchard")
    compose.waitForIdle()
    compose.onNodeWithText("Settings").assertDoesNotExist()
    val messages = compose.onNodeWithText("Search messages for", substring = true)
    val hit = compose.onNodeWithText("Orchard notes")
    for ((what, node) in listOf("query field" to field, "message search" to messages, "first hit" to hit)) assertWhole(what, node)
    val f = field.fetchSemanticsNode().boundsInRoot
    val m = messages.fetchSemanticsNode().boundsInRoot
    val h = hit.fetchSemanticsNode().boundsInRoot
    assertTrue("message search sits right under the field, above the hits: $f $m $h", m.top >= f.bottom && m.bottom <= h.top)
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/drawer_search_typed_${if (permanent) "permanent_" else ""}${suffix(dark)}.png")

    // Exit: the clear button empties the query and brings every destination back.
    compose.onNodeWithContentDescription("Clear search").performClick()
    compose.waitForIdle()
    assertEquals("", query.value)
    assertNavigationAtTheTop()
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/drawer_search_cleared_${if (permanent) "permanent_" else ""}${suffix(dark)}.png")

    // Select: opening a hit ends the search too, with no swipe needed to find the navigation.
    compose.onNodeWithTag("drawer_viewport").performScrollToNode(hasTestTag("drawer_search_input"))
    compose.waitForIdle()
    // Clearing ended the field's focus (and so the keyboard), or it would have pulled the list back
    // to itself; the field is only composed again now that it has been scrolled to.
    field.assertIsNotFocused()
    field.performTextInput("Orchard")
    compose.waitForIdle()
    hit.performClick()
    compose.waitForIdle()
    assertEquals(listOf("o1"), opened)
    assertEquals("", query.value)
    assertNavigationAtTheTop()
  }

  // UI-26 entry: the drawer is scrolled so a destination (About) is the first item on screen and the
  // field sits just beneath it; typing a query that matches a long history removes that item. The
  // list must start at the field, not keep the old index (which points below the field), so the
  // field, the clear control, message search and the first hit are whole inside the viewport.
  private fun drawerSearchEntryFromAScrolledDrawer(dark: Boolean) {
    val query = mutableStateOf("")
    val history = listOf(HistoryBucket.TODAY to listOf(orchard) + (1..30).map { ConversationSummary("c$it", "Orchard note $it", false, 1_794_000_000_000L - it, null) })
    setContent(dark) {
      DrawerContent(Destination.CHAT, null, query.value, history, DrawerActions(onSearch = { query.value = it }))
    }
    val viewport = compose.onNodeWithTag("drawer_viewport")
    viewport.performScrollToNode(hasText("About") and hasAnyAncestor(hasTestTag("drawer_viewport")))
    compose.waitForIdle()
    compose.onNodeWithTag("drawer_search_input").performTextInput("Orchard")
    compose.waitForIdle()
    val box = viewport.fetchSemanticsNode().boundsInRoot
    val parts =
      listOf(
        "query field" to compose.onNodeWithTag("drawer_search_input"),
        "clear control" to compose.onNodeWithContentDescription("Clear search"),
        "message search" to compose.onNodeWithText("Search messages for", substring = true),
        "first hit" to compose.onNodeWithText("Orchard notes"),
      )
    for ((what, node) in parts) {
      node.assertIsDisplayed()
      val w = whole(node)
      assertTrue("$what is cut by the drawer viewport: $w in $box", w.top >= box.top - 0.5f && w.bottom <= box.bottom + 0.5f)
    }
    val field = whole(parts[0].second)
    val hit = whole(parts[3].second)
    assertTrue("the first hit sits below the field: $hit under $field", hit.top >= field.bottom)
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/drawer_search_entry_scrolled_${suffix(dark)}.png")
  }

  @Test @Config(qualifiers = "en-w640dp-h240dp")
  fun drawerSearchEntryFromAScrolledDrawerLight() = drawerSearchEntryFromAScrolledDrawer(dark = false)

  @Test @Config(qualifiers = "en-w640dp-h240dp")
  fun drawerSearchEntryFromAScrolledDrawerDark() = drawerSearchEntryFromAScrolledDrawer(dark = true)

  // Without any further gesture the first things the drawer shows are New chat and the destinations.
  private fun assertNavigationAtTheTop() {
    val newChat = compose.onNodeWithText("New chat")
    newChat.assertIsDisplayed()
    assertWhole("New chat", newChat)
    val viewport = compose.onNodeWithTag("drawer_viewport").fetchSemanticsNode().boundsInRoot
    val top = newChat.fetchSemanticsNode().boundsInRoot.top
    assertTrue("New chat ($top) is not at the top of the drawer (${viewport.top})", top < viewport.top + with(compose.density) { 64.dp.toPx() })
    val chat = compose.onNode(hasText("Chat") and hasAnyAncestor(hasTestTag("drawer_viewport")))
    chat.assertIsDisplayed()
  }

  @Test @Config(qualifiers = "en-w640dp-h240dp")
  fun drawerSearchTypedExitAndSelectOnAShortPhoneLight() = drawerSearchTypedExitAndSelect(dark = false, permanent = false)

  @Test @Config(qualifiers = "en-w640dp-h240dp")
  fun drawerSearchTypedExitAndSelectOnAShortPhoneDark() = drawerSearchTypedExitAndSelect(dark = true, permanent = false)

  @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
  fun drawerSearchTypedExitAndSelectOnATabletLight() = drawerSearchTypedExitAndSelect(dark = false, permanent = true)

  @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
  fun drawerSearchTypedExitAndSelectOnATabletDark() = drawerSearchTypedExitAndSelect(dark = true, permanent = true)

  @Test
  fun drawerNavigationReturnsWhenTheQueryIsCleared() {
    setContent(dark = false) { DrawerContent(Destination.CHAT, null, "", emptyList(), DrawerActions()) }
    compose.onNodeWithText("Settings").assertExists()
    compose.onNodeWithText("New chat").assertExists()
  }

  // UI-20 / UI-21: keyboard options that are invisible in a screenshot.
  @Test
  fun composerCapitalisesSentencesAndTokenFieldIsAPasswordField() {
    assertEquals(KeyboardCapitalization.Sentences, COMPOSER_KEYBOARD_OPTIONS.capitalization)
    assertEquals(KeyboardType.Password, TOKEN_KEYBOARD_OPTIONS.keyboardType)
  }

  // UI-27: the three waiting dots are announced.
  @Test
  fun waitingIndicatorIsNamed() {
    val waiting = UiMessage("w1", MessageRole.ASSISTANT, "", status = MessageStatus.STREAMING)
    setContent(dark = false) { ChatScreen(chat(waiting).copy(isGenerating = true), ChatActions()) }
    compose.onNodeWithContentDescription("Thinking…").assertExists()
  }

  // UI-22: Settings export/import buttons and the Benchmark profile chips wrap instead of being cut.
  private fun settingsDataLargeFont(dark: Boolean) {
    var export = ""
    var import = ""
    setContent(dark, fontScale = 2f) {
      val resources = LocalContext.current.resources
      export = resources.getString(R.string.settings_export_chats)
      import = resources.getString(R.string.settings_import)
      SettingsScreen(AppSettings(), {}, {})
    }
    for (label in listOf(export, import)) {
      val node = compose.onAllNodesWithText(label).onFirst()
      node.performScrollTo()
      assertWhole(label, node)
    }
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/settings_data_large_font_${suffix(dark)}.png")
  }

  @Test @Config(qualifiers = "en-w320dp-h640dp")
  fun settingsDataButtonsWrapLight() = settingsDataLargeFont(dark = false)

  @Test @Config(qualifiers = "en-w320dp-h640dp")
  fun settingsDataButtonsWrapDark() = settingsDataLargeFont(dark = true)

  private fun benchmarkLargeFont(dark: Boolean) {
    val labels = mutableListOf<String>()
    var run = ""
    setContent(dark, fontScale = 2f) {
      val resources = LocalContext.current.resources
      labels.clear()
      BenchProfile.entries.forEach { labels += resources.getString(it.label) }
      run = resources.getString(R.string.bench_run)
      BenchmarkScreen(BenchUiState(modelName = "Qwen3 1.7B", backend = "CPU"), onOpenDrawer = {}, onProfile = {}, onRun = {})
    }
    for (label in labels + run) {
      val node = compose.onAllNodesWithText(label).onFirst()
      node.performScrollTo()
      assertWhole(label, node)
    }
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/benchmark_large_font_${suffix(dark)}.png")
  }

  @Test @Config(qualifiers = "en-w320dp-h640dp")
  fun benchmarkChipsWrapLight() = benchmarkLargeFont(dark = false)

  @Test @Config(qualifiers = "en-w320dp-h640dp")
  fun benchmarkChipsWrapDark() = benchmarkLargeFont(dark = true)

  // The test library has no "at most" width assertion: compare the measured px with the limit.
  private fun assertWidthAtMost(tag: String, limit: androidx.compose.ui.unit.Dp) {
    val width = compose.onNodeWithTag(tag).fetchSemanticsNode().size.width
    val max = with(compose.density) { limit.toPx() }
    assertTrue("$tag is $width px wide, more than the $max px column", width <= max + 0.5f)
  }

  // UI-23: Benchmark and Model settings keep the readable column on tablets.
  private fun tabletColumns(dark: Boolean) {
    val bench = mutableStateOf(true)
    setContent(dark) {
      if (bench.value) BenchmarkScreen(BenchUiState(modelName = "Qwen3 1.7B"), onOpenDrawer = {}, onProfile = {}, onRun = {})
      else ModelSettingsScreen(ModelSettingsUiState(modelId = "m1", name = "Qwen3 1.7B"), ModelSettingsActions())
    }
    val window = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
    assertTrue("the tablet window ($window px) must be wider than the column", window > with(compose.density) { 720.dp.toPx() })
    assertWidthAtMost(BENCH_CONTENT_TAG, 720.dp)
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/benchmark_tablet_${suffix(dark)}.png")
    compose.runOnIdle { bench.value = false }
    assertWidthAtMost(MODEL_SETTINGS_CONTENT_TAG, 720.dp)
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/model_settings_tablet_${suffix(dark)}.png")
  }

  @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
  fun benchmarkAndModelSettingsKeepReadableWidthLight() = tabletColumns(dark = false)

  @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
  fun benchmarkAndModelSettingsKeepReadableWidthDark() = tabletColumns(dark = true)

  // UI-02: the window above an open keyboard is a short viewport. Every other screen keeps its
  // text field and its last row whole (the real keyboard is captured for the chat and the drawer
  // in UiAuditDeviceTest; the other screens share the same root inset handling).
  private val manyHits =
    List(10) { SearchResult("m$it", "c$it", "Trip plan $it", MessageRole.USER, 1_794_000_000_000L, "Plan day $it in Kyoto") }

  private val manyRepos = List(10) { HfModel("author/Model-$it-GGUF", "author", 1_000L + it, 10L + it, "2026-10-02", false) }

  private fun shortViewport(name: String, dark: Boolean, lastRow: String, lazy: Boolean = false, content: @Composable () -> Unit) {
    setContent(dark) { content() }
    val field = compose.onAllNodes(hasSetTextAction()).onFirst()
    assertWhole("$name text field", field)
    // Lazy lists only compose what is near the viewport: scroll them by node, plain columns by position.
    if (lazy) compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(lastRow))
    else compose.onNodeWithText(lastRow).performScrollTo()
    assertWhole("$name last row", compose.onNodeWithText(lastRow))
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${name}_keyboard_viewport_${suffix(dark)}.png")
  }

  @Test @Config(qualifiers = "en-w360dp-h300dp")
  fun searchKeepsFieldAndLastHitInShortViewportLight() =
    shortViewport("search", false, "Trip plan 9", lazy = true) { SearchScreen(SearchUiState("kyoto", manyHits, searched = true), SearchActions()) }

  @Test @Config(qualifiers = "en-w360dp-h300dp")
  fun searchKeepsFieldAndLastHitInShortViewportDark() =
    shortViewport("search", true, "Trip plan 9", lazy = true) { SearchScreen(SearchUiState("kyoto", manyHits, searched = true), SearchActions()) }

  @Test @Config(qualifiers = "en-w360dp-h300dp")
  fun hfSearchKeepsFieldAndLastResultInShortViewportLight() =
    shortViewport("hf_search", false, "Model-9-GGUF", lazy = true) { HfSearchScreen(HfUiState(query = "model", results = manyRepos), HfActions()) }

  @Test @Config(qualifiers = "en-w360dp-h300dp")
  fun hfSearchKeepsFieldAndLastResultInShortViewportDark() =
    shortViewport("hf_search", true, "Model-9-GGUF", lazy = true) { HfSearchScreen(HfUiState(query = "model", results = manyRepos), HfActions()) }

  @Test @Config(qualifiers = "en-w360dp-h300dp")
  fun settingsKeepsTokenFieldAndLastRowInShortViewportLight() = settingsShortViewport(dark = false)

  @Test @Config(qualifiers = "en-w360dp-h300dp")
  fun settingsKeepsTokenFieldAndLastRowInShortViewportDark() = settingsShortViewport(dark = true)

  private fun settingsShortViewport(dark: Boolean) {
    setContent(dark) { SettingsScreen(AppSettings(), {}, {}) }
    // The field itself (its password mask finds it; the label is part of it), not its label text.
    val field = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password), useUnmergedTree = true)
    field.performScrollTo()
    compose.waitForIdle()
    assertFieldWhole("token field", field)
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/settings_token_keyboard_viewport_${suffix(dark)}.png")
  }

  @Test @Config(qualifiers = "en-w360dp-h300dp")
  fun settingsTokenFieldOffScreenFailsTheCheck() {
    setContent(dark = false) { SettingsScreen(AppSettings(), {}, {}) }
    // Not scrolled to: the field starts below a 300 dp window, and the check must refuse it.
    val field = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password), useUnmergedTree = true)
    assertTrue("an off-screen token field passed the check", runCatching { assertFieldWhole("token field", field) }.isFailure)
  }

  /** The whole field is on screen: displayed, and its full box shows (not cut by a scroll area or the window). */
  private fun assertFieldWhole(what: String, node: SemanticsNodeInteraction) {
    node.assertIsDisplayed()
    val shown = node.getBoundsInRoot()
    val full = node.getUnclippedBoundsInRoot()
    val tolerance = 1.dp
    assertTrue(
      "$what is cut: shown ${shown.left}..${shown.right} x ${shown.top}..${shown.bottom}, full ${full.left}..${full.right} x ${full.top}..${full.bottom}",
      shown.bottom - shown.top >= full.bottom - full.top - tolerance && shown.right - shown.left >= full.right - full.left - tolerance,
    )
  }

  @Test @Config(qualifiers = "en-w360dp-h300dp")
  fun modelSettingsKeepsNameFieldAndResetInShortViewportLight() =
    shortViewport("model_settings", false, "Reset to defaults") {
      ModelSettingsScreen(ModelSettingsUiState(modelId = "m1", name = "Qwen3 1.7B"), ModelSettingsActions())
    }

  @Test @Config(qualifiers = "en-w360dp-h300dp")
  fun modelSettingsKeepsNameFieldAndResetInShortViewportDark() =
    shortViewport("model_settings", true, "Reset to defaults") {
      ModelSettingsScreen(ModelSettingsUiState(modelId = "m1", name = "Qwen3 1.7B"), ModelSettingsActions())
    }
}
