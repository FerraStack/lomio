package dev.lomio.ui.chat

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import dev.lomio.R
import dev.lomio.data.db.MessageRole
import dev.lomio.data.settings.ThemeMode
import dev.lomio.domain.UiMessage
import dev.lomio.domain.UiTextFile
import dev.lomio.ui.assertFrameIsClean
import dev.lomio.ui.assertWhollyVisible
import dev.lomio.ui.components.Format
import dev.lomio.ui.theme.LomioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Attaching a text file at the Pixel 7 window, in every language the app ships and both themes: the
 * chips in the composer (one shortened), files that no longer fit the model, a file being read, a
 * refused file and the chips on the sent message. Each frame is measured as the share frames are,
 * and the controls are checked for what they do. CI posts the screenshots.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
abstract class TextFileFrames(private val prefix: String, private val question: String, private val answer: String) {
  @get:Rule val compose = createComposeRule()

  private val app get() = RuntimeEnvironment.getApplication()
  private fun s(id: Int, vararg args: Any) = app.getString(id, *args)
  private fun size(bytes: Long) = Format.bytes(bytes, app.resources.configuration.locales[0])

  private val model = PickerModel("m1", "Qwen3 1.7B", "Q4_K_M", 1_280_000_000, loaded = true)

  private val notes = ComposerFile("1", "meeting-notes.md", 2_300)
  private val table = ComposerFile("2", "quarterly-sales-by-region-and-product-line-2026.csv", 1_450_000, truncated = true)

  private fun loaded(
    files: List<ComposerFile> = listOf(notes, table),
    reading: Boolean = false,
    tooLong: Boolean = false,
    error: String? = null,
    messages: List<UiMessage> = emptyList(),
  ) =
    ChatUiState(
      modelName = "Qwen3 1.7B",
      modelStatus = ModelStatus.LOADED,
      downloadedModels = listOf(model),
      lastModel = model,
      supportsVision = true,
      textFiles = files,
      readingFile = reading,
      filesTooLong = tooLong,
      error = error,
      messages = messages,
    )

  private val removed = mutableListOf<String>()
  private val sent = mutableListOf<String>()
  private var cancelled = 0

  private fun frame(
    name: String,
    dark: Boolean,
    ui: ChatUiState,
    holdClock: Boolean = false,
    act: ComposeContentTestRule.() -> Unit = {},
    audit: ComposeContentTestRule.() -> Unit,
  ) {
    // A snackbar or a spinner: the clock is held so the frame is the one asked for.
    if (holdClock) compose.mainClock.autoAdvance = false
    compose.setContent {
      CompositionLocalProvider(LocalInspectionMode provides true) {
        LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) {
          ChatScreen(ui, ChatActions(onRemoveFile = { removed += it }, onSend = { sent += it }, onCancelReadingFiles = { cancelled++ }))
        }
      }
    }
    if (holdClock) compose.mainClock.advanceTimeBy(600) else compose.waitForIdle()
    compose.act()
    if (holdClock) compose.mainClock.advanceTimeBy(100) else compose.waitForIdle()
    compose.audit()
    val theme = if (dark) "dark" else "light"
    compose.assertFrameIsClean("$prefix$name $theme", covering = hasContentDescription(s(R.string.chat_send)))
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/$prefix${name}_$theme.png")
  }

  private fun field() = compose.onNode(hasSetTextAction())

  private fun send() = compose.onNodeWithContentDescription(s(R.string.chat_send))

  private fun attach() = compose.onNodeWithContentDescription(s(R.string.chat_attach_file))

  /** Both attach buttons, the field and Send are whole and side by side, under the files. */
  private fun ComposeContentTestRule.composerRow() {
    attach().assertWhollyVisible("Attach file")
    onNodeWithContentDescription(s(R.string.chat_attach_image)).assertWhollyVisible("Attach image")
    assertBoxWhollyVisible("message field", field())
    send().assertWhollyVisible("Send")
    assertTrue(rectOf(attach()).right <= rectOf(field()).left + 0.5f)
    assertTrue(rectOf(field()).right <= rectOf(send()).left + 0.5f)
  }

  private fun attached(dark: Boolean) =
    frame("files_attached", dark, loaded(), act = { field().performTextInput(question) }) {
      composerRow()
      onNodeWithText(notes.name).assertWhollyVisible("first file name")
      onNodeWithText(size(notes.sizeBytes)).assertWhollyVisible("first file size")
      onNodeWithText(s(R.string.file_chip_truncated, size(table.sizeBytes))).assertWhollyVisible("shortened size")
      val note = onNodeWithTag("files_note")
      note.assertWhollyVisible("shortened status")
      onNodeWithText(s(R.string.file_truncated_status)).assertWhollyVisible("shortened status text")
      assertAbove("files above the field", rectOf(note), rectOf(field()))
      send().assertIsEnabled()
    }

  @Test fun attachedLight() = attached(dark = false)

  @Test fun attachedDark() = attached(dark = true)

  private fun tooLong(dark: Boolean) =
    frame("files_too_long", dark, loaded(tooLong = true), act = { field().performTextInput(question) }) {
      composerRow()
      onNodeWithText(s(R.string.files_too_long)).assertWhollyVisible("too long status")
      send().assertIsNotEnabled()
    }

  @Test fun tooLongLight() = tooLong(dark = false)

  @Test fun tooLongDark() = tooLong(dark = true)

  private fun reading(dark: Boolean) =
    frame("files_reading", dark, loaded(files = listOf(notes), reading = true), holdClock = true, act = { field().performTextInput(question) }) {
      composerRow()
      onNodeWithText(s(R.string.file_reading)).assertWhollyVisible("reading status")
      send().assertIsNotEnabled()
      onNodeWithContentDescription(s(R.string.action_cancel)).performClick()
      assertEquals(1, cancelled)
    }

  @Test fun readingLight() = reading(dark = false)

  @Test fun readingDark() = reading(dark = true)

  private fun refused(dark: Boolean) {
    val message = s(R.string.err_file_not_text, "holiday-photos.txt")
    frame("files_refused", dark, loaded(files = emptyList(), error = message), holdClock = true) {
      val text = onNodeWithText(message)
      text.assertWhollyVisible("the refusal")
      assertAbove("the message sits above the composer", rectOf(text), rectOf(onNodeWithTag("composer_controls")))
      composerRow()
      send().assertIsNotEnabled()
    }
  }

  @Test fun refusedLight() = refused(dark = false)

  @Test fun refusedDark() = refused(dark = true)

  private fun sentMessage(dark: Boolean) {
    val messages =
      listOf(
        UiMessage(
          "u",
          MessageRole.USER,
          question,
          files = listOf(UiTextFile(notes.name, notes.sizeBytes), UiTextFile(table.name, table.sizeBytes, truncated = true)),
        ),
        UiMessage("a", MessageRole.ASSISTANT, answer),
      )
    frame("files_sent", dark, loaded(files = emptyList(), messages = messages)) {
      onNodeWithText(notes.name, useUnmergedTree = true).assertWhollyVisible("file name on the message")
      onNodeWithText(s(R.string.file_chip_truncated, size(table.sizeBytes)), useUnmergedTree = true).assertWhollyVisible("shortened mark on the message")
      assertEquals(2, onAllNodesWithContentDescription(s(R.string.message_attached_file), useUnmergedTree = true).fetchSemanticsNodes().size)
      assertAbove("files above the question", rectOf(onNodeWithText(notes.name)), rectOf(onNodeWithText(question)))
      composerRow()
    }
  }

  @Test fun sentLight() = sentMessage(dark = false)

  @Test fun sentDark() = sentMessage(dark = true)

  @Test
  fun filesAloneCanBeSentAndEachCanBeRemoved() {
    compose.setContent {
      LomioTheme {
        ChatScreen(loaded(), ChatActions(onRemoveFile = { removed += it }, onSend = { sent += it }))
      }
    }
    compose.onNodeWithContentDescription(s(R.string.chat_remove_file, table.name)).performClick()
    assertEquals(listOf("2"), removed)
    send().performClick()
    assertEquals(listOf(""), sent)
  }

  @Test
  fun withoutALoadedModelThereIsNoFileButton() {
    compose.setContent { LomioTheme { ChatScreen(ChatUiState(), ChatActions()) } }
    assertTrue(compose.onAllNodesWithContentDescription(s(R.string.chat_attach_file)).fetchSemanticsNodes().isEmpty())
    assertTrue(compose.onAllNodesWithText(s(R.string.file_reading)).fetchSemanticsNodes().isEmpty())
  }
}

class TextFileFramesEn : TextFileFrames("", "Which region sold the most?", "The north region sold the most this quarter.")

@Config(qualifiers = "+ru")
class TextFileFramesRu : TextFileFrames("ru_", "Какой регион продал больше всего?", "Больше всего в этом квартале продал северный регион.")

@Config(qualifiers = "+uk")
class TextFileFramesUk : TextFileFrames("uk_", "Який регіон продав найбільше?", "Найбільше в цьому кварталі продав північний регіон.")
