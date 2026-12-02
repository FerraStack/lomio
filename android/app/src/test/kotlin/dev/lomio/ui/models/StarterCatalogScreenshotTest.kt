package dev.lomio.ui.models

import android.content.Context
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import dev.lomio.R
import dev.lomio.data.settings.ThemeMode
import dev.lomio.domain.MemoryFit
import dev.lomio.ui.components.Format
import dev.lomio.ui.theme.LomioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class StarterCatalogScreenshotTest {
  @get:Rule val compose = createComposeRule()

  @Test @Config(qualifiers = "+en-rUS") fun enLight() = shoot("en", ThemeMode.LIGHT)
  @Test @Config(qualifiers = "+en-rUS") fun enDark() = shoot("en", ThemeMode.DARK)
  @Test @Config(qualifiers = "+ru") fun ruLight() = shoot("ru", ThemeMode.LIGHT)
  @Test @Config(qualifiers = "+ru") fun ruDark() = shoot("ru", ThemeMode.DARK)
  @Test @Config(qualifiers = "+uk") fun ukLight() = shoot("uk", ThemeMode.LIGHT)
  @Test @Config(qualifiers = "+uk") fun ukDark() = shoot("uk", ThemeMode.DARK)

  private fun shoot(language: String, theme: ThemeMode) {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals(language, context.resources.configuration.locales[0].language)
    val catalog = RecommendedCatalog.load(context)
    assertTrue(catalog.isNotEmpty())
    val nominalRam = 8L shl 30
    val state = ModelsUiState(
      models = listOf(
        ModelCardState("installed", "Qwen3 1.7B", "unsloth/Qwen3-1.7B-GGUF", quant = "Q4_K_M", sizeBytes = 1_280_000_000),
      ),
      recommended = catalog.map { model ->
        val estimate = model.memoryEstimate(ModelsViewModel.DEFAULT_CTX)
        RecommendedCardState(model, MemoryFit.verdict(estimate, nominalRam, nominalRam), added = false)
      },
    )
    compose.setContent {
      LomioTheme(themeMode = theme, dynamicColor = false) { ModelsScreen(state, ModelsActions()) }
    }
    val list = compose.onNode(hasScrollToIndexAction())
    val firstCard = state.models.size + 2 // Installed and starter section headings.
    catalog.chunked(2).forEachIndexed { page, cards ->
      list.performScrollToIndex(if (page == 0) firstCard - 1 else firstCard + 2 * page)
      if (page == 0) {
        compose.onNode(hasText(context.getString(R.string.models_recommended))).assertIsDisplayed()
      }
      cards.forEach { model ->
        val cardAction = hasClickAction() and hasAnyDescendant(hasText(model.title))
        val card = compose.onNode(cardAction, useUnmergedTree = true).assertIsDisplayed()
        val clipped = card.getBoundsInRoot()
        val full = card.getUnclippedBoundsInRoot()
        assertTrue("${model.title} is clipped", clipped.height >= full.height - 1.dp && clipped.width >= full.width - 1.dp)
        val withinCard = hasAnyAncestor(cardAction)
        val insideIndependentAction = hasAnyAncestor(hasClickAction() and !hasAnyDescendant(hasText(model.title)))
        compose.onNode(withinCard and hasText(model.note(language)), useUnmergedTree = true).assertIsDisplayed()
        val tier = context.getString(
          when (model.tier) {
            ModelTier.TINY -> R.string.rec_tier_tiny
            ModelTier.SMALL -> R.string.rec_tier_small
            ModelTier.MEDIUM -> R.string.rec_tier_medium
          },
        )
        val labels = listOf(tier, context.getString(R.string.rec_min_ram, model.minRamGb), model.quant, Format.bytes(model.totalBytes))
        labels.forEach { label ->
          compose.onNode(withinCard and hasText(label), useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(!hasClickAction() and !insideIndependentAction)
        }
        if (model.vision) {
          val vision = context.getString(R.string.vision_badge)
          compose.onNode(withinCard and hasText(vision), useUnmergedTree = true).assertIsDisplayed()
        }
      }
      val mode = if (theme == ThemeMode.DARK) "dark" else "light"
      compose.onRoot().captureRoboImage("build/outputs/roborazzi/${language}_models_starters_${page + 1}_$mode.png")
    }
  }
}
