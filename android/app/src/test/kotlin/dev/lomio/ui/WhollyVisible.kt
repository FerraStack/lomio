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

/**
 * The line shows in full width and down to (or from) exactly the area's top or bottom edge: what it
 * lacks is what that edge takes of its box, nothing a side or an ancestor above the edge takes too.
 */
fun TextLine.cutOnlyBy(area: Rect): Boolean {
  val shown = shown ?: return false
  val expectedTop = maxOf(full.top, area.top)
  val expectedBottom = minOf(full.bottom, area.bottom)
  return shown.width >= full.width - LINE_TOLERANCE_PX && shown.top <= expectedTop + LINE_TOLERANCE_PX && shown.bottom >= expectedBottom - LINE_TOLERANCE_PX
}

fun TextLine.describe(): String =
  "\"$text\" box x=${full.left}..${full.right} y=${full.top}..${full.bottom}, glyphs x=${ink.left}..${ink.right}, " +
    (shown?.let { "shown x=${it.left}..${it.right} y=${it.top}..${it.bottom}" } ?: "not shown")

/**
 * What is wrong with this line in a frame, or null. A line must show whole or not at all, and its
 * glyphs must not lie under [cover] (the pinned control's box); a control that only overlaps the
 * node's box but not the glyphs, as beside a centred label, is no problem. [scrollArea] is the
 * scroll container's layout bounds, set for a line inside a row that the area's own edge cuts (see
 * [rowState]): that is scrolling, not a layout fault, so exactly the part of the line's cut that the
 * edge explains is excused (see [cutOnlyBy]); any other cut, and the overlap with [cover], still fail.
 */
fun TextLine.problem(frame: String, cover: Rect? = null, scrollArea: Rect? = null): String? {
  if (!hidden && !whole && !(scrollArea != null && cutOnlyBy(scrollArea))) return "$frame: a line is cut by an edge: ${describe()}"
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
internal fun SemanticsNode.drawnLayout(semantics: TextLayoutResult): TextLayoutResult {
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
fun ComposeContentTestRule.assertFrameIsClean(frame: String, covering: SemanticsMatcher? = null, scrollCut: ScrollCut? = null) {
  val cover =
    covering?.let {
      val found = onAllNodes(it, useUnmergedTree = true).fetchSemanticsNodes()
      assertEquals("$frame: the pinned control must match exactly one node", 1, found.size)
      found.single()
    }
  val coverIds = cover?.subtreeIds().orEmpty()
  val lines = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes().flatMap { it.textLines() }
  assertTrue("$frame: no laid-out text on screen at all", lines.isNotEmpty())
  lines.forEach { line ->
    val boxOfCover = cover?.takeIf { line.nodeId !in coverIds }?.boundsInRoot
    // Only a line that belongs to a row the scroll area's edge cuts (by node, not by where it sits) is excused, and only from that edge's cut.
    val inScrollCutRow = scrollCut?.rows?.any { line.nodeId in it.nodeIds } == true
    line.problem(frame, boxOfCover, scrollArea = scrollCut?.area.takeIf { inScrollCutRow })?.let { throw AssertionError(it) }
  }
}

private fun SemanticsNode.subtreeIds(): Set<Int> = setOf(id) + children.flatMap { it.subtreeIds() }

/** A selectable row (a picker card) on screen: its layout box, its [RowState], and the ids of its node and everything inside it. */
class SelectableRow(val full: Rect, val state: RowState, val nodeIds: Set<Int>)

/** The rows that the scroll container's own edge cuts, with that container's layout bounds in the window. */
class ScrollCut(val area: Rect, val rows: List<SelectableRow>)

/** Where a row stands in a frame (see [rowState]). */
enum class RowState { WHOLE, HIDDEN, CUT_BY_SCROLL_AREA, CUT }

/**
 * A row's state: [full] is its layout box, [visible] what its ancestors and the window leave of it,
 * [scrollArea] the scrolling container's own layout bounds, not its clipped bounds (an ancestor that
 * cuts above the container's edge must not move the edge; null: nothing scrolls, any cut is a fault).
 * CUT_BY_SCROLL_AREA is only a row that crosses the area's top or bottom edge, whose shown part ends
 * exactly at that edge, in full width: a card scrolled half out of view. A row cut anywhere else (a
 * side, the window, a pinned bar over the area) is CUT, a layout fault.
 */
fun rowState(full: Rect, visible: Rect, scrollArea: Rect?): RowState {
  val shown = full.intersect(visible).takeUnless { it.isEmpty }
  if (shown == null || shown.height <= LINE_TOLERANCE_PX) return RowState.HIDDEN
  val wide = shown.width >= full.width - LINE_TOLERANCE_PX
  if (wide && shown.height >= full.height - LINE_TOLERANCE_PX) return RowState.WHOLE
  if (scrollArea != null && wide) {
    val atBottom = full.bottom > scrollArea.bottom + LINE_TOLERANCE_PX && kotlin.math.abs(shown.bottom - scrollArea.bottom) <= LINE_TOLERANCE_PX && shown.top <= full.top + LINE_TOLERANCE_PX
    val atTop = full.top < scrollArea.top - LINE_TOLERANCE_PX && kotlin.math.abs(shown.top - scrollArea.top) <= LINE_TOLERANCE_PX && shown.bottom >= full.bottom - LINE_TOLERANCE_PX
    if (atBottom || atTop) return RowState.CUT_BY_SCROLL_AREA
  }
  return RowState.CUT
}

/** The layout box of every selectable row (a picker card) on screen, top to bottom, with its [RowState] in [scrollArea]. */
fun ComposeContentTestRule.selectableRows(scrollArea: Rect? = null): List<SelectableRow> =
  onAllNodes(isSelectable(), useUnmergedTree = true).fetchSemanticsNodes()
    .map { row ->
      val full = Rect(row.positionInRoot.x, row.positionInRoot.y, row.positionInRoot.x + row.size.width, row.positionInRoot.y + row.size.height)
      SelectableRow(full, rowState(full, row.boundsInRoot, scrollArea), row.subtreeIds())
    }
    .sortedBy { it.full.top }

/**
 * The one scroll container's own layout bounds in the window. Not its semantics bounds, which an
 * ancestor that clips above the container's edge would pull up to its own edge, and with it the edge
 * that excuses a cut row.
 */
fun ComposeContentTestRule.scrollAreaBounds(): Rect {
  val node = onNode(verticalScroll, useUnmergedTree = true).fetchSemanticsNode()
  return Rect(node.positionInRoot.x, node.positionInRoot.y, node.positionInRoot.x + node.size.width, node.positionInRoot.y + node.size.height)
}

/**
 * Every selectable row shows whole or not at all, except that a row that [scrollArea]'s own top or
 * bottom edge cuts is allowed (scrolling): the rows it returns, so the frame audit can excuse the
 * text lines that belong to them. A row cut by anything else fails.
 */
fun ComposeContentTestRule.assertRowsWhole(frame: String, scrollArea: Rect): ScrollCut {
  val rows = selectableRows(scrollArea)
  assertTrue("$frame: no selectable row on screen", rows.isNotEmpty())
  rows.filter { it.state == RowState.CUT }.forEach {
    throw AssertionError("$frame: a row is cut by something other than the scroll area: row y=${it.full.top}..${it.full.bottom}, scroll area y=${scrollArea.top}..${scrollArea.bottom}")
  }
  return ScrollCut(scrollArea, rows.filter { it.state == RowState.CUT_BY_SCROLL_AREA })
}

/** The one vertical scroll container of a screen. */
val verticalScroll: SemanticsMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
