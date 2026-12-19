package dev.lomio.ui.chat

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import org.junit.Assert.assertTrue

/**
 * Layout checks that go with the repository's frame audit ([dev.lomio.ui.assertWhollyVisible] and
 * [dev.lomio.ui.assertFrameIsClean], which measure text from its laid-out lines): where a control
 * sits relative to another, from the layout rectangles rather than from how the frame looks.
 */

/** A node's full rectangle in the window, the one it was laid out with (not what an ancestor lets through). */
internal fun rectOf(node: SemanticsNodeInteraction): Rect {
  val n = node.fetchSemanticsNode()
  val at = n.positionInRoot
  return Rect(at.x, at.y, at.x + n.size.width, at.y + n.size.height)
}

/** [upper] ends above where [lower] starts: neither covers the other. */
internal fun assertAbove(what: String, upper: Rect, lower: Rect) {
  assertTrue("$what: $upper overlaps $lower", upper.bottom <= lower.top + 0.5f)
}

/**
 * A box that scrolls its own content (the message field: its text runs past the visible lines and
 * scrolls) is whole when the box is: inside the window and not cut by an ancestor. Its text is
 * not audited line by line, since the lines beyond the box are the scrolled-away part, not a cut.
 */
internal fun ComposeContentTestRule.assertBoxWhollyVisible(what: String, node: SemanticsNodeInteraction) {
  node.assertIsDisplayed()
  val box = rectOf(node)
  val window = onRoot().fetchSemanticsNode().boundsInRoot
  assertTrue("$what leaves the window: $box in $window", box.left >= window.left - 0.5f && box.top >= window.top - 0.5f && box.right <= window.right + 0.5f && box.bottom <= window.bottom + 0.5f)
  val shown = node.fetchSemanticsNode().boundsInRoot
  assertTrue("$what is cut by an ancestor: laid out as $box, visible only as $shown", shown.height >= box.height - 0.5f && shown.width >= box.width - 0.5f)
}
