package dev.lomio.ui.onboarding

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import dev.lomio.data.db.ModelEntity
import dev.lomio.data.db.ModelSource
import dev.lomio.data.db.ModelState
import dev.lomio.data.settings.ThemeMode
import dev.lomio.domain.Fit
import dev.lomio.ui.components.Format
import dev.lomio.ui.models.RECOMMENDED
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
class OnboardingFlowTest {
  @get:Rule val compose = createComposeRule()

  @Test
  @Config(qualifiers = "+en-rUS")
  fun welcomeCanOpenTheAppWithoutChoosingOrDownloadingAModel() {
    var skipped = 0
    compose.setContent {
      LomioTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
        OnboardingScreen(
          OnboardingUiState(),
          OnboardingActions(
            onNext = { error("Unexpected model selection") },
            onDownload = { error("Unexpected download") },
            onSkip = { skipped++ },
          ),
        )
      }
    }
    compose.onNodeWithText("Explore without downloading").performClick()
    assertEquals(1, skipped)
  }

  @Test
  @Config(qualifiers = "+en-rUS")
  fun downloadProgressIncludesThePartlyDownloadedProjector() {
    val model = RECOMMENDED.single { it.title == "Qwen3.5 2B" }
    val projector = requireNotNull(model.projector)
    val row = ModelEntity(
      id = "starter",
      source = ModelSource.HF,
      displayName = model.title,
      sizeBytes = model.sizeBytes,
      state = ModelState.DOWNLOADING,
      bytesDone = 1_800_000_000,
      createdAt = 0,
      mmprojFile = projector.file,
      mmprojSize = projector.sizeBytes,
    )
    val download = row.toStarterDownload() as StarterDownload.Running
    assertTrue(row.bytesDone in (row.sizeBytes + 1) until model.totalBytes)
    assertEquals(1_949_063_104L, download.total)
    assertEquals(1_800_000_000L, download.bytesDone)
    assertEquals(row.sizeBytes, (row.copy(mmprojSize = null).toStarterDownload() as StarterDownload.Running).total)
    assertEquals(StarterDownload.Ready, row.copy(state = ModelState.READY).toStarterDownload())
    assertEquals(
      StarterDownload.Failed("paused by error"),
      row.copy(state = ModelState.ERROR, errorMessage = "paused by error").toStarterDownload(),
    )
    compose.setContent {
      LomioTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
        OnboardingScreen(
          OnboardingUiState(step = OnboardingStep.DOWNLOAD, download = download),
          OnboardingActions(),
        )
      }
    }
    compose.onNodeWithText("92%").assertExists()
    compose.onNodeWithText(
      "${Format.bytes(1_800_000_000)} of ${Format.bytes(1_949_063_104)}.",
      substring = true,
    ).assertExists()
  }

  @Test
  @Config(qualifiers = "+en-rUS")
  fun theRecommendedTagSkipsAModelThatOptedOut() {
    // The opted-out model is the largest that fits, so size alone would tag it.
    val small = RECOMMENDED.single { it.title == "Qwen3.5 2B" }
    val optedOut = RECOMMENDED.single { it.title == "Domyn Edge 4B" }
    assertTrue(optedOut.totalBytes > small.totalBytes)
    val options = listOf(small, optedOut).map { StarterOption(it, Fit.FITS) }
    compose.setContent {
      LomioTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
        OnboardingScreen(OnboardingUiState(step = OnboardingStep.PICK, ramGb = 6, options = options, selected = 0), OnboardingActions())
      }
    }
    compose.onNode(hasText("Recommended") and hasAnyAncestor(isSelectable() and hasAnyDescendant(hasText(small.title))), useUnmergedTree = true)
      .assertExists()
    compose.onNode(hasText("Recommended") and hasAnyAncestor(isSelectable() and hasAnyDescendant(hasText(optedOut.title))), useUnmergedTree = true)
      .assertDoesNotExist()
  }

  @Test
  fun welcomeToPickToDownload() {
    var state by mutableStateOf(
      OnboardingUiState(ramGb = 8, options = RECOMMENDED.map { StarterOption(it, Fit.FITS) }, selected = 3)
    )
    var downloaded = false
    compose.setContent {
      CompositionLocalProvider(LocalInspectionMode provides true) {
        LomioTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
          OnboardingScreen(
            state,
            OnboardingActions(
              onNext = { state = state.copy(step = OnboardingStep.PICK) },
              onSelect = { state = state.copy(selected = it) },
              onDownload = { downloaded = true },
            ),
          )
        }
      }
    }
    compose.onNodeWithText("Get started").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Your phone has 8 GB of memory", substring = true).assertExists()
    compose.onNodeWithText(RECOMMENDED[1].title).performClick()
    assertEquals(1, state.selected)
    compose.onNodeWithText("Download · ", substring = true).performClick()
    assertTrue(downloaded)
  }
}
