package dev.lomio.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import dev.lomio.R
import dev.lomio.data.settings.AppSettings
import dev.lomio.data.settings.ThemeMode
import dev.lomio.domain.Fit
import dev.lomio.domain.LoadSettings
import dev.lomio.llama.FlashAttention
import dev.lomio.llama.KvCacheType
import dev.lomio.ui.assertWhollyVisible
import dev.lomio.ui.models.ModelSettingsActions
import dev.lomio.ui.models.ModelSettingsScreen
import dev.lomio.ui.models.ModelSettingsUiState
import dev.lomio.ui.theme.LomioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The flash attention and context cache rows of both settings screens: what can be chosen, what is
 * blocked and why, and frames in English, Russian and Ukrainian, light and dark.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ContextCacheScreenshotTest {
  @get:Rule val compose = createComposeRule()

  private val strings = mutableMapOf<Int, String>()

  private fun show(dark: Boolean, content: @Composable () -> Unit) {
    compose.setContent {
      val res = LocalContext.current.resources
      listOf(
          R.string.ms_template, R.string.load_apply_note, R.string.load_flash_attn, R.string.load_kv_type,
          R.string.load_kv_needs_flash, R.string.load_kv_model_unsupported, R.string.load_flash_off_blocked,
          R.string.load_cache_gpu_note,
        )
        .forEach { strings[it] = res.getString(it) }
      CompositionLocalProvider(LocalInspectionMode provides true) {
        LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) { content() }
      }
    }
    compose.waitForIdle()
  }

  private fun text(id: Int) = compose.onNodeWithText(strings.getValue(id), useUnmergedTree = true)

  private fun flash(value: FlashAttention) = compose.onNodeWithTag(flashTag(value))

  private fun kv(value: KvCacheType) = compose.onNodeWithTag(kvTag(value))

  /** Scrolls to the text that follows the two rows, so both are in the frame, and captures it. */
  private fun frame(name: String, dark: Boolean, after: Int) {
    text(after).performScrollTo()
    compose.waitForIdle()
    text(R.string.load_flash_attn).assertWhollyVisible("flash attention label")
    text(R.string.load_kv_type).assertWhollyVisible("context cache label")
    FlashAttention.entries.forEach { flash(it).assertWhollyVisible("flash ${it.id}") }
    KvCacheType.entries.forEach { kv(it).assertWhollyVisible("cache ${it.id}") }
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${name}_${if (dark) "dark" else "light"}.png")
  }

  private val modelState =
    ModelSettingsUiState(
      modelId = "m1",
      name = "Qwen3 1.7B",
      load = LoadSettings(kvCacheType = "q8_0"),
      trainedContext = 32_768,
      contextFit = Fit.FITS,
    )

  private fun modelFrame(lang: String, dark: Boolean) {
    show(dark) { ModelSettingsScreen(modelState, ModelSettingsActions()) }
    frame("cache_model_$lang", dark, R.string.ms_template)
  }

  private fun globalFrame(lang: String, dark: Boolean) {
    show(dark) { SettingsScreen(AppSettings(), {}, {}) }
    frame("cache_global_$lang", dark, R.string.load_apply_note)
  }

  @Test fun modelEnLight() = modelFrame("en", dark = false)

  @Test fun modelEnDark() = modelFrame("en", dark = true)

  @Test @Config(qualifiers = "+ru") fun modelRuLight() = modelFrame("ru", dark = false)

  @Test @Config(qualifiers = "+ru") fun modelRuDark() = modelFrame("ru", dark = true)

  @Test @Config(qualifiers = "+uk") fun modelUkLight() = modelFrame("uk", dark = false)

  @Test @Config(qualifiers = "+uk") fun modelUkDark() = modelFrame("uk", dark = true)

  @Test fun globalEnLight() = globalFrame("en", dark = false)

  @Test fun globalEnDark() = globalFrame("en", dark = true)

  @Test @Config(qualifiers = "+ru") fun globalRuLight() = globalFrame("ru", dark = false)

  @Test @Config(qualifiers = "+ru") fun globalRuDark() = globalFrame("ru", dark = true)

  @Test @Config(qualifiers = "+uk") fun globalUkLight() = globalFrame("uk", dark = false)

  @Test @Config(qualifiers = "+uk") fun globalUkDark() = globalFrame("uk", dark = true)

  private fun gpuFrame(lang: String, dark: Boolean) {
    show(dark) {
      ModelSettingsScreen(
        modelState.copy(gpuOn = true, load = LoadSettings(flashAttention = "off", kvCacheType = "q8_0")),
        ModelSettingsActions(),
      )
    }
    // GPU loads keep llama.cpp's defaults, whatever is stored, and nothing can be changed.
    flash(FlashAttention.AUTO).assertIsSelected()
    kv(KvCacheType.F16).assertIsSelected()
    FlashAttention.entries.forEach { flash(it).assertIsNotEnabled() }
    KvCacheType.entries.forEach { kv(it).assertIsNotEnabled() }
    text(R.string.load_cache_gpu_note).assertExists()
    frame("cache_gpu_$lang", dark, R.string.ms_template)
  }

  @Test fun gpuEnLight() = gpuFrame("en", dark = false)

  @Test @Config(qualifiers = "+uk") fun gpuUkDark() = gpuFrame("uk", dark = true)

  private fun blockedFrame(lang: String, dark: Boolean) {
    // The global q8_0 meets a model that turned flash attention off: f16, and the reason.
    show(dark) {
      ModelSettingsScreen(
        modelState.copy(loadBase = LoadSettings(kvCacheType = "q8_0"), load = LoadSettings(flashAttention = "off")),
        ModelSettingsActions(),
      )
    }
    flash(FlashAttention.OFF).assertIsSelected()
    kv(KvCacheType.F16).assertIsSelected()
    kv(KvCacheType.Q8_0).assertIsNotEnabled().assertIsNotSelected()
    text(R.string.load_kv_needs_flash).assertExists()
    frame("cache_blocked_$lang", dark, R.string.ms_template)
  }

  @Test fun blockedEnLight() = blockedFrame("en", dark = false)

  @Test @Config(qualifiers = "+ru") fun blockedRuDark() = blockedFrame("ru", dark = true)

  @Test
  fun aModelThatCannotHaveQ8SaysSo() {
    show(dark = false) {
      ModelSettingsScreen(modelState.copy(modelAllowsQuantizedKv = false), ModelSettingsActions())
    }
    kv(KvCacheType.F16).assertIsSelected()
    kv(KvCacheType.Q8_0).assertIsNotEnabled()
    text(R.string.load_kv_model_unsupported).assertExists()
    // Flash attention off stays available: the cache in use is f16.
    flash(FlashAttention.OFF).assertIsEnabled()
    frame("cache_model_unsupported_en", dark = false, R.string.ms_template)
  }

  @Test
  fun choosingQ8BlocksFlashAttentionOffAndResettingFreesIt() {
    val state = mutableStateOf(ModelSettingsUiState(modelId = "m1", name = "Qwen3 1.7B"))
    show(dark = false) {
      ModelSettingsScreen(state.value, ModelSettingsActions(onLoad = { state.value = state.value.copy(load = it) }))
    }
    flash(FlashAttention.AUTO).assertIsSelected()
    kv(KvCacheType.F16).assertIsSelected()
    kv(KvCacheType.Q8_0).performScrollTo().performClick()
    assertEquals("q8_0", state.value.load.kvCacheType)
    kv(KvCacheType.Q8_0).assertIsSelected()
    flash(FlashAttention.OFF).performScrollTo().assertIsNotEnabled()
    text(R.string.load_flash_off_blocked).assertExists()
    flash(FlashAttention.ON).performClick()
    assertEquals("on", state.value.load.flashAttention)
    compose.onNodeWithContentDescription("Reset Context cache to the global value").performScrollTo().performClick()
    assertNull(state.value.load.kvCacheType)
    flash(FlashAttention.OFF).performScrollTo().assertIsEnabled().performClick()
    assertEquals("off", state.value.load.flashAttention)
    kv(KvCacheType.Q8_0).performScrollTo().assertIsNotEnabled()
    text(R.string.load_kv_needs_flash).assertExists()
  }

  @Test
  fun theGlobalScreenStoresTheChoice() {
    val settings = mutableStateOf(AppSettings())
    show(dark = false) { SettingsScreen(settings.value, { settings.value = it(settings.value) }, {}) }
    kv(KvCacheType.Q8_0).performScrollTo().performClick()
    assertEquals("q8_0", settings.value.load.kvCacheType)
    flash(FlashAttention.OFF).performScrollTo().assertIsNotEnabled()
    // The other load settings are untouched.
    assertEquals(AppSettings().load.copy(kvCacheType = "q8_0"), settings.value.load)
  }
}
