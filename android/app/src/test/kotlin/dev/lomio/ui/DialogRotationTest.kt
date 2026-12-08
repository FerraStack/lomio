package dev.lomio.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.lomio.data.db.MessageRole
import dev.lomio.data.settings.ThemeMode
import dev.lomio.domain.UiMessage
import dev.lomio.llama.GenerationStats
import dev.lomio.llama.StopReason
import dev.lomio.ui.chat.ChatActions
import dev.lomio.ui.chat.ChatScreen
import dev.lomio.ui.chat.ChatUiState
import dev.lomio.ui.chat.ModelStatus
import dev.lomio.ui.chat.PickerModel
import dev.lomio.ui.theme.LomioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What the chat's dialogs and its top-bar menu keep across a configuration change (UI-34, and the
 * draft in `TextInputDialog`). The screen is composed under [StateRestorationTester], whose
 * `emulateSavedInstanceStateRestore` throws the composition away and rebuilds it from the saved
 * instance state alone, exactly what a rotation does to everything that is not in a view model: the
 * state passed in (the chat) stays, anything the screen holds itself must have been saved.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class DialogRotationTest {
  @get:Rule val compose = createComposeRule()

  private val tester = StateRestorationTester(compose)

  private val question = UiMessage("q1", MessageRole.USER, "Plan the garden beds")
  private val reply =
    UiMessage("a1", MessageRole.ASSISTANT, "Garlic, broad beans and winter lettuce.", stats = GenerationStats(38, 0, 41, 420, 95.0, 18.3, StopReason.EOS))

  private fun chat(vararg messages: UiMessage) =
    ChatUiState(
      conversationId = "c1",
      title = "Planning the garden",
      modelName = "Qwen3 1.7B",
      modelStatus = ModelStatus.LOADED,
      downloadedModels = listOf(PickerModel("m1", "Qwen3 1.7B", "Q4_K_M", 1_280_000_000, loaded = true)),
      messages = messages.toList(),
    )

  private fun show(dark: Boolean, state: () -> ChatUiState, actions: ChatActions) {
    tester.setContent {
      CompositionLocalProvider(LocalInspectionMode provides true) {
        LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) { ChatScreen(state(), actions) }
      }
    }
    compose.waitForIdle()
  }

  private fun rotate() {
    tester.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
  }

  private fun suffix(dark: Boolean) = if (dark) "dark" else "light"

  private val dialogField get() = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))

  /** What the field holds (its own text, not the placeholder a multi-line field also shows). */
  private fun assertFieldHolds(expected: String) =
    assertEquals(expected, dialogField.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)

  // The draft typed into a TextInputDialog survives a rotation, and Save still names the chat the
  // dialog was opened in.
  @OptIn(ExperimentalRoborazziApi::class)
  private fun textDraftSurvives(menuItem: String, title: String, draft: String, dark: Boolean, sink: (List<String>, List<String>) -> List<String>) {
    val renames = mutableListOf<String>()
    val prompts = mutableListOf<String>()
    show(dark, { chat(reply) }, ChatActions(onRename = { id, t -> renames += "$id/$t" }, onSetSystemPrompt = { id, p -> prompts += "$id/$p" }))
    compose.onNodeWithContentDescription("More").performClick()
    compose.onNodeWithText(menuItem, substring = true).performClick()
    compose.onNodeWithText(title).assertIsDisplayed()
    dialogField.performTextReplacement(draft)
    assertFieldHolds(draft)

    rotate()

    compose.onNodeWithText(title).assertIsDisplayed()
    assertFieldHolds(draft)
    captureScreenRoboImage("build/outputs/roborazzi/chat_${menuItem.lowercase().replace(' ', '_')}_draft_after_rotation_${suffix(dark)}.png")
    compose.onNodeWithText("Save").performClick()
    compose.waitForIdle()
    assertEquals(listOf("c1/$draft"), sink(renames, prompts))
    compose.onNodeWithText(title).assertDoesNotExist()
  }

  @Test
  fun renameDraftSurvivesRotationLight() = textDraftSurvives("Rename", "Rename chat", "Spring beds", false) { r, _ -> r }

  @Test
  fun renameDraftSurvivesRotationDark() = textDraftSurvives("Rename", "Rename chat", "Spring beds", true) { r, _ -> r }

  @Test
  fun systemPromptDraftSurvivesRotationLight() =
    textDraftSurvives("System prompt", "System prompt (this chat)", "Answer in short sentences.\nUse metric units.", false) { _, p -> p }

  @Test
  fun systemPromptDraftSurvivesRotationDark() =
    textDraftSurvives("System prompt", "System prompt (this chat)", "Answer in short sentences.\nUse metric units.", true) { _, p -> p }

  // A rotation with a dialog open for another chat must not bring it back: the chat it names is gone.
  @Test
  fun renameDraftIsNotRestoredIntoAnotherChat() {
    val selected = mutableStateOf(chat(reply))
    val renames = mutableListOf<String>()
    show(dark = false, { selected.value }, ChatActions(onRename = { id, t -> renames += "$id/$t" }))
    compose.onNodeWithContentDescription("More").performClick()
    compose.onNodeWithText("Rename").performClick()
    dialogField.performTextReplacement("Spring beds")
    compose.runOnIdle { selected.value = selected.value.copy(conversationId = "c2", title = "Planning the trip") }
    compose.waitForIdle()
    compose.onNodeWithText("Rename chat").assertDoesNotExist()

    rotate()

    compose.onNodeWithText("Rename chat").assertDoesNotExist()
    assertTrue("nothing may be saved into the other chat: $renames", renames.isEmpty())
  }

  // The message Delete dialog survives a rotation (it kept only a message object before), still
  // deletes that message of that chat, and is gone when its message is.
  @OptIn(ExperimentalRoborazziApi::class)
  private fun messageDeleteSurvives(dark: Boolean) {
    val deleted = mutableListOf<String>()
    show(dark, { chat(question, reply) }, ChatActions(onDeleteMessage = { chatId, id -> deleted += "$chatId/$id" }))
    compose.onNodeWithText("Plan the garden beds").performTouchInput { longClick() }
    compose.onNodeWithText("Delete").performClick()
    compose.onNodeWithText("Delete message?").assertIsDisplayed()

    rotate()

    compose.onNodeWithText("Delete message?").assertIsDisplayed()
    captureScreenRoboImage("build/outputs/roborazzi/chat_delete_message_after_rotation_${suffix(dark)}.png")
    assertTrue("rotating deletes nothing: $deleted", deleted.isEmpty())
    compose.onAllNodesWithText("Delete").onLast().performClick()
    compose.waitForIdle()
    assertEquals(listOf("c1/q1"), deleted)
    compose.onNodeWithText("Delete message?").assertDoesNotExist()
  }

  @Test fun messageDeleteDialogSurvivesRotationLight() = messageDeleteSurvives(dark = false)

  @Test fun messageDeleteDialogSurvivesRotationDark() = messageDeleteSurvives(dark = true)

  @Test
  fun messageDeleteDialogIsGoneWhenItsMessageIs() {
    val selected = mutableStateOf(chat(question, reply))
    show(dark = false, { selected.value }, ChatActions())
    compose.onNodeWithText("Plan the garden beds").performTouchInput { longClick() }
    compose.onNodeWithText("Delete").performClick()
    compose.onNodeWithText("Delete message?").assertIsDisplayed()
    rotate()
    compose.runOnIdle { selected.value = chat(reply) }
    compose.waitForIdle()
    compose.onNodeWithText("Delete message?").assertDoesNotExist()
  }

  // The top-bar menu stays open across a rotation.
  @OptIn(ExperimentalRoborazziApi::class)
  private fun menuSurvives(dark: Boolean) {
    show(dark, { chat(reply) }, ChatActions())
    compose.onNodeWithContentDescription("More").performClick()
    compose.onNodeWithText("Rename").assertIsDisplayed()

    rotate()

    compose.onNodeWithText("Rename").assertIsDisplayed()
    compose.onNodeWithText("System prompt (this chat)").assertIsDisplayed()
    captureScreenRoboImage("build/outputs/roborazzi/chat_menu_after_rotation_${suffix(dark)}.png")
  }

  @Test fun topBarMenuSurvivesRotationLight() = menuSurvives(dark = false)

  @Test fun topBarMenuSurvivesRotationDark() = menuSurvives(dark = true)
}
