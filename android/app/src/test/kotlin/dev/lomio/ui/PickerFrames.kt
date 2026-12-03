package dev.lomio.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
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
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

private const val PICKER = "picker"

/** The texts one starter card shows on the picker: title, note and the "size · quant" line. */
private fun RecommendedModel.pickerTexts(language: String) = listOf(title, note(language), "${Format.bytes(totalBytes)} · $quant")

/** The picker's pinned Download button, found by its label; it must resolve to exactly one node. */
fun downloadButton(label: String): SemanticsMatcher = hasClickAction() and hasAnyDescendant(hasText(label))

/**
 * The audit every picker frame passes: no row is cut by anything but the scroll container's own edge,
 * and no line of text is cut or lies under the real Download button (a line excused from its scroll-edge
 * cut is still checked against the button). Returns the rows that edge cuts.
 */
fun ComposeContentTestRule.assertPickerFrameIsClean(frame: String, downloadLabel: String): ScrollCut {
  val scrollCut = assertRowsWhole(frame, scrollAreaBounds())
  assertFrameIsClean(frame, covering = downloadButton(downloadLabel), scrollCut = scrollCut)
  return scrollCut
}

/**
 * The picker's two phone-width frames, both of the real screen as a user sees it: the whole catalog,
 * in the window's own layout (1078x2399 on the audited device; the screen is never given another
 * height, so the heading, the scroll area and the pinned note and buttons sit where they do on the phone).
 *
 * - First frame: the list at its natural top (not scrolled).
 * - Second frame: scrolled to the very end, so the last card is whole at the bottom of the scroll area.
 *
 * At this viewport a card is almost always cut by the scroll area's other edge (the bottom in the first
 * frame, the top in the second): that is scrolling, not a layout fault. The audit excuses exactly that,
 * and only that: a row (and the text lines inside it) that crosses the scroll area's own top or bottom edge
 * and ends at it in full width (see [rowState]). Every other row, and every other text, must be whole or
 * out of view, and a row cut anywhere else (a side, the window, a pinned bar over the area) fails.
 * Each frame passes [assertPickerFrameIsClean] (rows and lines, against the real Download button) before
 * [capture] gets the frame's node and "" for the first frame, "_end" for the second. The whole list at
 * once is the tall overview next to these (the picker "all" captures).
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
  setContent { theme { Box(Modifier.testTag(PICKER).fillMaxSize()) { OnboardingScreen(state, OnboardingActions()) } } }
  waitForIdle()

  fun scroller() = onNode(verticalScroll, useUnmergedTree = true)
  val fullHeight = onNodeWithTag(PICKER).fetchSemanticsNode().size.height
  val scrollArea = scrollAreaBounds()
  assertTrue("$language picker: the scroll area ends inside the window", scrollArea.bottom < fullHeight)
  val models = state.options.map { it.model }
  assertEquals("$language picker: one row per starter", models.size, selectableRows(scrollArea).size)

  val heading = context.getString(R.string.onboarding_pick_title)
  val ram = context.getString(R.string.onboarding_pick_ram, context.getString(R.string.onboarding_ram_gb, state.ramGb))
  val downloadLabel = context.getString(R.string.onboarding_download_size, Format.bytes(models[state.selected].totalBytes))
  val pinned = listOf(context.getString(R.string.onboarding_pick_note), downloadLabel, context.getString(R.string.onboarding_skip))

  fun scrollOffset() = scroller().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value().roundToInt()

  /** Audits and captures the current frame: whole cards (and the heading, when in view) read whole; edge cards cut by the scroll area are excused. */
  fun frame(name: String, headingInView: Boolean, suffix: String) {
    val label = "$language picker $name"
    assertEquals("$label: the layout is the window's own", fullHeight, onNodeWithTag(PICKER).fetchSemanticsNode().size.height)
    val rows = selectableRows(scrollArea)
    assertEquals("$label: one row per starter", models.size, rows.size)
    val scrollCut = assertPickerFrameIsClean(label, downloadLabel)
    assertTrue("$label: at most one card is cut at each edge of the scroll area, found ${scrollCut.rows.size}", scrollCut.rows.size <= 2)
    val whole = rows.indices.filter { rows[it].state == RowState.WHOLE }
    assertTrue("$label: at least two whole cards in view", whole.size >= 2)
    val texts = (if (headingInView) listOf(heading, ram) else emptyList()) + whole.flatMap { models[it].pickerTexts(language) } + pinned
    texts.forEach { onNodeWithText(it).assertWhollyVisible("$label: $it") }
    capture(onNodeWithTag(PICKER), suffix)
  }

  // First frame: the natural top.
  assertEquals("$language picker: not scrolled", 0, scrollOffset())
  assertEquals("$language picker: the first card is whole at the top", RowState.WHOLE, selectableRows(scrollArea).first().state)
  frame("top", headingInView = true, suffix = "")

  // Second frame: scrolled to the very end of the list.
  val range = scroller().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
  val end = range.maxValue().roundToInt()
  assertTrue("$language picker: the catalog is longer than the window (scrolls by $end px)", end > 0)
  scroller().performSemanticsAction(SemanticsActions.ScrollBy) { it.invoke(0f, (end - scrollOffset()).toFloat()) }
  waitForIdle()
  assertEquals("$language picker: scrolled to the end", end, scrollOffset())
  assertEquals("$language picker: the last card is whole at the bottom", RowState.WHOLE, selectableRows(scrollArea).last().state)
  frame("end", headingInView = false, suffix = "_end")
}
