package dev.lomio.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.lomio.R
import dev.lomio.data.ChatRepository
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.MessageRole
import dev.lomio.data.db.ModelState
import dev.lomio.data.hf.TokenCheck
import dev.lomio.data.settings.AppSettings
import dev.lomio.data.settings.ThemeMode
import dev.lomio.data.transfer.ChatArchive
import dev.lomio.domain.Fit
import dev.lomio.engine.localized
import dev.lomio.llama.GgufProblem
import dev.lomio.ui.chat.ChatActions
import dev.lomio.ui.chat.ChatScreen
import dev.lomio.ui.chat.ChatUiState
import dev.lomio.ui.components.ExportErrorDialog
import dev.lomio.ui.components.Format
import dev.lomio.ui.models.ModelCardState
import dev.lomio.ui.models.ModelsActions
import dev.lomio.ui.models.ModelsScreen
import dev.lomio.ui.models.ModelsUiState
import dev.lomio.ui.settings.SettingsScreen
import dev.lomio.ui.settings.TokenCheckState
import dev.lomio.ui.theme.LomioTheme
import java.io.File
import java.net.UnknownHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The refused-export dialog for a chat with a long title, and model cards with the projector and size
 * errors, in the three languages and both themes. Each message must show whole.
 */
@OptIn(ExperimentalRoborazziApi::class, ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ErrorTextFramesTest {
  @get:Rule val compose = createComposeRule()

  @get:Rule val tmp = TemporaryFolder()

  private val ctx: Context = ApplicationProvider.getApplicationContext()

  private fun setScreen(dark: Boolean, content: @Composable () -> Unit) {
    compose.setContent {
      CompositionLocalProvider(LocalInspectionMode provides true) {
        LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) { content() }
      }
    }
    compose.waitForIdle()
  }

  private fun mode(dark: Boolean) = if (dark) "dark" else "light"

  /** The dialog's text as the app produces it: a real export of a real chat with a message too long to back up. */
  private fun refusalFor(title: String): String {
    Dispatchers.setMain(UnconfinedTestDispatcher())
    val db = LomioDatabase.inMemory(ctx)
    try {
      return runBlocking {
        val chats = ChatRepository(db)
        val chat = chats.create(null, title)
        chats.addMessage(chat.id, MessageRole.USER, "x".repeat(ChatArchive.MAX_ROW_BYTES))
        FakeDocuments.register(File(tmp.root, "export.json").apply { createNewFile() })
        val vm = TransferViewModel(ChatArchive(db)) { ctx.resources }
        vm.export(ctx.contentResolver, FakeDocuments.URI, ExportRequest(listOf(chat.id), ExportFormat.JSON)).join()
        checkNotNull(vm.exportError.value)
      }
    } finally {
      db.close()
      Dispatchers.resetMain()
    }
  }

  private fun shootRefusal(language: String, title: String, dark: Boolean) {
    assertEquals(language, ctx.resources.configuration.locales[0].language)
    val message = refusalFor(title)
    // The title is longer than the dialog shows: it is cut with an ellipsis, past where the toast ended.
    assertTrue(message, message.contains(title.take(100)) && message.contains("…"))
    setScreen(dark) {
      ChatScreen(ChatUiState(conversationId = "c1", title = title), ChatActions())
      ExportErrorDialog(message, onDismiss = {})
    }
    compose.onNodeWithText(message, useUnmergedTree = true).assertWhollyVisible(message)
    val close = ctx.getString(R.string.action_dismiss)
    compose.onNodeWithText(close, useUnmergedTree = true).assertWhollyVisible(close)
    captureScreenRoboImage("build/outputs/roborazzi/export_refused_${language}_${mode(dark)}.png")
  }

  private val enTitle =
    "Planning a two-week trip through the Carpathian mountains with trains, buses, hostels, a packing list and a budget for four people travelling in May"
  private val ruTitle =
    "Планирование двухнедельного путешествия по Карпатам: поезда, автобусы, хостелы, список вещей и подробный бюджет на четырёх человек в начале мая"
  private val ukTitle =
    "Планування двотижневої подорожі Карпатами: потяги, автобуси, хостели, перелік речей і докладний кошторис на чотирьох людей на початку травня"

  @Test fun refusalEnLight() = shootRefusal("en", enTitle, dark = false)

  @Test fun refusalEnDark() = shootRefusal("en", enTitle, dark = true)

  @Test @Config(qualifiers = "+ru") fun refusalRuLight() = shootRefusal("ru", ruTitle, dark = false)

  @Test @Config(qualifiers = "+ru") fun refusalRuDark() = shootRefusal("ru", ruTitle, dark = true)

  @Test @Config(qualifiers = "+uk") fun refusalUkLight() = shootRefusal("uk", ukTitle, dark = false)

  @Test @Config(qualifiers = "+uk") fun refusalUkDark() = shootRefusal("uk", ukTitle, dark = true)

  private fun failed(id: String, name: String, error: String) =
    ModelCardState(
      id = id, name = name, subtitle = "example/$name-GGUF", quant = "Q4_K_M",
      sizeBytes = 2_370_000_000, state = ModelState.ERROR, error = error, fit = Fit.FITS,
    )

  private fun shootModelErrors(language: String, dark: Boolean) {
    assertEquals(language, ctx.resources.configuration.locales[0].language)
    val errors =
      listOf(
        GgufProblem.WRONG_VALUE_TYPE.localized(ctx.resources, projector = true),
        ctx.getString(R.string.dl_size_over, Format.bytes(2_370_000_000)),
        ctx.getString(R.string.dl_size_short, Format.bytes(12_500_000), Format.bytes(2_370_000_000)),
      )
    setScreen(dark) {
      ModelsScreen(ModelsUiState(models = errors.mapIndexed { i, e -> failed("m$i", "Model-${i + 1}", e) }), ModelsActions())
    }
    errors.forEach { compose.onNodeWithText(it, useUnmergedTree = true).assertWhollyVisible(it) }
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/model_errors_${language}_${mode(dark)}.png")
    // After the capture, so a failing run still leaves the frame to look at.
    assertSizesOnOneLine(errors[1], Format.bytes(2_370_000_000))
    assertSizesOnOneLine(errors[2], Format.bytes(12_500_000), Format.bytes(2_370_000_000))
  }

  /** Each of [sizes] starts and ends on the same line of the card's error text as laid out. */
  private fun assertSizesOnOneLine(error: String, vararg sizes: String) {
    val layouts = mutableListOf<TextLayoutResult>()
    compose.onNodeWithText(error, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
    val layout = layouts.single()
    for (size in sizes) {
      val start = error.indexOf(size)
      assertTrue("$size not in $error", start >= 0)
      assertEquals("$size is split across lines in: $error", layout.getLineForOffset(start), layout.getLineForOffset(start + size.length - 1))
    }
  }

  /** The Settings token test with no network: the reason is translated and none of it is cut off. */
  private fun shootTokenUnreachable(language: String, dark: Boolean) {
    assertEquals(language, ctx.resources.configuration.locales[0].language)
    val cause = UnknownHostException("Unable to resolve host \"huggingface.co\"")
    val text = ctx.getString(R.string.token_unreachable, ctx.getString(R.string.net_no_connection))
    setScreen(dark) {
      SettingsScreen(AppSettings(hfToken = "hf_example"), {}, {}, tokenCheck = TokenCheckState.Done(TokenCheck.Unreachable(cause)))
    }
    // The text, not the button beside it: it may be the taller of the two.
    compose.onNodeWithText(text, useUnmergedTree = true).performScrollTo()
    compose.waitForIdle()
    compose.onNodeWithText(text, useUnmergedTree = true).assertWhollyVisible(text)
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/token_unreachable_${language}_${mode(dark)}.png")
  }

  @Test fun tokenUnreachableEn() = shootTokenUnreachable("en", dark = false)

  @Test @Config(qualifiers = "+ru") fun tokenUnreachableRu() = shootTokenUnreachable("ru", dark = false)

  @Test @Config(qualifiers = "+uk") fun tokenUnreachableUk() = shootTokenUnreachable("uk", dark = true)

  @Test fun modelErrorsEnLight() = shootModelErrors("en", dark = false)

  @Test fun modelErrorsEnDark() = shootModelErrors("en", dark = true)

  @Test @Config(qualifiers = "+ru") fun modelErrorsRuLight() = shootModelErrors("ru", dark = false)

  @Test @Config(qualifiers = "+ru") fun modelErrorsRuDark() = shootModelErrors("ru", dark = true)

  @Test @Config(qualifiers = "+uk") fun modelErrorsUkLight() = shootModelErrors("uk", dark = false)

  @Test @Config(qualifiers = "+uk") fun modelErrorsUkDark() = shootModelErrors("uk", dark = true)
}
