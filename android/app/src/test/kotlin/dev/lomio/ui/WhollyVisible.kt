package dev.lomio.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Rounding slack, in px, for a laid-out line against the pixels that show it. Anything beyond is a cut. */
const val LINE_TOLERANCE_PX = 0.5f

/**
 * One laid-out line of a text on screen, in root coordinates. [full] is the line's box (its own
 * top and bottom, the node's width: a cut is a clipped box), [ink] the extent the line's glyphs
 * occupy on both axes (what a control can cover), and [clip] what the node's ancestors and the
 * window leave visible.
 */
class TextLine(val nodeId: Int, val text: String, val full: Rect, val ink: Rect, clip: Rect) {
  /** The part of the line's box that shows (null: none of it). */
  val shown: Rect? = full.intersect(clip).takeUnless { it.isEmpty }

  /** The part of the glyph extent that shows. */
  val shownInk: Rect? = ink.intersect(clip).takeUnless { it.isEmpty }

  /** Not (more than a rounding sliver of) the line shows: it is off screen, which cuts nothing. */
  val hidden: Boolean
    get() = shown == null || shown.height <= LINE_TOLERANCE_PX || shown.width <= LINE_TOLERANCE_PX

  /** Every pixel of the line's box shows, to within rounding. */
  val whole: Boolean
    get() = shown != null && shown.height >= full.height - LINE_TOLERANCE_PX && shown.width >= full.width - LINE_TOLERANCE_PX
}

fun TextLine.describe(): String =
  "\"$text\" box x=${full.left}..${full.right} y=${full.top}..${full.bottom}, glyphs x=${ink.left}..${ink.right}, " +
    (shown?.let { "shown x=${it.left}..${it.right} y=${it.top}..${it.bottom}" } ?: "not shown")

/**
 * What is wrong with this line in a frame, or null. A line must show whole or not at all, and its
 * glyphs must not lie under [cover] (the pinned control's box); a control that only overlaps the
 * node's box but not the glyphs, as beside a centred label, is no problem.
 */
fun TextLine.problem(frame: String, cover: Rect? = null): String? {
  if (!hidden && !whole) return "$frame: a line is cut by an edge: ${describe()}"
  val glyphs = shownInk
  if (cover != null && !hidden && glyphs != null && glyphs.overlaps(cover)) {
    return "$frame: ${describe()} is under the pinned control at x=${cover.left}..${cover.right} y=${cover.top}..${cover.bottom}"
  }
  return null
}

/**
 * The layout the text is drawn with. The semantics action rebuilds a layout of its own, which need
 * not wrap like the drawn one (a wrap-content label drawn on one line, x=690..1036, came back wrapped,
 * its first line ending at x=807), so a leaf text node is laid out again from the same text, style,
 * density and font resolver at the width the node was actually given: the drawn lines, wrapping and alignment.
 * A node that merges its descendants or edits text has a size that is not the text's own, and keeps
 * the semantics layout.
 */
private fun SemanticsNode.drawnLayout(semantics: TextLayoutResult): TextLayoutResult {
  if (config.isMergingSemanticsOfDescendants || config.contains(SemanticsProperties.EditableText)) return semantics
  val input = semantics.layoutInput
  return TextMeasurer(input.fontFamilyResolver, input.density, input.layoutDirection)
    .measure(
      text = input.text,
      style = input.style,
      overflow = input.overflow,
      softWrap = input.softWrap,
      maxLines = input.maxLines,
      placeholders = input.placeholders,
      constraints = Constraints.fixedWidth(size.width),
    )
}

/** The text lines of this node as drawn (see [drawnLayout]), so a cut or an overlap is measured on the text range, not on the element box. */
fun SemanticsNode.textLines(): List<TextLine> {
  val getLayout = config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return emptyList()
  val results = mutableListOf<TextLayoutResult>()
  if (getLayout(results) != true || results.isEmpty()) return emptyList()
  val layout = drawnLayout(results.first())
  val clip = boundsInRoot
  val origin = positionInRoot
  return (0 until layout.lineCount).map { i ->
    val top = origin.y + layout.getLineTop(i)
    val bottom = origin.y + layout.getLineBottom(i)
    TextLine(
      nodeId = id,
      text = layout.layoutInput.text.text.substring(layout.getLineStart(i), layout.getLineEnd(i)).trim(),
      // Horizontally the node's width: a node clipped on a side is a cut whatever the alignment inside it.
      full = Rect(origin.x, top, origin.x + size.width, bottom),
      ink = Rect(origin.x + layout.getLineLeft(i), top, origin.x + layout.getLineRight(i), bottom),
      clip = clip,
    )
  }
}

/**
 * The node is on screen and none of it is cut by a scroll edge or the window. A text is checked
 * line by line on its laid-out text range (no slack beyond sub-pixel rounding); anything else (a card,
 * a button) by its box, 1 dp of rounding allowed.
 */
fun SemanticsNodeInteraction.assertWhollyVisible(what: String): SemanticsNodeInteraction {
  val lines = fetchSemanticsNode().textLines()
  if (lines.isNotEmpty()) {
    lines.forEach { assertTrue("$what is not wholly visible: ${it.describe()}", it.whole) }
    return this
  }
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
 * Audits the frame about to be captured, line by line over every text on screen (see
 * [TextLine.problem]). [covering] is the pinned control (for example a floating button) that must
 * not hide any text; it must resolve to exactly one node, so an audit against a matcher that finds
 * nothing fails instead of passing empty.
 */
fun ComposeContentTestRule.assertFrameIsClean(frame: String, covering: SemanticsMatcher? = null) {
  val cover =
    covering?.let {
      val found = onAllNodes(it, useUnmergedTree = true).fetchSemanticsNodes()
      assertEquals("$frame: the pinned control must match exactly one node", 1, found.size)
      found.single()
    }
  fun SemanticsNode.subtreeIds(): Set<Int> = setOf(id) + children.flatMap { it.subtreeIds() }
  val coverIds = cover?.subtreeIds().orEmpty()
  val lines = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes().flatMap { it.textLines() }
  assertTrue("$frame: no laid-out text on screen at all", lines.isNotEmpty())
  lines.forEach { line ->
    val boxOfCover = cover?.takeIf { line.nodeId !in coverIds }?.boundsInRoot
    line.problem(frame, boxOfCover)?.let { throw AssertionError(it) }
  }
}

/**
 * Every selectable row (a picker card) shows whole or not at all: no row is cut by a scroll edge or
 * the window, so a frame ends between two rows rather than inside one.
 */
fun ComposeContentTestRule.assertRowsWhole(frame: String) {
  val rows = onAllNodes(isSelectable(), useUnmergedTree = true).fetchSemanticsNodes()
  assertTrue("$frame: no selectable row on screen", rows.isNotEmpty())
  rows.forEach { row ->
    val full = Rect(row.positionInRoot.x, row.positionInRoot.y, row.positionInRoot.x + row.size.width, row.positionInRoot.y + row.size.height)
    val shown = full.intersect(row.boundsInRoot).takeUnless { it.isEmpty }
    val hidden = shown == null || shown.height <= LINE_TOLERANCE_PX
    val whole = shown != null && shown.height >= full.height - LINE_TOLERANCE_PX && shown.width >= full.width - LINE_TOLERANCE_PX
    assertTrue("$frame: a row is cut by an edge: row y=${full.top}..${full.bottom}, shown ${shown?.let { "y=${it.top}..${it.bottom}" } ?: "none"}", hidden || whole)
  }
}

/** The one vertical scroll container of a screen. */
val verticalScroll: SemanticsMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
