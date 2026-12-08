package dev.lomio.ui

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import dev.lomio.R
import dev.lomio.data.hf.TokenCheck
import dev.lomio.data.settings.AppSettings
import dev.lomio.data.settings.ThemeMode
import dev.lomio.ui.settings.SettingsScreen
import dev.lomio.ui.settings.TokenCheckState
import dev.lomio.ui.theme.LomioTheme
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Settings token test result at narrow widths and large fonts: it wraps between words only and
 * shows whole, in every language.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TokenTestRowLayoutTest {
  @get:Rule val compose = createComposeRule()

  private val ctx: Context = ApplicationProvider.getApplicationContext()

  private var fontScale by mutableFloatStateOf(1f)
  private var dark by mutableStateOf(false)
  private var check by mutableStateOf<TokenCheckState?>(null)

  private val unreachable =
    TokenCheckState.Done(TokenCheck.Unreachable(UnknownHostException("Unable to resolve host \"huggingface.co\"")))

  /** Every result the row can show, with the text it shows. */
  private fun results(): List<Pair<TokenCheckState, String>> =
    listOf(
      unreachable to ctx.getString(R.string.token_unreachable, ctx.getString(R.string.net_no_connection)),
      TokenCheckState.Done(TokenCheck.Rejected(401)) to ctx.getString(R.string.token_rejected),
      TokenCheckState.Done(TokenCheck.Valid("example-user")) to ctx.getString(R.string.token_valid, "example-user"),
      TokenCheckState.Checking to ctx.getString(R.string.token_checking),
    )

  /** What is wrong with the text [shown] as laid out: a line ending inside a word, overflow or a cut. */
  private fun problems(shown: String): List<String> {
    compose.onNodeWithText(shown, useUnmergedTree = true).performScrollTo()
    compose.waitForIdle()
    val node = compose.onNodeWithText(shown, useUnmergedTree = true)
    val results = mutableListOf<TextLayoutResult>()
    node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
    val layout = node.fetchSemanticsNode().drawnLayout(results.single())
    val found = mutableListOf<String>()
    for (line in 0 until layout.lineCount - 1) {
      val end = layout.getLineEnd(line)
      if (!shown[end - 1].isWhitespace() && !shown[end].isWhitespace()) {
        found += "a line breaks inside a word: \"${shown.substring(layout.getLineStart(line), end)}\" | \"${shown.substring(end).take(12)}\""
      }
    }
    // The drawn layout, not the one the semantics action rebuilds: that one is not sized like the node
    // and reports overflow for a short label that shows whole.
    if (layout.hasVisualOverflow || layout.size.height > node.fetchSemanticsNode().size.height) found += "visual overflow"
    runCatching { node.assertWhollyVisible(shown) }.onFailure { found += it.message.orEmpty() }
    // The first break says enough; a column of single letters has dozens.
    return found.take(2).map { "$it (${layout.lineCount} lines, ${layout.size.width}px wide)" }
  }

  private fun checkRow(language: String, width: Int, scales: List<Float>, frameScale: Float? = null) {
    assertEquals(language, ctx.resources.configuration.locales[0].language)
    assertEquals(width, ctx.resources.configuration.screenWidthDp)
    compose.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalInspectionMode provides true, LocalDensity provides Density(density.density, fontScale)) {
        LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) {
          SettingsScreen(AppSettings(hfToken = "hf_example"), {}, {}, tokenCheck = check)
        }
      }
    }
    val button = ctx.getString(R.string.token_test)
    val failures = mutableListOf<String>()
    for (scale in scales) {
      for ((state, text) in results()) {
        fontScale = scale
        check = state
        compose.waitForIdle()
        val at = "$language ${width}dp ${scale}x"
        failures += problems(button).map { "$at button: $it" }
        failures += problems(text).map { "$at \"$text\": $it" }
      }
    }
    if (frameScale != null) {
      val text = results().first().second
      fontScale = frameScale
      check = unreachable
      for (isDark in listOf(false, true)) {
        dark = isDark
        compose.waitForIdle()
        compose.onNodeWithText(text, useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        val mode = if (isDark) "dark" else "light"
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/token_large_font_${language}_${width}dp_${frameScale}x_$mode.png")
      }
    }
    // After the captures, so a failing run still leaves the frames to look at.
    assertTrue(failures.joinToString("\n", prefix = "\n"), failures.isEmpty())
  }

  @Test @Config(qualifiers = "w360dp-h640dp-xhdpi")
  fun en360() = checkRow("en", 360, listOf(1.3f, 2f), frameScale = 2f)

  @Test @Config(qualifiers = "w411dp-h891dp-xhdpi")
  fun en411() = checkRow("en", 411, listOf(1.3f, 2f))

  @Test @Config(qualifiers = "ru-w360dp-h640dp-xhdpi")
  fun ru360() = checkRow("ru", 360, listOf(1.3f, 2f))

  @Test @Config(qualifiers = "ru-w411dp-h891dp-xhdpi")
  fun ru411() = checkRow("ru", 411, listOf(1.3f, 1.5f, 2f), frameScale = 1.5f)

  @Test @Config(qualifiers = "uk-w360dp-h640dp-xhdpi")
  fun uk360() = checkRow("uk", 360, listOf(1.3f, 2f), frameScale = 2f)

  @Test @Config(qualifiers = "uk-w411dp-h891dp-xhdpi")
  fun uk411() = checkRow("uk", 411, listOf(1.3f, 2f))

  // A width and a scale between the ones above.

  @Test @Config(qualifiers = "w385dp-h780dp-xhdpi")
  fun en385() = checkRow("en", 385, listOf(1.3f, 1.5f, 2f))

  @Test @Config(qualifiers = "ru-w385dp-h780dp-xhdpi")
  fun ru385() = checkRow("ru", 385, listOf(1.3f, 1.5f, 2f))

  @Test @Config(qualifiers = "uk-w385dp-h780dp-xhdpi")
  fun uk385() = checkRow("uk", 385, listOf(1.3f, 1.5f, 2f), frameScale = 2f)
}
