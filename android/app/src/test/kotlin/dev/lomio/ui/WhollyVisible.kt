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
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/** Rounding slack for a laid-out line against the pixels that show it. Anything beyond is a cut. */
private const val LINE_TOLERANCE_PX = 0.5f

/**
 * One laid-out line of a text on screen, in root coordinates: [full] is where the line is laid
 * out, [shown] the part of it that is not clipped by an ancestor or the window (null: none).
 */
class TextLine(val node: SemanticsNode, val text: String, val full: Rect, val shown: Rect?) {
  /** Not a pixel of it shows: the line is off screen, which cuts nothing. */
  val hidden: Boolean
    get() = shown == null

  /** Every pixel of the line's box shows. */
  val whole: Boolean
    get() = shown != null && shown.height >= full.height - LINE_TOLERANCE_PX && shown.width >= full.width - LINE_TOLERANCE_PX
}

/** The text lines of this node from its [TextLayoutResult], so a cut is measured on the text range, not on the element box. */
fun SemanticsNode.textLines(): List<TextLine> {
  val getLayout = config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return emptyList()
  val results = mutableListOf<TextLayoutResult>()
  if (getLayout(results) != true || results.isEmpty()) return emptyList()
  val layout = results.first()
  val clip = boundsInRoot
  val origin = positionInRoot
  return (0 until layout.lineCount).map { i ->
    // Vertically the line's own box; horizontally the node's width (a centered line sits inside it,
    // and a node clipped on a side shows as a cut either way).
    val full = Rect(origin.x, origin.y + layout.getLineTop(i), origin.x + size.width, origin.y + layout.getLineBottom(i))
    val visible = full.intersect(clip)
    TextLine(
      node = this,
      text = layout.layoutInput.text.text.substring(layout.getLineStart(i), layout.getLineEnd(i)).trim(),
      full = full,
      shown = if (visible.isEmpty) null else visible,
    )
  }
}

fun TextLine.describe(): String =
  "\"$text\" laid out at x=${full.left}..${full.right} y=${full.top}..${full.bottom}, " +
    (shown?.let { "shown x=${it.left}..${it.right} y=${it.top}..${it.bottom}" } ?: "not shown")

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
 * Audits the frame about to be captured, line by line over every text on screen: a line shows
 * whole or not at all (a line half in view is a cut), and none shows under [covering], the pinned
 * control (for example a floating button) that must not hide any text. [covering] must resolve to
 * exactly one node, so an audit against a matcher that finds nothing fails instead of passing empty.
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
    assertTrue("$frame: a line is cut by an edge: ${line.describe()}", line.hidden || line.whole)
    val shown = line.shown ?: return@forEach
    if (cover != null && line.node.id !in coverIds) {
      assertFalse("$frame: ${line.describe()} is under the pinned control at y=${cover.boundsInRoot.top}..${cover.boundsInRoot.bottom}", shown.overlaps(cover.boundsInRoot))
    }
  }
}

/** The one vertical scroll container of a screen. */
val verticalScroll: SemanticsMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

/**
 * Scrolls [scroll] to an offset at which no text line inside it is half in view and every text in
 * [mustShow] shows whole, so the frame that follows passes [assertFrameIsClean]. Takes the lowest such
 * offset, or the highest with [preferEnd]. Fails when there is none: the layout then leaves no clean frame.
 */
fun ComposeContentTestRule.scrollToCleanFrame(frame: String, scroll: SemanticsMatcher, mustShow: List<String>, preferEnd: Boolean) {
  val container = onNode(scroll, useUnmergedTree = true).fetchSemanticsNode()
  val range = container.config[SemanticsProperties.VerticalScrollAxisRange]
  val current = range.value().toInt()
  val max = range.maxValue().toInt()
  val view = container.boundsInRoot
  val texts =
    onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) and hasAnyAncestor(scroll), useUnmergedTree = true)
      .fetchSemanticsNodes()
      .map { node -> node.config[SemanticsProperties.Text].joinToString("") { it.text } to node.textLines() }
  val missing = mustShow.filter { wanted -> texts.none { (text, lines) -> text == wanted && lines.isNotEmpty() } }
  assertTrue("$frame: no laid-out text for $missing", missing.isEmpty())

  fun clean(offset: Int): Boolean {
    val shift = (offset - current).toFloat()
    fun inView(line: TextLine) = line.full.top - shift >= view.top - LINE_TOLERANCE_PX && line.full.bottom - shift <= view.bottom + LINE_TOLERANCE_PX
    fun outOfView(line: TextLine) = line.full.bottom - shift <= view.top + LINE_TOLERANCE_PX || line.full.top - shift >= view.bottom - LINE_TOLERANCE_PX
    return texts.all { (text, lines) ->
      lines.all { inView(it) || (text !in mustShow && outOfView(it)) }
    }
  }
  val offsets = (0..max).filter(::clean)
  assertTrue("$frame: no scroll offset in 0..$max leaves every line whole or out of view with $mustShow in view", offsets.isNotEmpty())
  val target = if (preferEnd) offsets.last() else offsets.first()
  onNode(scroll, useUnmergedTree = true).performSemanticsAction(SemanticsActions.ScrollBy) { it.invoke(0f, (target - current).toFloat()) }
  waitForIdle()
  val reached = onNode(scroll, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value().toInt()
  assertEquals("$frame: scrolled to the chosen offset", target, reached)
}
