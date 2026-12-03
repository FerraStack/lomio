package dev.lomio.ui.chat

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertTrue

/**
 * Frame checks measured from layout, not looked at: a node's full rectangle (the one it was laid
 * out with, not the part its scroll container or a pinned bar lets through) must be the visible
 * one, and a text node's first and last characters must lie inside it. Element boxes alone miss a
 * line cut by a fraction of a pixel, so text is measured from its own layout.
 */
private const val SLACK = 0.5f

private fun full(node: SemanticsNodeInteraction): Rect {
  val n = node.fetchSemanticsNode()
  val at = n.positionInRoot
  return Rect(at.x, at.y, at.x + n.size.width, at.y + n.size.height)
}

private fun window(compose: ComposeContentTestRule): Rect = compose.onRoot().fetchSemanticsNode().boundsInRoot

private fun Rect.inside(outer: Rect) =
  left >= outer.left - SLACK && top >= outer.top - SLACK && right <= outer.right + SLACK && bottom <= outer.bottom + SLACK

/** [node] is entirely inside the window and not cut by any ancestor's clip. */
internal fun ComposeContentTestRule.assertWhollyVisible(what: String, node: SemanticsNodeInteraction): Rect {
  val whole = full(node)
  val visible = node.fetchSemanticsNode().boundsInRoot
  val win = window(this)
  assertTrue("$what leaves the window: $whole in $win", whole.inside(win))
  assertTrue("$what is cut by a scroll edge or a bar: laid out as $whole, visible only as $visible", whole.inside(visible.inflate(SLACK)))
  return whole
}

/** [assertWhollyVisible], and the text's first and last characters (from its text layout) are inside the visible part. */
internal fun ComposeContentTestRule.assertTextWhollyVisible(what: String, node: SemanticsNodeInteraction) {
  val whole = assertWhollyVisible(what, node)
  val n = node.fetchSemanticsNode()
  val layouts = mutableListOf<TextLayoutResult>()
  n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
  val layout = layouts.firstOrNull() ?: return
  val length = layout.layoutInput.text.length
  if (length == 0) return
  val visible = n.boundsInRoot
  for (i in listOf(0, length - 1)) {
    val box = layout.getBoundingBox(i).translate(whole.left, whole.top)
    assertTrue("$what: character $i of $length is cut ($box, visible $visible)", box.inside(visible.inflate(SLACK)))
  }
  // All lines of the text were laid out inside the node (nothing ellipsized or clipped away below it).
  assertTrue(
    "$what: ${layout.lineCount} lines do not fit in ${n.size.height}px",
    layout.getLineBottom(layout.lineCount - 1) <= n.size.height + SLACK,
  )
}

/** [upper] ends above where [lower] starts: neither covers the other. */
internal fun assertAbove(what: String, upper: Rect, lower: Rect) {
  assertTrue("$what: $upper overlaps $lower", upper.bottom <= lower.top + SLACK)
}

internal fun ComposeContentTestRule.rectOf(node: SemanticsNodeInteraction): Rect = full(node)
