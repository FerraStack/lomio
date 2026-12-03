package dev.lomio.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import dev.lomio.R
import dev.lomio.ui.components.Format
import dev.lomio.ui.models.RecommendedModel
import dev.lomio.ui.onboarding.OnboardingActions
import dev.lomio.ui.onboarding.OnboardingScreen
import dev.lomio.ui.onboarding.OnboardingUiState
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

private const val PICKER = "picker"

/** The texts one starter card shows on the picker: title, note and the "size · quant" line. */
private fun RecommendedModel.pickerTexts(language: String) = listOf(title, note(language), "${Format.bytes(totalBytes)} · $quant")

/**
 * The picker's two phone-width frames, each ending on whole rows: no selectable row, and so no
 * label of one, is cut by a scroll edge or the window.
 *
 * A list that scrolls leaves some row half in view at almost every offset, so the frame's height is
 * chosen with the offset: the screen is composed in a box of a chosen height, and the scroll edges
 * are put in the gaps between two cards (read from the card positions of the full-window layout).
 * The first frame is unscrolled (heading, RAM line, the first cards); the second is scrolled so its
 * first card is fully shown and ends on the last one. Each frame passes [assertRowsWhole] and
 * [assertFrameIsClean] with the pinned note and buttons before [capture] gets the frame's node and
 * "" for the first frame, "_end" for the second.
 *
 * @param theme wraps the screen in the test's theme, locale and layout direction
 */
fun ComposeContentTestRule.capturePickerPhoneFrames(
  context: Context,
  language: String,
  state: OnboardingUiState,
  theme: @Composable (@Composable () -> Unit) -> Unit,
  capture: (SemanticsNodeInteraction, String) -> Unit,
) {
  var heightPx by mutableIntStateOf(0)
  fun setHeight(px: Int) {
    runOnIdle { heightPx = px }
    waitForIdle()
  }
  setContent {
    theme {
      val density = LocalDensity.current
      val size = if (heightPx > 0) Modifier.height(with(density) { heightPx.toDp() }) else Modifier.fillMaxHeight()
      Box(Modifier.testTag(PICKER).fillMaxWidth().then(size)) { OnboardingScreen(state, OnboardingActions()) }
    }
  }
  waitForIdle()

  // The full-window layout: the viewport, what is pinned below it, and where each card sits.
  val fullHeight = onNodeWithTag(PICKER).fetchSemanticsNode().size.height
  val scroll = onNode(verticalScroll, useUnmergedTree = true).fetchSemanticsNode()
  val viewTop = scroll.boundsInRoot.top
  val pinnedBelow = fullHeight - scroll.boundsInRoot.bottom
  val rows =
    onAllNodes(isSelectable(), useUnmergedTree = true).fetchSemanticsNodes()
      .map { Rect(it.positionInRoot.x, it.positionInRoot.y, it.positionInRoot.x + it.size.width, it.positionInRoot.y + it.size.height) }
      .sortedBy { it.top }
  val models = state.options.map { it.model }
  assertEquals("$language picker: one row per starter", models.size, rows.size)
  fun gapAfter(i: Int) = (rows[i].bottom + rows[i + 1].top) / 2
  fun gapBefore(i: Int) = gapAfter(i - 1)

  val heading = context.getString(R.string.onboarding_pick_title)
  val ram = context.getString(R.string.onboarding_pick_ram, context.getString(R.string.onboarding_ram_gb, state.ramGb))
  val pinned =
    listOf(
      context.getString(R.string.onboarding_pick_note),
      context.getString(R.string.onboarding_download_size, Format.bytes(models[state.selected].totalBytes)),
      context.getString(R.string.onboarding_skip),
    )

  fun frame(name: String, shownCards: IntRange, extraTexts: List<String>) {
    val label = "$language picker $name"
    (extraTexts + shownCards.flatMap { models[it].pickerTexts(language) } + pinned).forEach { onNodeWithText(it).assertWhollyVisible("$label: $it") }
    assertRowsWhole(label)
    assertFrameIsClean(label)
  }

  // First frame, unscrolled: the viewport ends in the gap after the last card that fits the window.
  val lastTop = (2 until rows.size - 1).lastOrNull { ceil(gapAfter(it) + pinnedBelow) <= fullHeight }
  assertTrue("$language picker: at least three cards fit the window above the pinned note", lastTop != null)
  setHeight(ceil(gapAfter(lastTop!!) + pinnedBelow).toInt())
  frame("top", 0..lastTop, listOf(heading, ram))
  capture(onNodeWithTag(PICKER), "")

  // Second frame: the top edge in the gap before the first card that lets the frame run to the last card.
  fun endHeight(first: Int) = ceil(rows.last().bottom + 20f - (gapBefore(first) - viewTop) + pinnedBelow).toInt()
  val first = (1 until rows.size - 1).first { endHeight(it) <= fullHeight }
  assertTrue("$language picker: the end frame starts at or before the card after the first frame's last", first <= lastTop + 1)
  val offset = (gapBefore(first) - viewTop).roundToInt()
  setHeight(endHeight(first))
  onNode(verticalScroll, useUnmergedTree = true).performSemanticsAction(SemanticsActions.ScrollBy) { it.invoke(0f, offset.toFloat()) }
  waitForIdle()
  val reached = onNode(verticalScroll, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value().roundToInt()
  assertEquals("$language picker: scrolled to the chosen offset", offset, reached)
  frame("end", first until rows.size, emptyList())
  capture(onNodeWithTag(PICKER), "_end")
}
