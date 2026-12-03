package dev.lomio.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import dev.lomio.data.settings.ThemeMode
import dev.lomio.domain.SharedDraft
import dev.lomio.ui.theme.LomioTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What an incoming share looks like in the chat: the text waits in the message field, the
 * Summarize / Translate / Explain chips sit above it, and nothing is sent until Send is pressed.
 * The screenshots (phone width, English, Russian and Ukrainian, light and dark) are posted by CI.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ShareInChatTest {
  @get:Rule val compose = createComposeRule()

  private val sent = mutableListOf<String>()

  private val model = PickerModel("m1", "Qwen3 1.7B", "Q4_K_M", 1_280_000_000, loaded = true)

  private fun loaded(draft: String) =
    ChatUiState(
      modelName = "Qwen3 1.7B",
      modelStatus = ModelStatus.LOADED,
      downloadedModels = listOf(model),
      lastModel = model,
      sharedDraft = SharedDraft(1, draft),
    )

  private val noModel = ChatUiState(sharedDraft = SharedDraft(1, EN_TEXT))

  /** Stands in for the view model: the draft state follows what the screen reports. */
  @Composable
  private fun Host(initial: ChatUiState) {
    var ui by remember { mutableStateOf(initial) }
    ChatScreen(
      ui,
      ChatActions(
        onSend = { sent += it },
        onDraftEdited = { text, action -> ui = ui.copy(sharedDraft = ui.sharedDraft?.copy(text = text, action = action)) },
      ),
    )
  }

  private fun shoot(name: String, dark: Boolean, initial: ChatUiState, act: ComposeContentTestRule.() -> Unit = {}) {
    compose.setContent {
      CompositionLocalProvider(LocalInspectionMode provides true) {
        LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) { Host(initial) }
      }
    }
    compose.waitForIdle()
    compose.act()
    compose.waitForIdle()
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${name}_${if (dark) "dark" else "light"}.png")
  }

  private fun field() = compose.onNode(hasSetTextAction())

  // ---- Screenshots ----

  @Test fun chipsEnLight() = shoot("share_chips", dark = false, loaded(EN_TEXT))

  @Test fun chipsEnDark() = shoot("share_chips", dark = true, loaded(EN_TEXT))

  @Test @Config(qualifiers = "+ru") fun chipsRuLight() = shoot("ru_share_chips", dark = false, loaded(RU_TEXT))

  @Test @Config(qualifiers = "+ru") fun chipsRuDark() = shoot("ru_share_chips", dark = true, loaded(RU_TEXT))

  @Test @Config(qualifiers = "+uk") fun chipsUkLight() = shoot("uk_share_chips", dark = false, loaded(UK_TEXT))

  @Test @Config(qualifiers = "+uk") fun chipsUkDark() = shoot("uk_share_chips", dark = true, loaded(UK_TEXT))

  @Test
  fun chipSelectedEnLight() =
    shoot("share_chip_selected", dark = false, loaded(EN_TEXT)) { onNodeWithText("Translate").performClick() }

  @Test
  fun chipSelectedEnDark() =
    shoot("share_chip_selected", dark = true, loaded(EN_TEXT)) { onNodeWithText("Translate").performClick() }

  @Test
  @Config(qualifiers = "+ru")
  fun chipSelectedRuLight() =
    shoot("ru_share_chip_selected", dark = false, loaded(RU_TEXT)) { onNodeWithText("Перевести").performClick() }

  @Test
  @Config(qualifiers = "+uk")
  fun chipSelectedUkDark() =
    shoot("uk_share_chip_selected", dark = true, loaded(UK_TEXT)) { onNodeWithText("Пояснити").performClick() }

  @Test fun noModelEnLight() = shoot("share_no_model", dark = false, noModel)

  @Test fun noModelEnDark() = shoot("share_no_model", dark = true, noModel)

  @Test @Config(qualifiers = "+ru") fun noModelRuLight() = shoot("ru_share_no_model", dark = false, noModel.copy(sharedDraft = SharedDraft(1, RU_TEXT)))

  @Test @Config(qualifiers = "+uk") fun noModelUkDark() = shoot("uk_share_no_model", dark = true, noModel.copy(sharedDraft = SharedDraft(1, UK_TEXT)))

  // ---- Behaviour ----

  @Test
  fun theDraftWaitsInTheFieldAndIsNotSent() {
    compose.setContent { LomioTheme { Host(loaded(EN_TEXT)) } }
    compose.waitForIdle()
    field().assertTextContains(EN_TEXT)
    // Nothing leaves without Send: the chips only edit the text.
    compose.onNodeWithText("Summarize").performClick()
    compose.onNodeWithText("Explain").performClick()
    assertEquals(emptyList<String>(), sent)
  }

  @Test
  fun aChipPutsItsInstructionInFrontAndAnotherReplacesIt() {
    compose.setContent { LomioTheme { Host(loaded(EN_TEXT)) } }
    compose.waitForIdle()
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
    assertEquals(emptyList<String>(), sent)
  }

  @Test
  fun withoutAModelTheDraftIsKeptAndSendingIsOff() {
    compose.setContent { LomioTheme { Host(noModel) } }
    compose.waitForIdle()
    field().assertTextContains(EN_TEXT)
    compose.onNodeWithText("What you shared is saved as a draft. Choose a model to send it.").assertExists()
    compose.onNodeWithText("Browse models").assertExists()
    compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
    assertEquals(emptyList<String>(), sent)
  }

  private companion object {
    const val EN_TEXT =
      "Lomio keeps every conversation on your phone. Models run locally with llama.cpp, so nothing you type leaves the device unless you export it."
    const val RU_TEXT =
      "Lomio хранит все разговоры на вашем телефоне. Модели работают локально на llama.cpp, поэтому ничего из написанного не покидает устройство, пока вы сами это не экспортируете."
    const val UK_TEXT =
      "Lomio зберігає всі розмови на вашому телефоні. Моделі працюють локально на llama.cpp, тому нічого з написаного не залишає пристрій, доки ви самі цього не експортуєте."
  }
}
