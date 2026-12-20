package dev.lomio.ui.chat

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import dev.lomio.domain.ShareAction
import dev.lomio.ui.theme.LomioTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * How an incoming share behaves in the chat. The text waits in the message field as a draft (the
 * draft object is its only copy), the Summarize / Translate / Explain chips sit above it, and
 * nothing is sent until Send is pressed. (The frames, in every language and theme, are in
 * [ShareInFrames].)
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ShareInChatTest {
  @get:Rule val compose = createComposeRule()

  private val sent = mutableListOf<String>()

  private val model = PickerModel("m1", "Qwen3 1.7B", "Q4_K_M", 1_280_000_000, loaded = true)

  private fun loaded(draft: SharedDraft?) =
    ChatUiState(
      modelName = "Qwen3 1.7B",
      modelStatus = ModelStatus.LOADED,
      downloadedModels = listOf(model),
      lastModel = model,
      sharedDraft = draft,
    )

  private fun noModel(draft: SharedDraft?) = ChatUiState(sharedDraft = draft)

  private var ui by mutableStateOf(ChatUiState())

  /** The screen as the root shows it: the view model's state in, the user's actions out. */
  @Composable
  private fun Host() {
    ChatScreen(ui, ChatActions(onSend = { sent += it }))
  }

  /** The app's language; changing it recomposes the same screen over the same draft. */
  private var language by mutableStateOf("en")

  private fun show(state: ChatUiState) {
    ui = state
    compose.setContent { LomioTheme { InLanguage(language) { Host() } } }
    compose.waitForIdle()
  }

  /** The app's language changing under a running screen: strings and the locale follow [tag]. */
  @Composable
  private fun InLanguage(tag: String, content: @Composable () -> Unit) {
    val base = LocalContext.current
    val config = Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
    val resources = base.createConfigurationContext(config).resources
    CompositionLocalProvider(LocalConfiguration provides config, LocalResources provides resources) {
      content()
    }
  }

  private fun field() = compose.onNode(hasSetTextAction())

  @Test
  fun typedCodeSurvivesAVisitToAnotherScreenAndStaysInItsOwnConversation() {
    var chat by mutableStateOf(true)
    var id by mutableStateOf("first")
    compose.setContent {
      LomioTheme {
        val composer = rememberComposerDraft()
        if (chat) ChatScreen(loaded(null).copy(conversationId = id), ChatActions(onSend = { sent += it }), composer = composer)
      }
    }
    val text = "fun double(n: Int) = n * 2"
    field().performTextInput(text)
    compose.runOnIdle { chat = false }
    field().assertDoesNotExist()
    compose.runOnIdle { chat = true }
    field().assertTextEquals(text)
    compose.runOnIdle { id = "second" }
    compose.onNodeWithText(text).assertDoesNotExist()
    compose.runOnIdle { id = "first" }
    field().assertTextEquals(text)
    assertTrue(sent.isEmpty())
    compose.onNodeWithContentDescription("Send").performClick()
    compose.runOnIdle { chat = false }
    field().assertDoesNotExist()
    compose.runOnIdle { chat = true }
    compose.onNodeWithText(text).assertDoesNotExist()
    assertEquals(listOf(text), sent)
  }

  @Test
  fun startersOnlyPrepareAnEditableDraft() {
    show(loaded(null))
    compose.onNodeWithText("Explain code").performClick()
    field().assertTextContains("Walk me through this code and point out any mistakes.", substring = true)
    compose.onNodeWithText("Improve a draft").assertDoesNotExist()
    field().performTextInput("val x = 1")
    field().assertTextContains("mistakes.\n\nval x = 1", substring = true)
    assertEquals(emptyList<String>(), sent)
  }

  @Test
  fun insertingANewlineExpandsTheSameFieldWithoutMovingTheCaretOrSending() {
    show(loaded(null))
    val send = compose.onNodeWithContentDescription("Send")
    field().performClick().performTextInput("ab")
    val compact = rectOf(field())
    assertTrue(compact.right <= rectOf(send).left + 0.5f)
    field().performTextInputSelection(TextRange(1))
    field().performTextInput("\n")
    field().assertIsFocused().performTextInput("x")
    field().assertTextEquals("a\nxb")
    assertTrue(rectOf(field()).width > compact.width)
    assertAbove("buttons below the code", rectOf(field()), rectOf(send))
    assertTrue(sent.isEmpty())
    send.performClick()
    assertEquals(listOf("a\nxb"), sent)
    assertEquals("", field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    assertEquals(compact.width, rectOf(field()).width, 0.5f)
  }

  @Test
  fun theDraftWaitsInTheFieldAndIsNotSent() {
    val draft = SharedDraft(EN_TEXT)
    show(loaded(draft))
    field().assertTextContains(EN_TEXT)
    // Nothing leaves without Send: the chips only edit the text.
    compose.onNodeWithText("Summarize").performClick()
    compose.onNodeWithText("Explain").performClick()
    assertEquals(emptyList<String>(), sent)
    compose.onNodeWithContentDescription("Send").assertIsEnabled()
  }

  @Test
  fun typingEditsTheDraftItselfAndNothingElse() {
    val draft = SharedDraft("shared")
    show(loaded(draft))
    field().performTextInput("!")
    compose.waitForIdle()
    // One owner: the draft's own text changed, the field shows it.
    assertTrue("typed text reached the draft: ${draft.text}", draft.text.contains("!") && draft.text.contains("shared"))
    field().assertTextEquals(draft.text)
  }

  @Test
  fun aChipPutsItsInstructionInFrontAndAnotherReplacesIt() {
    val draft = SharedDraft(EN_TEXT)
    show(loaded(draft))
    compose.onNodeWithText("Summarize").performClick()
    compose.waitForIdle()
    field().assertTextContains("Summarize this briefly.", substring = true)
    field().assertTextContains(EN_TEXT, substring = true)

    compose.onNodeWithText("Translate").performClick()
    compose.waitForIdle()
    field().assertTextContains("Translate this. Target language: English.", substring = true)
    compose.onNodeWithText("Summarize this briefly.", substring = true).assertDoesNotExist()

    // Tapping the chosen chip again takes the instruction off; the text is still there.
    compose.onNodeWithText("Translate").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Translate this.", substring = true).assertDoesNotExist()
    field().assertTextContains(EN_TEXT, substring = true)
    assertEquals(EN_TEXT, draft.text)
    assertEquals(emptyList<String>(), sent)
  }

  @Test
  fun anInstructionFromBeforeALanguageChangeIsReplacedAndNeverStacked() {
    val draft = SharedDraft(EN_TEXT)
    show(loaded(draft))
    compose.onNodeWithText("Translate").performClick()
    compose.waitForIdle()
    assertEquals(ShareAction.TRANSLATE, draft.selected)

    // The app's language becomes Ukrainian under the same draft; then Explain is tapped.
    compose.runOnIdle { language = "uk" }
    compose.waitForIdle()
    assertEquals("the chosen chip is still the chosen one", ShareAction.TRANSLATE, draft.selected)
    compose.onNodeWithText("Пояснити").performClick()
    compose.waitForIdle()

    val expected = "Поясни це простими словами.\n\n$EN_TEXT"
    assertEquals(expected, draft.text)
    field().assertTextEquals(expected)
    assertEquals(0, "Translate this".toRegex().findAll(draft.text).count())
  }

  @Test
  fun typedTextIsNotMergedIntoAShareNorLostByIt() {
    show(loaded(null))
    field().performTextInput("my own words")
    compose.waitForIdle()
    // A share arrives: its draft is shown alone. The typed text is not merged in.
    val draft = SharedDraft("from another app")
    compose.runOnIdle { ui = loaded(draft) }
    compose.waitForIdle()
    field().assertTextEquals("from another app")
    // Opening an existing chat: no draft, and none of the shared text shows.
    compose.runOnIdle { ui = loaded(null) }
    compose.waitForIdle()
    compose.onNodeWithText("from another app", substring = true).assertDoesNotExist()
    field().assertTextEquals("my own words")
  }

  @Test
  fun aSecondShareShowsOnlyItself() {
    val first = SharedDraft("first share")
    show(loaded(first))
    compose.onNodeWithText("Explain").performClick()
    compose.waitForIdle()
    val second = SharedDraft("second share")
    compose.runOnIdle { ui = loaded(second) }
    compose.waitForIdle()
    field().assertTextEquals("second share")
    assertEquals(null, second.selected)
    compose.onNodeWithText("first share", substring = true).assertDoesNotExist()
  }

  @Test
  fun sendingSendsTheDraftTextOnce() {
    val draft = SharedDraft("share me")
    show(loaded(draft))
    compose.onNodeWithText("Summarize").performClick()
    compose.waitForIdle()
    compose.onNodeWithContentDescription("Send").performClick()
    assertEquals(listOf("Summarize this briefly.\n\nshare me"), sent)
  }

  @Test
  fun withoutAModelTheDraftIsKeptAndSendingIsOff() {
    show(noModel(SharedDraft(EN_TEXT)))
    field().assertTextContains(EN_TEXT)
    compose.onNodeWithText("What you shared is saved as a draft. Choose a model to send it.").assertExists()
    compose.onNodeWithText("Browse models").assertExists()
    compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
    assertEquals(emptyList<String>(), sent)
  }

  @Test
  fun aCutTextSaysSoAsStatusAboveTheDraftAndNotInsideIt() {
    val draft = SharedDraft(EN_TEXT, truncated = true)
    show(loaded(draft))
    compose.onNodeWithTag("share_truncated").assertExists()
    compose.onNodeWithText("Shortened to fit the model", substring = true).assertExists()
    // The text field holds the text and nothing else.
    field().assertTextEquals(EN_TEXT)
    // A text that was not cut shows no status.
    compose.runOnIdle { ui = loaded(SharedDraft(EN_TEXT)) }
    compose.waitForIdle()
    compose.onNodeWithTag("share_truncated").assertDoesNotExist()
  }

  private companion object {
    const val EN_TEXT =
      "Lomio keeps every conversation on your phone. Models run locally with llama.cpp, so nothing you type leaves the device unless you export it."
  }
}
