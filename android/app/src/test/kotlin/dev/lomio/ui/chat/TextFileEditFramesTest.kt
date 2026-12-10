package dev.lomio.ui.chat

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import dev.lomio.R
import dev.lomio.data.settings.ThemeMode
import dev.lomio.ui.assertWhollyVisible
import dev.lomio.ui.theme.LomioTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The preview and edit of a waiting text file, from the composer's file chip, at a phone, a landscape
 * phone and an intermediate window, in each shipped language and both themes. The dialog is an alert
 * dialog: it is the only thing on screen to act on, and its own text is checked whole. CI posts the
 * screenshots.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class TextFileEditFrames(private val prefix: String, private val sample: String) {
  @get:Rule val compose = createComposeRule()

  private val app get() = RuntimeEnvironment.getApplication()
  private fun s(id: Int, vararg args: Any) = app.getString(id, *args)

  private val model = PickerModel("m1", "Qwen3 1.7B", "Q4_K_M", 1_280_000_000, loaded = true)
  private val notes = ComposerFile("1", "meeting-notes.md", 2_300)
  /** A fresh editor each time, as the view model makes one per open dialog. */
  private val sampleEdit
    get() = ComposerFileEdit("1", "meeting-notes.md", 2_300, truncated = false, editor = TextFieldState(sample))

  private fun frame(name: String, dark: Boolean, edit: ComposerFileEdit, audit: ComposeContentTestRule.() -> Unit) {
    compose.setContent {
      CompositionLocalProvider(LocalInspectionMode provides true) {
        LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) {
          ChatScreen(
            ChatUiState(
              modelName = "Qwen3 1.7B",
              modelStatus = ModelStatus.LOADED,
              downloadedModels = listOf(model),
              lastModel = model,
              textFiles = listOf(notes),
              fileEdit = edit,
            ),
            ChatActions(),
          )
        }
      }
    }
    compose.waitForIdle()
    compose.audit()
    val theme = if (dark) "dark" else "light"
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/$prefix${name}_$theme.png")
  }

  private fun dialogIsWhole(error: String? = null) {
    compose.onNodeWithText(s(R.string.chat_edit_file)).assertWhollyVisible("dialog title")
    compose.onNodeWithText(s(R.string.file_edit_hint)).assertWhollyVisible("the hint")
    compose.onNodeWithTag("file_edit_text").assertWhollyVisible("the edited text")
    compose.onNodeWithText(s(R.string.action_cancel)).assertWhollyVisible("Cancel")
    compose.onNodeWithText(s(R.string.action_save)).assertWhollyVisible("Save")
    error?.let { compose.onNodeWithText(it).assertWhollyVisible("the refusal") }
  }

  private fun editing(dark: Boolean) =
    frame("edit", dark, sampleEdit) {
      dialogIsWhole()
      compose.onNodeWithText(s(R.string.action_save)).assertIsEnabled()
    }

  /** The dialog with the refusal [message] of a save, which keeps it open. */
  private fun refusedWith(name: String, dark: Boolean, message: String) =
    frame(name, dark, sampleEdit.copy(error = message)) { dialogIsWhole(error = message) }

  private fun refused(dark: Boolean) =
    refusedWith("edit_refused", dark, s(R.string.err_edit_message_too_large, "meeting-notes.md"))

  private fun tooLong(dark: Boolean) =
    refusedWith("edit_too_long", dark, s(R.string.err_file_text_too_long, "meeting-notes.md", 256))

  private fun noRoom(dark: Boolean) = refusedWith("edit_no_room", dark, s(R.string.err_edit_no_room, "meeting-notes.md"))

  @Test fun editingLight() = editing(dark = false)

  @Test fun editingDark() = editing(dark = true)

  @Test fun refusedLight() = refused(dark = false)

  @Test fun refusedDark() = refused(dark = true)

  @Test fun tooLongLight() = tooLong(dark = false)

  @Test fun tooLongDark() = tooLong(dark = true)

  @Test fun noRoomLight() = noRoom(dark = false)

  @Test fun noRoomDark() = noRoom(dark = true)
}

// Phone (Pixel 7 portrait), landscape phone (Pixel 7 turned) and an intermediate window, per language.

@Config(qualifiers = "w411dp-h915dp")
class TextFileEditPhoneEn : TextFileEditFrames("edit_phone_", "# Meeting notes\n- Budget approved\n- Launch moved to May\n")

@Config(qualifiers = "w915dp-h411dp-land")
class TextFileEditLandscapeEn : TextFileEditFrames("edit_land_", "# Meeting notes\n- Budget approved\n- Launch moved to May\n")

@Config(qualifiers = "w600dp-h960dp")
class TextFileEditMidEn : TextFileEditFrames("edit_mid_", "# Meeting notes\n- Budget approved\n- Launch moved to May\n")

@Config(qualifiers = "ru-w411dp-h915dp")
class TextFileEditPhoneRu :
  TextFileEditFrames("ru_edit_phone_", "# Заметки со встречи\n- Бюджет утверждён\n- Запуск перенесён на май\n")

@Config(qualifiers = "ru-w915dp-h411dp-land")
class TextFileEditLandscapeRu :
  TextFileEditFrames("ru_edit_land_", "# Заметки со встречи\n- Бюджет утверждён\n- Запуск перенесён на май\n")

@Config(qualifiers = "ru-w600dp-h960dp")
class TextFileEditMidRu :
  TextFileEditFrames("ru_edit_mid_", "# Заметки со встречи\n- Бюджет утверждён\n- Запуск перенесён на май\n")

@Config(qualifiers = "uk-w411dp-h915dp")
class TextFileEditPhoneUk :
  TextFileEditFrames("uk_edit_phone_", "# Нотатки зі зустрічі\n- Бюджет схвалено\n- Запуск перенесено на травень\n")

@Config(qualifiers = "uk-w915dp-h411dp-land")
class TextFileEditLandscapeUk :
  TextFileEditFrames("uk_edit_land_", "# Нотатки зі зустрічі\n- Бюджет схвалено\n- Запуск перенесено на травень\n")

@Config(qualifiers = "uk-w600dp-h960dp")
class TextFileEditMidUk :
  TextFileEditFrames("uk_edit_mid_", "# Нотатки зі зустрічі\n- Бюджет схвалено\n- Запуск перенесено на травень\n")
