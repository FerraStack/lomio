package dev.lomio.ui.models

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import dev.lomio.R
import dev.lomio.data.GgufReader
import dev.lomio.data.ModelRepository
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.ModelEntity
import dev.lomio.data.db.ModelState
import dev.lomio.data.db.downloadBytes
import dev.lomio.data.settings.ThemeMode
import dev.lomio.engine.DeviceMemory
import dev.lomio.ui.assertFrameIsClean
import dev.lomio.ui.assertWhollyVisible
import dev.lomio.ui.components.Format
import dev.lomio.ui.theme.LomioTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The starter list on the Models screen in English, Russian and Ukrainian, light and dark.
 *
 * Every frame is a screen whose list ends in view (a page of two starters, or the Bonsai record in
 * each of its states), so the floating "Add model" button only ever covers the empty padding below
 * the last card, and [assertFrameIsClean] checks that text range by text range before each capture.
 * The Bonsai record is the real thing: queued through [HfRepoRoute] and finished through
 * [ModelRepository.withMetadata], and the screen state comes from [modelsUiState], so its starter
 * card says "Added" exactly when the library holds the record.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class StarterCatalogScreenshotTest {
  @get:Rule val compose = createComposeRule()
  @get:Rule val tmp = TemporaryFolder()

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
    val mode = if (theme == ThemeMode.DARK) "dark" else "light"
    val memory = DeviceMemory(availableBytes = 8L shl 30, totalBytes = 8L shl 30)
    val bonsai = catalog.first { it.quant == "Q2_0" && it.projector != null }
    val projector = bonsai.projector!!

    val db = LomioDatabase.inMemory(context)
    try {
      // The Bonsai record as the app creates it: queued from the starter card, then finished with
      // the GGUF header (llama_ftype 41) applied; the record's label is cleared first so the Ready
      // label can only come from that header.
      val repository = ModelRepository(context, db, RecordingScheduler(context), GgufReader { ggufHeader(41) })
      val queued = runBlocking { HfRepoRoute(repository).download(bonsai.toHfFile(), bonsai.toProjectorFile(), repoProjector = null) }
      assertEquals("Q2_0", queued.quant)
      val downloading = queued.copy(state = ModelState.DOWNLOADING, bytesDone = bonsai.sizeBytes + projector.sizeBytes * 2 / 5)
      val file = tmp.newFile(bonsai.file)
      val ready =
        repository.withMetadata(
          queued.copy(state = ModelState.READY, bytesDone = queued.downloadBytes, filePath = file.absolutePath, quant = null),
          file,
        )
      assertEquals("Q2_0", ready.quant)

      var state by mutableStateOf(ModelsUiState())
      compose.setContent { LomioTheme(themeMode = theme, dynamicColor = false) { ModelsScreen(state, ModelsActions()) } }
      val importedLabel = context.getString(R.string.models_imported_file)
      fun show(library: List<ModelEntity>, starters: List<RecommendedModel>) {
        val next = modelsUiState(library, starters, activeId = null, loadingPath = null, memory = memory, importedLabel = importedLabel)
        compose.runOnIdle { state = next }
        compose.waitForIdle()
      }

      val addLabel = context.getString(R.string.models_add)
      val addButton = hasClickAction() and hasAnyDescendant(hasText(addLabel))
      fun audit(frame: String) = compose.assertFrameIsClean("$language $mode $frame", covering = addButton, ownText = setOf(addLabel))
      fun capture(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/${language}_${name}_$mode.png")

      // The whole list, two starters a page; no record, so every card offers the download.
      catalog.chunked(2).forEachIndexed { page, starters ->
        show(emptyList(), starters)
        starters.forEach { assertStarterCard(context, language, it, added = false) }
        audit("starters ${page + 1}")
        capture("models_starters_${page + 1}")
      }

      // The Bonsai record from queued to ready; its starter card says Added in each state.
      val record = hasClickAction() and hasAnyDescendant(hasText(queued.displayName))
      fun assertRecordQuant(frame: String) {
        compose.onNode(hasAnyAncestor(record) and hasText(bonsai.quant), useUnmergedTree = true)
          .assertWhollyVisible("$frame: ${bonsai.quant} on the record")
      }
      fun assertBonsaiStarterAdded(frame: String) = assertStarterCard(context, language, bonsai, added = true, frame = frame)

      show(listOf(queued), listOf(bonsai))
      assertRecordQuant("queued")
      val queuedText = context.getString(R.string.models_queued)
      compose.onNode(hasAnyAncestor(record) and hasText(queuedText), useUnmergedTree = true).assertWhollyVisible(queuedText)
      assertBonsaiStarterAdded("queued")
      audit("queued")

      show(listOf(downloading), listOf(bonsai))
      assertRecordQuant("downloading")
      val card = state.models.single()
      val progress =
        context.getString(
          R.string.models_progress, (card.progress * 100).toInt(), Format.bytes(downloading.bytesDone), Format.bytes(downloading.downloadBytes),
        )
      compose.onNode(hasAnyAncestor(record) and hasText(progress), useUnmergedTree = true).assertWhollyVisible(progress)
      assertBonsaiStarterAdded("downloading")
      audit("downloading")
      capture("models_downloading")

      show(listOf(ready), listOf(bonsai))
      assertRecordQuant("ready")
      val load = context.getString(R.string.action_load)
      compose.onNode(hasAnyAncestor(record) and hasText(load), useUnmergedTree = true).assertWhollyVisible(load)
      assertBonsaiStarterAdded("ready")
      audit("ready")
      capture("models_ready")
    } finally {
      db.close()
    }
  }

  /** One starter card with its real catalog values, each wholly visible and none of them a control of its own. */
  private fun assertStarterCard(context: Context, language: String, model: RecommendedModel, added: Boolean, frame: String = "starters") {
    val cardAction = hasClickAction() and hasAnyDescendant(hasText(model.title))
    compose.onNode(cardAction, useUnmergedTree = true).assertWhollyVisible("$frame: ${model.title}")
    val withinCard = hasAnyAncestor(cardAction)
    val insideIndependentAction = hasAnyAncestor(hasClickAction() and !hasAnyDescendant(hasText(model.title)))
    compose.onNode(withinCard and hasText(model.note(language)), useUnmergedTree = true).assertWhollyVisible("$frame: note of ${model.title}")
    val tier =
      context.getString(
        when (model.tier) {
          ModelTier.TINY -> R.string.rec_tier_tiny
          ModelTier.SMALL -> R.string.rec_tier_small
          ModelTier.MEDIUM -> R.string.rec_tier_medium
        },
      )
    val labels = listOf(tier, context.getString(R.string.rec_min_ram, model.minRamGb), model.quant, Format.bytes(model.totalBytes))
    labels.forEach { label ->
      compose.onNode(withinCard and hasText(label), useUnmergedTree = true)
        .assertWhollyVisible("$frame: $label of ${model.title}")
        .assert(!hasClickAction() and !insideIndependentAction)
    }
    // Added cards say so in words; the others offer the download.
    val action = context.getString(if (added) R.string.state_added else R.string.action_download)
    compose.onNode(withinCard and hasText(action), useUnmergedTree = true).assertWhollyVisible("$frame: $action of ${model.title}")
    val otherAction = context.getString(if (added) R.string.action_download else R.string.state_added)
    compose.onNode(withinCard and hasText(otherAction), useUnmergedTree = true).assertDoesNotExist()
    if (model.vision) {
      val vision = context.getString(R.string.vision_badge)
      compose.onNode(withinCard and hasText(vision), useUnmergedTree = true).assertWhollyVisible("$frame: $vision of ${model.title}")
    }
  }
}
