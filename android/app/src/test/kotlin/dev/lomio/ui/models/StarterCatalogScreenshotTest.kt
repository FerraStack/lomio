package dev.lomio.ui.models

import android.content.Context
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import dev.lomio.R
import dev.lomio.data.db.ModelState
import dev.lomio.data.hf.GgufNames
import dev.lomio.data.settings.ThemeMode
import dev.lomio.domain.MemoryFit
import dev.lomio.ui.assertWhollyVisible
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
    // The pinned Bonsai pair, mid-download: weights complete, the projector 40% in.
    val bonsai = catalog.first { it.quant == "Q2_0" && it.projector != null }
    val projector = bonsai.projector!!
    val bonsaiDone = bonsai.sizeBytes + projector.sizeBytes * 2 / 5
    val state = ModelsUiState(
      models = listOf(
        ModelCardState("installed", "Qwen3 1.7B", "unsloth/Qwen3-1.7B-GGUF", quant = "Q4_K_M", sizeBytes = 1_280_000_000),
        ModelCardState(
          // The name the app derives from the downloaded file (it differs from the starter card's title).
          "downloading", GgufNames.displayName(bonsai.file), bonsai.repo, quant = bonsai.quant, sizeBytes = bonsai.totalBytes,
          state = ModelState.DOWNLOADING, bytesDone = bonsaiDone, vision = true,
        ),
      ),
      // Odd rows are already added, even rows still offer the download button.
      recommended = catalog.mapIndexed { index, model ->
        val estimate = model.memoryEstimate(ModelsViewModel.DEFAULT_CTX)
        RecommendedCardState(model, MemoryFit.verdict(estimate, nominalRam, nominalRam), added = index % 2 == 1)
      },
    )
    compose.setContent {
      LomioTheme(themeMode = theme, dynamicColor = false) { ModelsScreen(state, ModelsActions()) }
    }
    val list = compose.onNode(hasScrollToIndexAction())
    val mode = if (theme == ThemeMode.DARK) "dark" else "light"
    // The downloading card keeps its quant label and counts the projector bytes in its total.
    list.performScrollToIndex(0)
    val shownProgress = context.getString(
      R.string.models_progress, (bonsaiDone.toFloat() / bonsai.totalBytes * 100).toInt(), Format.bytes(bonsaiDone), Format.bytes(bonsai.totalBytes),
    )
    compose.onNode(hasText(shownProgress), useUnmergedTree = true).assertWhollyVisible(shownProgress)
    compose.onAllNodes(hasText(bonsai.quant), useUnmergedTree = true).onFirst().assertWhollyVisible(bonsai.quant)
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${language}_models_downloading_$mode.png")
    val firstCard = state.models.size + 2 // Installed and starter section headings.
    catalog.chunked(2).forEachIndexed { page, cards ->
      val rows = cards.indices.map { page * 2 + it }
      list.performScrollToIndex(if (page == 0) firstCard - 1 else firstCard + 2 * page)
      if (page == 0) {
        compose.onNode(hasText(context.getString(R.string.models_recommended))).assertIsDisplayed()
      }
      cards.forEachIndexed { i, model ->
        val added = rows[i] % 2 == 1
        val cardAction = hasClickAction() and hasAnyDescendant(hasText(model.title))
        compose.onNode(cardAction, useUnmergedTree = true).assertWhollyVisible(model.title)
        val withinCard = hasAnyAncestor(cardAction)
        val insideIndependentAction = hasAnyAncestor(hasClickAction() and !hasAnyDescendant(hasText(model.title)))
        compose.onNode(withinCard and hasText(model.note(language)), useUnmergedTree = true).assertWhollyVisible(model.note(language))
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
            .assertWhollyVisible(label)
            .assert(!hasClickAction() and !insideIndependentAction)
        }
        // Added cards say so in words; the others offer the download.
        val action = context.getString(if (added) R.string.state_added else R.string.action_download)
        compose.onNode(withinCard and hasText(action), useUnmergedTree = true).assertWhollyVisible(action)
        val otherAction = context.getString(if (added) R.string.action_download else R.string.state_added)
        compose.onNode(withinCard and hasText(otherAction), useUnmergedTree = true).assertDoesNotExist()
        if (model.vision) {
          val vision = context.getString(R.string.vision_badge)
          compose.onNode(withinCard and hasText(vision), useUnmergedTree = true).assertWhollyVisible(vision)
        }
      }
      compose.onRoot().captureRoboImage("build/outputs/roborazzi/${language}_models_starters_${page + 1}_$mode.png")
    }
  }
}
