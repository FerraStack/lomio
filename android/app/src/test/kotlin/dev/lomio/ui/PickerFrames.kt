package dev.lomio.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import dev.lomio.R
import dev.lomio.ui.components.Format
import dev.lomio.ui.models.RecommendedModel
import dev.lomio.ui.onboarding.OnboardingActions
import dev.lomio.ui.onboarding.OnboardingScreen
import dev.lomio.ui.onboarding.OnboardingUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

private const val PICKER = "picker"

/** The texts one starter card shows on the picker: title, note and the "size · quant" line. */
private fun RecommendedModel.pickerTexts(language: String) = listOf(title, note(language), "${Format.bytes(totalBytes)} · $quant")

/**
 * The picker's two phone-width frames, both in the window's own layout (the normal viewport: the
 * screen is never given another height, so the heading, the scroll area and the pinned note and
 * buttons sit where they do on the phone), each showing only whole rows.
 *
 * A list that scrolls cuts some card at a scroll edge at almost every offset, and at this viewport
 * no offset leaves both edges between two cards (the scroll area is about 1900 px, the cards are 280
 * to 340 px with a 27 px gap, so five cards fall short of it and six overshoot). So each frame is a
 * window of the real catalog taken from the full-window card positions: the first frame holds the
 * cards that fit whole under the heading and the RAM line, the second the last cards that do. The
 * whole list at once is the tall overview next to these (see the picker "all" captures). Each frame
 * passes [assertRowsWhole] and [assertFrameIsClean] with the pinned note and buttons before
 * [capture] gets the frame's node and "" for the first frame, "_end" for the second (no second frame
 * when the whole catalog fits the window).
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
  var shown by mutableStateOf(state)
  setContent { theme { Box(Modifier.testTag(PICKER).fillMaxSize()) { OnboardingScreen(shown, OnboardingActions()) } } }
  waitForIdle()

  // The full-window layout: where the scroll area ends and where each card sits.
  val fullHeight = onNodeWithTag(PICKER).fetchSemanticsNode().size.height
  val viewBottom = onNode(verticalScroll, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.bottom
  val rows =
    onAllNodes(isSelectable(), useUnmergedTree = true).fetchSemanticsNodes()
      .map { Rect(it.positionInRoot.x, it.positionInRoot.y, it.positionInRoot.x + it.size.width, it.positionInRoot.y + it.size.height) }
      .sortedBy { it.top }
  val count = state.options.size
  assertEquals("$language picker: one row per starter", count, rows.size)
  assertTrue("$language picker: the scroll area ends inside the window", viewBottom < fullHeight)

  val heading = context.getString(R.string.onboarding_pick_title)
  val ram = context.getString(R.string.onboarding_pick_ram, context.getString(R.string.onboarding_ram_gb, state.ramGb))

  /** The window of cards [from] until [to] of the catalog, as the screen shows them in this layout. */
  fun frame(name: String, from: Int, to: Int, suffix: String) {
    val window = state.options.subList(from, to)
    val selected = if (state.selected in from until to) state.selected - from else 0
    runOnIdle { shown = state.copy(options = window, selected = selected) }
    waitForIdle()
    val label = "$language picker $name"
    assertEquals("$label: the layout is the window's own", fullHeight, onNodeWithTag(PICKER).fetchSemanticsNode().size.height)
    val pinned =
      listOf(
        context.getString(R.string.onboarding_pick_note),
        context.getString(R.string.onboarding_download_size, Format.bytes(window[selected].model.totalBytes)),
        context.getString(R.string.onboarding_skip),
      )
    val texts = listOf(heading, ram) + window.flatMap { it.model.pickerTexts(language) } + pinned
    texts.forEach { onNodeWithText(it).assertWhollyVisible("$label: $it") }
    assertEquals("$label: one row per card of the window", window.size, onAllNodes(isSelectable(), useUnmergedTree = true).fetchSemanticsNodes().size)
    assertRowsWhole(label)
    assertFrameIsClean(label)
    capture(onNodeWithTag(PICKER), suffix)
  }

  // First frame: every card that ends inside the scroll area, so the area's bottom edge is not inside a card.
  val first = rows.takeWhile { it.bottom <= viewBottom + LINE_TOLERANCE_PX }.size
  assertTrue("$language picker: at least two cards fit the window under the heading", first >= 2)
  frame("top", 0, first, "")

  // Second frame: the last cards that fit whole once the cards before them are left out (the heading stays).
  val last = (0 until count).first { rows.last().bottom - (rows[it].top - rows[0].top) <= viewBottom + LINE_TOLERANCE_PX }
  if (last > 0) frame("end", last, count, "_end")
}
