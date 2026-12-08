package dev.lomio.ui.chat

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import dev.lomio.R
import dev.lomio.data.db.MessageRole
import dev.lomio.data.settings.ThemeMode
import dev.lomio.domain.ExitNotice
import dev.lomio.domain.UiMessage
import dev.lomio.ui.assertFrameIsClean
import dev.lomio.ui.assertWhollyVisible
import dev.lomio.ui.theme.LomioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The "why did the app close last time" notice on the chat screen: all three notices (low memory,
 * native crash, ANR) in English, Russian and Ukrainian (the longest strings), light and dark: 18
 * frames, each one a test, so a missing combination is a missing test. Each frame checks that the real, localized text
 * is wholly visible and that Dismiss reaches the actions; the PNGs are what CI posts on the PR.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ExitNoticeScreenshotTest {
  @get:Rule val compose = createComposeRule()

  private val model = PickerModel("m1", "Qwen3 1.7B", "Q4_K_M", 1_280_000_000, loaded = true)

  private fun chat(question: String, answer: String, notice: ExitNotice) =
    ChatUiState(
      conversationId = "c1",
      title = question,
      modelName = "Qwen3 1.7B",
      modelStatus = ModelStatus.LOADED,
      downloadedModels = listOf(model),
      messages = listOf(UiMessage("u1", MessageRole.USER, question), UiMessage("a1", MessageRole.ASSISTANT, answer)),
      exitNotice = notice,
    )

  private fun shoot(language: String, notice: ExitNotice, dark: Boolean) {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals("the qualifier must select $language", language, context.resources.configuration.locales[0].language)
    val (question, answer) =
      when (language) {
        "ru" -> "Как развернуть строку в Kotlin?" to "Используйте `reversed()` из стандартной библиотеки."
        "uk" -> "Як розвернути рядок у Kotlin?" to "Скористайтеся `reversed()` зі стандартної бібліотеки."
        else -> "How do I reverse a string in Kotlin?" to "Use `reversed()` from the standard library."
      }
    var dismissed = false
    compose.setContent {
      CompositionLocalProvider(LocalInspectionMode provides true) {
        LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) {
          ChatScreen(chat(question, answer, notice), ChatActions(onDismissExitNotice = { dismissed = true }))
        }
      }
    }
    compose.waitForIdle()

    val text = context.getString(notice.messageRes())
    compose.onNodeWithText(text).assertWhollyVisible(text)
    val dismiss = context.getString(R.string.action_dismiss)
    compose.onNodeWithText(dismiss).assertWhollyVisible(dismiss)
    compose.assertFrameIsClean("$language ${notice.name} ${if (dark) "dark" else "light"}")
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/exit_notice_${language}_${notice.name.lowercase()}_${if (dark) "dark" else "light"}.png")

    compose.onNodeWithText(dismiss).performClick()
    assertTrue("Dismiss must reach the actions", dismissed)
  }

  @Test fun enLowMemoryLight() = shoot("en", ExitNotice.LOW_MEMORY, dark = false)

  @Test fun enLowMemoryDark() = shoot("en", ExitNotice.LOW_MEMORY, dark = true)

  @Test fun enNativeCrashLight() = shoot("en", ExitNotice.NATIVE_CRASH, dark = false)

  @Test fun enNativeCrashDark() = shoot("en", ExitNotice.NATIVE_CRASH, dark = true)

  @Test fun enAnrLight() = shoot("en", ExitNotice.ANR, dark = false)

  @Test fun enAnrDark() = shoot("en", ExitNotice.ANR, dark = true)

  @Test @Config(qualifiers = "+ru") fun ruLowMemoryLight() = shoot("ru", ExitNotice.LOW_MEMORY, dark = false)

  @Test @Config(qualifiers = "+ru") fun ruLowMemoryDark() = shoot("ru", ExitNotice.LOW_MEMORY, dark = true)

  @Test @Config(qualifiers = "+ru") fun ruNativeCrashLight() = shoot("ru", ExitNotice.NATIVE_CRASH, dark = false)

  @Test @Config(qualifiers = "+ru") fun ruNativeCrashDark() = shoot("ru", ExitNotice.NATIVE_CRASH, dark = true)

  @Test @Config(qualifiers = "+ru") fun ruAnrLight() = shoot("ru", ExitNotice.ANR, dark = false)

  @Test @Config(qualifiers = "+ru") fun ruAnrDark() = shoot("ru", ExitNotice.ANR, dark = true)

  @Test @Config(qualifiers = "+uk") fun ukLowMemoryLight() = shoot("uk", ExitNotice.LOW_MEMORY, dark = false)

  @Test @Config(qualifiers = "+uk") fun ukLowMemoryDark() = shoot("uk", ExitNotice.LOW_MEMORY, dark = true)

  @Test @Config(qualifiers = "+uk") fun ukNativeCrashLight() = shoot("uk", ExitNotice.NATIVE_CRASH, dark = false)

  @Test @Config(qualifiers = "+uk") fun ukNativeCrashDark() = shoot("uk", ExitNotice.NATIVE_CRASH, dark = true)

  @Test @Config(qualifiers = "+uk") fun ukAnrLight() = shoot("uk", ExitNotice.ANR, dark = false)

  @Test @Config(qualifiers = "+uk") fun ukAnrDark() = shoot("uk", ExitNotice.ANR, dark = true)

  @Test
  fun noNoticeWhenThereIsNothingToSay() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    compose.setContent {
      CompositionLocalProvider(LocalInspectionMode provides true) {
        LomioTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
          ChatScreen(chat("q", "a", ExitNotice.ANR).copy(exitNotice = null), ChatActions())
        }
      }
    }
    compose.waitForIdle()
    for (n in ExitNotice.entries) {
      compose.onNodeWithText(context.getString(n.messageRes())).assertDoesNotExist()
    }
  }
}
