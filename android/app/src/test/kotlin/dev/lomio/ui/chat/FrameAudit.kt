package dev.lomio.ui.chat

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.SemanticsNodeInteraction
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
