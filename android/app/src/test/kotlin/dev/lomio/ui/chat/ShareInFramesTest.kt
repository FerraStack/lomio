package dev.lomio.ui.chat

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import dev.lomio.R
import dev.lomio.data.settings.ThemeMode
import dev.lomio.domain.ShareAction
import dev.lomio.launch.LaunchAction
import dev.lomio.launch.LaunchIntents
import dev.lomio.ui.assertFrameIsClean
import dev.lomio.ui.assertWhollyVisible
import dev.lomio.ui.theme.LomioTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What an incoming share looks like at 1078 x 2399 (the Pixel 7 window), in every language the
 * app ships and both themes: the draft with its chips, a chosen chip, the no-model state, an
 * attached image, a refused image, and a long cut draft scrolled to its end. Each frame is also
 * measured: nothing leaves the window, nothing is cut by a scroll edge or a bar, and the
 * controls and status lines do not overlap one another. CI posts the screenshots.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
abstract class ShareInFrames(private val prefix: String, private val sentence: String) {
  @get:Rule val compose = createComposeRule()
  @get:Rule val tmp = TemporaryFolder()

  private val app get() = RuntimeEnvironment.getApplication()
  private fun s(id: Int) = app.getString(id)

  private val model = PickerModel("m1", "Qwen3 1.7B", "Q4_K_M", 1_280_000_000, loaded = true)

  private val short = sentence.trim()

  private fun loaded(draft: SharedDraft, attachments: List<String> = emptyList(), error: String? = null) =
    ChatUiState(
      modelName = "Qwen3 1.7B",
      modelStatus = ModelStatus.LOADED,
      downloadedModels = listOf(model),
      lastModel = model,
      supportsVision = true,
      sharedDraft = draft,
      attachments = attachments,
      error = error,
    )

  private fun noModel(draft: SharedDraft) = ChatUiState(sharedDraft = draft)

  /** What the intent parser makes of a long text: cut at the byte cap, flagged. */
  private fun longDraft(): SharedDraft {
    val cleaned = LaunchIntents.cleanSharedText(sentence.repeat(1_000) + " END")!!
    assertTrue("the text must be cut for this frame", cleaned.truncated)
    return SharedDraft(cleaned.text, cleaned.truncated)
  }

  private fun image(): String {
    val file = File(tmp.newFolder(), "attached.jpg")
    val bitmap = Bitmap.createBitmap(120, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 90, 40)) }
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    return file.path
  }

  @Composable
  private fun Screen(ui: ChatUiState) {
    ChatScreen(ui, ChatActions())
  }

  /** Renders [ui], runs [act], measures with [audit] and writes `<prefix><name>_<theme>.png`. */
  private fun frame(
    name: String,
    dark: Boolean,
    ui: ChatUiState,
    holdClock: Boolean = false,
    act: ComposeContentTestRule.() -> Unit = {},
    audit: ComposeContentTestRule.() -> Unit,
  ) {
    // A snackbar frame holds the clock: the message is on screen for a few seconds only.
    if (holdClock) compose.mainClock.autoAdvance = false
    compose.setContent {
      CompositionLocalProvider(LocalInspectionMode provides true) {
        LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) { Screen(ui) }
      }
    }
    if (holdClock) compose.mainClock.advanceTimeBy(600) else compose.waitForIdle()
    compose.act()
    if (holdClock) compose.mainClock.advanceTimeBy(100) else compose.waitForIdle()
    compose.audit()
    // The repository's frame audit: every text line on screen shows whole (or not at all), and none lies under Send.
    compose.assertFrameIsClean("${prefix}$name ${if (dark) "dark" else "light"}", covering = hasContentDescription(s(R.string.chat_send)))
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${prefix}${name}_${if (dark) "dark" else "light"}.png")
  }

  // ---- Measuring ----

  private fun field() = compose.onNode(hasSetTextAction())

  private fun send() = compose.onNodeWithContentDescription(s(R.string.chat_send))

  private val chipLabels get() = listOf(R.string.share_chip_summarize, R.string.share_chip_translate, R.string.share_chip_explain).map(::s)

  /** The chips, the message field and Send are whole, in order, not overlapping, and the chips are real touch targets. */
  private fun ComposeContentTestRule.firstScreenControls(): Pair<androidx.compose.ui.geometry.Rect, androidx.compose.ui.geometry.Rect> {
    val chips = rectOf(onNodeWithTag("share_chips"))
    for (label in chipLabels) {
      onNodeWithText(label).assertWhollyVisible("chip $label")
      onNodeWithText(label).assertTouchHeightIsEqualTo(48.dp)
    }
    assertBoxWhollyVisible("message field", field())
    send().assertWhollyVisible("Send")
    val fieldRect = rectOf(field())
    val sendRect = rectOf(send())
    assertAbove("chips above the message field", chips, fieldRect)
    // Each shared paragraph here needs the wide layout. Both attachment controls and
    // Send must be below the editor, and the editor must span all three controls.
    val attach = onNodeWithContentDescription(s(R.string.chat_attach_file))
    val photo = onNodeWithContentDescription(s(R.string.chat_attach_image))
    attach.assertWhollyVisible("Attach file")
    photo.assertWhollyVisible("Attach image")
    assertAbove("message field above Send", fieldRect, sendRect)
    assertAbove("message field above Attach file", fieldRect, rectOf(attach))
    assertAbove("message field above Attach image", fieldRect, rectOf(photo))
    assertTrue("the draft should use the whole row", fieldRect.left <= rectOf(attach).left && fieldRect.right >= sendRect.right)
    return chips to fieldRect
  }

  // ---- Default, selected, no model: every theme in this class's language ----

  @Test fun chipsLight() = frame("share_chips", false, loaded(SharedDraft(short))) { firstScreenControls() }

  @Test fun chipsDark() = frame("share_chips", true, loaded(SharedDraft(short))) { firstScreenControls() }

  @Test
  fun codeSelectionInTheComposer() {
    val code = "Explain this code:\n\nfn word_counts() {}"
    val intent = Intent(Intent.ACTION_SEND).setPackage(app.packageName)
      .setType("text/plain").putExtra(Intent.EXTRA_TEXT, code)
    val action = LaunchIntents.parse(intent) as LaunchAction.NewChat
    val content = requireNotNull(action.shared)
    assertTrue(!action.ask && !content.truncated && content.file == null && content.image == null)
    val draft = SharedDraft(requireNotNull(content.text), content.truncated)
    frame("share_code", true, loaded(draft)) {
      firstScreenControls()
      assertEquals(code, draft.text)
    }
  }

  private fun selected(dark: Boolean) {
    val draft = SharedDraft(short)
    frame("share_chip_selected", dark, loaded(draft), act = { onNodeWithText(s(R.string.share_chip_translate)).performClick() }) {
      firstScreenControls()
      assertEquals(ShareAction.TRANSLATE, draft.selected)
      // The instruction heads the text, in this language, and the shared text is intact below it.
      val language = app.resources.configuration.locales[0].let { it.getDisplayLanguage(it) }
      assertTrue("the instruction heads the text: ${draft.text}", draft.text.startsWith(app.getString(R.string.share_prompt_translate, language)))
      assertTrue(draft.text.endsWith(short))
    }
  }

  @Test fun chipSelectedLight() = selected(dark = false)

  @Test fun chipSelectedDark() = selected(dark = true)

  private fun noModelFrame(dark: Boolean) =
    frame("share_no_model", dark, noModel(SharedDraft(short))) {
      val note = onNodeWithText(s(R.string.share_draft_kept))
      note.assertWhollyVisible("draft kept note")
      onNodeWithText(s(R.string.chat_browse_models)).assertWhollyVisible("Browse models")
      assertBoxWhollyVisible("message field", field())
      send().assertIsNotEnabled()
      assertTrue(rectOf(note).bottom <= rectOf(field()).top)
    }

  @Test fun noModelLight() = noModelFrame(dark = false)

  @Test fun noModelDark() = noModelFrame(dark = true)

  // ---- An attached image, a refused image ----

  private fun imageFrame(dark: Boolean) {
    val path = image()
    frame("share_image", dark, loaded(SharedDraft(short), attachments = listOf(path))) {
      val image = onNodeWithContentDescription(app.getString(R.string.message_attached_image, 1))
      image.assertWhollyVisible("attached image")
      val attached = rectOf(image)
      val (chips, _) = firstScreenControls()
      assertAbove("attached image above the chips", attached, chips)
    }
  }

  @Test fun imageAttachedLight() = imageFrame(dark = false)

  @Test fun imageAttachedDark() = imageFrame(dark = true)

  private fun rejectedFrame(dark: Boolean) {
    val message = s(R.string.err_share_not_image)
    frame("share_image_rejected", dark, loaded(SharedDraft(short), error = message), holdClock = true) {
      val text = onNodeWithText(message)
      text.assertWhollyVisible("the refused-image message")
      assertAbove("the message sits above the composer", rectOf(text), rectOf(onNodeWithTag("composer_controls")))
      firstScreenControls()
    }
  }

  @Test fun imageRejectedLight() = rejectedFrame(dark = false)

  @Test fun imageRejectedDark() = rejectedFrame(dark = true)

  // ---- A long draft that was cut: the status is on the first screen; the draft scrolled to its end ----

  private fun longFrame(dark: Boolean) {
    val draft = longDraft()
    frame(
      "share_long_draft",
      dark,
      loaded(draft),
      act = {
        // Into the field and to the end of the text: the field scrolls to show its last lines.
        field().performClick()
        field().performTextInputSelection(TextRange(draft.text.length))
      },
    ) {
      val status = onNodeWithTag("share_truncated")
      status.assertWhollyVisible("the shortened status")
      val (chips, fieldRect) = firstScreenControls()
      assertAbove("status above the chips", rectOf(status), chips)
      assertTrue(fieldRect.height > 0f)
      // The text carries no marker: the one fact is shown once, as status.
      assertTrue(!draft.text.contains(s(R.string.share_truncated_status)))
    }
  }

  @Test fun longDraftLight() = longFrame(dark = false)

  @Test fun longDraftDark() = longFrame(dark = true)
}

private const val EN = "Lomio keeps every conversation on your phone. Models run locally with llama.cpp, so nothing you type leaves the device unless you export it. "
private const val RU = "Lomio хранит все разговоры на вашем телефоне. Модели работают локально на llama.cpp, поэтому ничего из написанного не покидает устройство, пока вы сами это не экспортируете. "
private const val UK = "Lomio зберігає всі розмови на вашому телефоні. Моделі працюють локально на llama.cpp, тому нічого з написаного не залишає пристрій, доки ви самі цього не експортуєте. "

class ShareInFramesEn : ShareInFrames("", EN)

@Config(qualifiers = "+ru")
class ShareInFramesRu : ShareInFrames("ru_", RU)

@Config(qualifiers = "+uk")
class ShareInFramesUk : ShareInFrames("uk_", UK)
