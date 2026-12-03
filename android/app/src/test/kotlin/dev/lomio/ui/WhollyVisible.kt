package dev.lomio.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * The node is on screen and none of it is cut by a scroll edge or the window: the clipped bounds
 * match the unclipped ones (1 dp of rounding allowed). `assertIsDisplayed` alone passes a half-cut row.
 */
fun SemanticsNodeInteraction.assertWhollyVisible(what: String): SemanticsNodeInteraction {
  assertIsDisplayed()
  val clipped = getBoundsInRoot()
  val full = getUnclippedBoundsInRoot()
  val tolerance = 1.dp
  assertTrue(
    "$what is cut: visible ${clipped.left}..${clipped.right} x ${clipped.top}..${clipped.bottom}, " +
      "full ${full.left}..${full.right} x ${full.top}..${full.bottom}",
    clipped.bottom - clipped.top >= full.bottom - full.top - tolerance &&
      clipped.right - clipped.left >= full.right - full.left - tolerance,
  )
  return this
}

/**
 * Audits the frame about to be captured, text range by text range (element boxes alone miss a
 * fractional cut): every text that shows at all must show whole, and none may sit under a pinned
 * control. A text with less than a tenth of its height in view counts as off screen (the edge of a
 * card peeking in, with no glyph row to read).
 *
 * @param covering the pinned control (for example a floating button) that must not hide any text
 * @param ownText texts that belong to [covering] itself
 */
fun ComposeContentTestRule.assertFrameIsClean(frame: String, covering: SemanticsMatcher? = null, ownText: Set<String> = emptySet()) {
  val covers =
    covering?.let { onAllNodes(it, useUnmergedTree = true).fetchSemanticsNodes().map { n -> n.boundsInRoot } }.orEmpty()
  val texts = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
  assertTrue("$frame: no text on screen at all", texts.isNotEmpty())
  texts.forEach { node ->
    val text = node.config[SemanticsProperties.Text].joinToString("") { it.text }
    val shown = node.boundsInRoot
    val full = Rect(node.positionInRoot, Size(node.size.width.toFloat(), node.size.height.toFloat()))
    if (full.height <= 0f || shown.height < full.height * 0.1f || shown.width <= 0f) return@forEach
    assertTrue(
      "$frame: \"$text\" is cut: ${shown.width}x${shown.height} px of ${full.width}x${full.height} visible at y=${shown.top}",
      shown.height >= full.height - 1.5f && shown.width >= full.width - 1.5f,
    )
    if (text !in ownText) {
      covers.forEach { cover ->
        assertFalse("$frame: \"$text\" (y=${shown.top}..${shown.bottom}) is under a pinned control at y=${cover.top}..${cover.bottom}", shown.overlaps(cover))
      }
    }
  }
}
