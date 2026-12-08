package dev.lomio.ui.l10n

import dev.lomio.ui.onboarding.OnboardingActions
import dev.lomio.ui.onboarding.OnboardingScreen
import dev.lomio.ui.onboarding.OnboardingStep
import dev.lomio.ui.onboarding.OnboardingUiState
import dev.lomio.ui.onboarding.StarterDownload
import dev.lomio.ui.onboarding.StarterOption
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import dev.lomio.R
import dev.lomio.data.db.ConversationSummary
import dev.lomio.data.db.MessageRole
import dev.lomio.data.db.MessageStatus
import dev.lomio.data.db.ModelState
import dev.lomio.data.settings.AppSettings
import dev.lomio.data.settings.ThemeMode
import dev.lomio.domain.Fit
import dev.lomio.domain.HistoryBucket
import dev.lomio.domain.Storage.LastUsed
import dev.lomio.domain.UiMessage
import dev.lomio.llama.GenerationStats
import dev.lomio.llama.StopReason
import dev.lomio.ui.assertFrameIsClean
import dev.lomio.ui.assertWhollyVisible
import dev.lomio.ui.capturePickerPhoneFrames
import dev.lomio.ui.chat.ChatActions
import dev.lomio.ui.chat.ChatScreen
import dev.lomio.ui.chat.ChatUiState
import dev.lomio.ui.chat.ModelStatus
import dev.lomio.ui.chat.PickerModel
import dev.lomio.ui.components.Format
import dev.lomio.ui.drawer.Destination
import dev.lomio.ui.drawer.DrawerActions
import dev.lomio.ui.drawer.DrawerContent
import dev.lomio.ui.models.ModelCardState
import dev.lomio.ui.models.ModelsActions
import dev.lomio.ui.models.ModelsScreen
import dev.lomio.ui.models.ModelsUiState
import dev.lomio.ui.models.RECOMMENDED
import dev.lomio.ui.models.RecommendedCardState
import dev.lomio.ui.settings.SettingsScreen
import dev.lomio.ui.storage.StorageActions
import dev.lomio.ui.storage.StorageModelRow
import dev.lomio.ui.storage.StorageScreen
import dev.lomio.ui.storage.StorageUiState
import dev.lomio.ui.theme.LomioTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The main screens in Russian and Ukrainian (long words, plural forms), and in a right-to-left
 * layout (`ldrtl`, English strings) to check that nothing is pinned to the left.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class LocaleScreenshotTest {
  @get:Rule val compose = createComposeRule()

  /** The theme, inspection mode and layout direction every frame of this class is rendered in. */
  private fun themed(dark: Boolean, rtl: Boolean = false): @Composable (@Composable () -> Unit) -> Unit = { content ->
    // Forced explicitly: Robolectric's `ldrtl` qualifier doesn't reach Compose's layout direction.
    val direction = if (rtl) LayoutDirection.Rtl else LocalLayoutDirection.current
    CompositionLocalProvider(LocalInspectionMode provides true, LocalLayoutDirection provides direction) {
      LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) { content() }
    }
  }

  private fun setScreen(dark: Boolean, rtl: Boolean = false, content: @Composable () -> Unit) {
    val theme = themed(dark, rtl)
    compose.setContent { theme { content() } }
    compose.waitForIdle()
  }

  private fun shoot(name: String, dark: Boolean = false, rtl: Boolean = false, content: @Composable () -> Unit) {
    setScreen(dark, rtl, content)
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${name}_${if (dark) "dark" else "light"}.png")
  }

  private val model = PickerModel("m1", "Qwen3 1.7B", "Q4_K_M", 1_280_000_000, loaded = true)

  private fun chat(question: String, answer: String, followUp: String) =
    ChatUiState(
      conversationId = "c1",
      title = question,
      modelName = "Qwen3 1.7B",
      modelStatus = ModelStatus.LOADED,
      downloadedModels = listOf(model),
      supportsThinking = true,
      messages =
        listOf(
          UiMessage("u1", MessageRole.USER, question),
          UiMessage(
            "a1",
            MessageRole.ASSISTANT,
            answer,
            reasoning = "…",
            stats = GenerationStats(38, 0, 41, 420, 95.0, 18.3, StopReason.EOS),
          ),
          UiMessage("u2", MessageRole.USER, followUp),
          UiMessage("a2", MessageRole.ASSISTANT, "", status = MessageStatus.STOPPED),
        ),
    )

  private val ruChat =
    chat(
      "Как развернуть строку в Kotlin?",
      "Используйте **`reversed()`** из стандартной библиотеки:\n\n```kotlin\nprintln(\"Lomio\".reversed())\n```",
      "А без стандартной библиотеки?",
    )

  private val ukChat =
    chat(
      "Як розвернути рядок у Kotlin?",
      "Скористайтеся **`reversed()`** зі стандартної бібліотеки:\n\n```kotlin\nprintln(\"Lomio\".reversed())\n```",
      "А без стандартної бібліотеки?",
    )

  private val models =
    ModelsUiState(
      models =
        listOf(
          ModelCardState(
            id = "m1", name = "Qwen3 1.7B", subtitle = "unsloth/Qwen3-1.7B-GGUF", quant = "Q4_K_M",
            sizeBytes = 1_280_000_000, params = 1_720_000_000, contextLength = 40960, loaded = true, fit = Fit.FITS,
          ),
          ModelCardState(
            id = "m2", name = "Gemma 3 4B", subtitle = "unsloth/gemma-3-4b-it-GGUF", quant = "Q4_0",
            sizeBytes = 2_370_000_000, state = ModelState.PAUSED, bytesDone = 1_020_000_000, fit = Fit.TIGHT,
          ),
        ),
      recommended = listOf(RecommendedCardState(RECOMMENDED[1], Fit.FITS, added = false)),
    )

  private val storage =
    StorageUiState(
      loading = false,
      volumeBytes = 128_000_000_000,
      freeBytes = 41_300_000_000,
      models =
        listOf(
          StorageModelRow("g4", "Gemma 3 4B", "Q4_0", 2_370_065_536, LastUsed.MonthsAgo(2), unused = true),
          StorageModelRow("l3", "Llama 3.2 3B", "Q4_0", 1_921_909_280, LastUsed.DaysAgo(3), loaded = true),
          StorageModelRow("q3", "Qwen3 1.7B", "Q4_K_M", 1_107_409_472, LastUsed.WeeksAgo(5), unused = true),
        ),
      chatsBytes = 3_400_000,
      cacheBytes = 12_600_000,
      leftoverBytes = 640_000_000,
      leftoverCount = 2,
    )

  private val now = 1_700_000_000_000

  private val history =
    listOf(
      HistoryBucket.PINNED to listOf(ConversationSummary("p", "Поїздка до Львова", true, now, null)),
      HistoryBucket.TODAY to listOf(ConversationSummary("c1", "New chat", false, now, null)),
      HistoryBucket.THIS_WEEK to listOf(ConversationSummary("c2", "Що таке KV-кеш?", false, now, null)),
    )

  @Test @Config(qualifiers = "+ru") fun ruChat() = shoot("ru_chat") { ChatScreen(ruChat, ChatActions()) }

  @Test @Config(qualifiers = "+ru") fun ruChatDark() = shoot("ru_chat", dark = true) { ChatScreen(ruChat, ChatActions()) }

  @Test @Config(qualifiers = "+ru") fun ruModels() = shoot("ru_models") { ModelsScreen(models, ModelsActions()) }

  @Test @Config(qualifiers = "+ru") fun ruStorage() = shoot("ru_storage") { StorageScreen(storage, StorageActions()) }

  @Test @Config(qualifiers = "+ru") fun ruSettings() = shoot("ru_settings") { SettingsScreen(AppSettings(), {}, {}) }

  @Test @Config(qualifiers = "+uk") fun ukChat() = shoot("uk_chat") { ChatScreen(ukChat, ChatActions()) }

  @Test @Config(qualifiers = "+uk") fun ukDrawer() = shoot("uk_drawer") { DrawerContent(Destination.CHAT, "c1", "", history, DrawerActions()) }

  @Test @Config(qualifiers = "+uk") fun ukStorage() = shoot("uk_storage", dark = true) { StorageScreen(storage, StorageActions()) }

  @Test @Config(qualifiers = "+uk") fun ukSettings() = shoot("uk_settings", dark = true) { SettingsScreen(AppSettings(), {}, {}) }

  private val onboarding =
    OnboardingUiState(
      ramGb = 8,
      options = RECOMMENDED.mapIndexed { i, r -> StarterOption(r, if (i < 3) Fit.FITS else Fit.TIGHT) },
      selected = 2,
    )

  @Test @Config(qualifiers = "+ru") fun ruOnboardingWelcome() = shoot("ru_onboarding_1_welcome") { OnboardingScreen(onboarding, OnboardingActions()) }

  // Phone frames of the full catalog at the window's own size: the natural top, and scrolled to the very end (see capturePickerPhoneFrames).
  @Test @Config(qualifiers = "+ru") fun ruOnboardingPick() = shootPick("ru", dark = false)

  @Test @Config(qualifiers = "+ru") fun ruOnboardingPickDark() = shootPick("ru", dark = true)

  @Test @Config(qualifiers = "+uk") fun ukOnboardingPick() = shootPick("uk", dark = false)

  @Test @Config(qualifiers = "+uk") fun ukOnboardingPickDark() = shootPick("uk", dark = true)

  // Overview: the same picker in a window tall enough for the whole list, every card in one frame.
  @Test @Config(qualifiers = "+en-rUS-h1500dp") fun enOnboardingPickAll() = shootPickAll("en", dark = false)

  @Test @Config(qualifiers = "+en-rUS-h1500dp") fun enOnboardingPickAllDark() = shootPickAll("en", dark = true)

  @Test @Config(qualifiers = "+ru-h1500dp") fun ruOnboardingPickAll() = shootPickAll("ru", dark = false)

  @Test @Config(qualifiers = "+ru-h1500dp") fun ruOnboardingPickAllDark() = shootPickAll("ru", dark = true)

  @Test @Config(qualifiers = "+uk-h1500dp") fun ukOnboardingPickAll() = shootPickAll("uk", dark = false)

  @Test @Config(qualifiers = "+uk-h1500dp") fun ukOnboardingPickAllDark() = shootPickAll("uk", dark = true)

  @Test @Config(qualifiers = "+ru") fun ruOnboardingDownload() = shootDownload("ru", dark = false)

  @Test @Config(qualifiers = "+ru") fun ruOnboardingDownloadDark() = shootDownload("ru", dark = true)

  @Test @Config(qualifiers = "+uk") fun ukOnboardingDownload() = shootDownload("uk", dark = false)

  @Test @Config(qualifiers = "+uk") fun ukOnboardingDownloadDark() = shootDownload("uk", dark = true)

  /**
   * The picker with a selection other than the preselected recommendation: Bonsai is picked, so the
   * button reads Bonsai's size while the Recommended tag stays on Qwen3.5 2B.
   */
  private val pickState = onboarding.copy(step = OnboardingStep.PICK, selected = 0)

  /** The picker's heading, RAM line, the first [cards] cards with their real text, the tag, and both buttons: each wholly in view. */
  private fun assertPickFrame(language: String, cards: Int) {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val heading = context.getString(R.string.onboarding_pick_title)
    compose.onNodeWithText(heading).assertWhollyVisible(heading)
    val ram = context.getString(R.string.onboarding_pick_ram, context.getString(R.string.onboarding_ram_gb, pickState.ramGb))
    compose.onNodeWithText(ram).assertWhollyVisible(ram)
    pickState.options.take(cards).forEach { option ->
      val m = option.model
      compose.onNodeWithText(m.title).assertWhollyVisible(m.title)
      compose.onNodeWithText(m.note(language)).assertWhollyVisible(m.note(language))
      val size = "${Format.bytes(m.totalBytes)} · ${m.quant}"
      compose.onNodeWithText(size).assertWhollyVisible(size)
    }
    val recommended = context.getString(R.string.onboarding_recommended)
    compose.onNodeWithText(recommended).assertWhollyVisible(recommended)
    val total = context.getString(R.string.onboarding_download_size, Format.bytes(pickState.options[pickState.selected].model.totalBytes))
    compose.onNodeWithText(total).assertWhollyVisible(total)
    val skip = context.getString(R.string.onboarding_skip)
    compose.onNodeWithText(skip).assertWhollyVisible(skip)
  }

  /**
   * The phone-width picker: the full catalog at its natural top, then scrolled to the very end, each
   * audited line by line; only a card cut by the scroll area's own edge is excused (see capturePickerPhoneFrames).
   */
  private fun shootPick(language: String, dark: Boolean, rtl: Boolean = false, name: String = "${language}_onboarding_2_pick") {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals(language, context.resources.configuration.locales[0].language)
    val mode = if (dark) "dark" else "light"
    compose.capturePickerPhoneFrames(context, language, pickState, themed(dark, rtl)) { frame, suffix ->
      frame.captureRoboImage("build/outputs/roborazzi/${name}${suffix}_$mode.png")
    }
  }

  /** The whole picker in a window tall enough for it: every card, the note and both buttons, none cut. */
  private fun shootPickAll(language: String, dark: Boolean) {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals(language, context.resources.configuration.locales[0].language)
    setScreen(dark) { OnboardingScreen(pickState, OnboardingActions()) }
    assertPickFrame(language, cards = pickState.options.size)
    val note = context.getString(R.string.onboarding_pick_note)
    compose.onNodeWithText(note).assertWhollyVisible(note)
    compose.assertFrameIsClean("$language pick, whole list")
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${language}_onboarding_2_pick_all_${if (dark) "dark" else "light"}.png")
  }

  /** The projector counts in the total: weights done and part of the projector, from the real catalog values. */
  private fun shootDownload(language: String, dark: Boolean) {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals(language, context.resources.configuration.locales[0].language)
    val model = onboarding.options[onboarding.selected].model
    val projector = checkNotNull(model.projector) { "${model.title} must ship a projector for this capture" }
    val done = model.sizeBytes + projector.sizeBytes * 2 / 5
    val state = onboarding.copy(step = OnboardingStep.DOWNLOAD, download = StarterDownload.Running(done, model.totalBytes))
    setScreen(dark) { OnboardingScreen(state, OnboardingActions()) }
    val progress = context.getString(R.string.onboarding_progress, Format.bytes(done), Format.bytes(model.totalBytes))
    compose.onNodeWithText(progress).assertWhollyVisible(progress)
    val heading = context.getString(R.string.onboarding_downloading_title, model.title)
    compose.onNodeWithText(heading).assertWhollyVisible(heading)
    val percent = context.getString(R.string.onboarding_percent, (done.toFloat() / model.totalBytes * 100).toInt())
    compose.onNodeWithText(percent).assertWhollyVisible(percent)
    compose.assertFrameIsClean("$language progress")
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${language}_onboarding_3_download_${if (dark) "dark" else "light"}.png")
  }

  // English strings in a right-to-left layout: the same two audited phone frames as the other pickers.
  @Test fun rtlOnboardingPick() = shootPick("en", dark = false, rtl = true, name = "rtl_onboarding_2_pick")

  @Test fun rtlChat() = shoot("rtl_chat", rtl = true) { ChatScreen(ruChat, ChatActions()) }

  @Test fun rtlStorage() = shoot("rtl_storage", rtl = true) { StorageScreen(storage, StorageActions()) }
}
