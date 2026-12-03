package dev.lomio.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The frame audit has to fail on what it exists to catch. Each case renders a frame with one
 * defect and asserts that [assertFrameIsClean] rejects it, next to the clean frame it accepts; the
 * measurement itself ([TextLine]) is checked on exact numbers, because a device lays text out in
 * whole pixels and cannot produce a 0.75 px cut.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class FrameAuditTest {
  @get:Rule val compose = createComposeRule()

  private var clipPx by mutableIntStateOf(10_000)

  /** Three lines of text in a box [clipPx] tall: the box cuts whatever is taller. */
  private fun threeLinesInABox() {
    compose.setContent {
      Box(Modifier.height(with(compose.density) { clipPx.toDp() })) { Text("first\nsecond\nthird", style = ROW) }
    }
    compose.waitForIdle()
  }

  private fun lines(): List<TextLine> =
    compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes().flatMap { it.textLines() }

  private fun clipTo(px: Float) {
    compose.runOnIdle { clipPx = px.toInt() }
    compose.waitForIdle()
  }

  private companion object {
    /** Lines of exactly 24 sp, 63 px at this density: a clip edge can sit exactly between two lines. */
    val ROW = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))
  }

  /** The message of the AssertionError [block] throws; fails, with [details], when it does not throw one. */
  private fun failure(details: () -> String = { "" }, block: () -> Unit): String {
    try {
      block()
    } catch (e: AssertionError) {
      return e.message.orEmpty()
    }
    throw AssertionError("expected the audit to fail, but it passed. ${details()}")
  }

  private fun geometry(): String {
    val cover = compose.onAllNodes(addButton, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
    return "lines: ${lines().joinToString("; ") { it.describe() }}; button: $cover"
  }

  @Test
  fun anUnclippedFramePasses() {
    threeLinesInABox()
    assertEquals(listOf("first", "second", "third"), lines().map { it.text })
    compose.assertFrameIsClean("unclipped")
  }

  @Test
  fun aLineHalfInViewFails() {
    threeLinesInABox()
    val second = lines()[1].full
    clipTo((second.top + second.bottom) / 2)
    assertTrue(lines()[1].shown != null && !lines()[1].whole)
    assertTrue(failure { compose.assertFrameIsClean("half cut") }.contains("cut by an edge"))
  }

  @Test
  fun aFewPixelsCutOffALineFail() {
    threeLinesInABox()
    val second = lines()[1].full
    clipTo(second.bottom - 2f)
    assertTrue(failure { compose.assertFrameIsClean("2 px cut") }.contains("cut by an edge"))
  }

  @Test
  fun anEdgeBetweenTwoLinesPasses() {
    threeLinesInABox()
    clipTo(lines()[1].full.bottom)
    assertEquals(listOf(false, false, true), lines().map { it.hidden })
    compose.assertFrameIsClean("edge between lines")
  }

  // --- the measurement on exact numbers: a device cannot lay out a fractional cut, so build one ---

  private val screen = Rect(0f, 0f, 1078f, 2399f)

  /** A line whose box is y=100..163.4 and as wide as its node, clipped at [clipBottom]. */
  private fun lineClippedAt(clipBottom: Float) =
    TextLine(1, "line", Rect(64f, 100f, 1014f, 163.4f), Rect(64f, 100f, 300f, 163.4f), Rect(0f, 0f, 1078f, clipBottom))

  @Test
  fun aFractionalCutAboveTheToleranceFails() {
    // 0.75 px of the line is cut: above 0.5 px, below 1.5 px, so it separates the two tolerances.
    val line = lineClippedAt(163.4f - 0.75f)
    assertTrue(!line.hidden && !line.whole)
    assertTrue(line.problem("frame")!!.contains("cut by an edge"))
  }

  @Test
  fun aCutWithinTheRoundingToleranceAndASliverPass() {
    assertNull(lineClippedAt(163.4f - 0.4f).problem("rounding"))
    // The next line's top 0.3 px in view: nothing to read, so the frame may end here.
    val sliver = lineClippedAt(100.3f)
    assertTrue(sliver.hidden)
    assertNull(sliver.problem("sliver"))
  }

  @Test
  fun aLineJustOverTheToleranceInViewCountsAsCut() {
    val line = lineClippedAt(100.8f)
    assertTrue(!line.hidden)
    assertNotNull(line.problem("0.8 px of a line in view"))
  }

  // --- rows cut by the scroll area: scrolling is excused, nothing else is ---

  /** A scroll area at y=90..1900 in the window; a card is x=64..1014 wide. */
  private val area = Rect(0f, 90f, 1078f, 1900f)

  private fun card(top: Float, bottom: Float) = Rect(64f, top, 1014f, bottom)

  @Test
  fun aCardScrolledHalfOutAtTheAreasBottomOrTopIsExcused() {
    // Bottom: the card runs on past y=1900 and is shown down to it. Top: it starts above y=90 and is shown from it.
    assertEquals(RowState.CUT_BY_SCROLL_AREA, rowState(card(1700f, 2000f), Rect(0f, 90f, 1078f, 1900f), area))
    assertEquals(RowState.CUT_BY_SCROLL_AREA, rowState(card(-60f, 300f), Rect(0f, 90f, 1078f, 1900f), area))
    assertEquals(RowState.WHOLE, rowState(card(400f, 700f), Rect(0f, 90f, 1078f, 1900f), area))
    assertEquals(RowState.HIDDEN, rowState(card(2000f, 2300f), Rect(0f, 90f, 1078f, 1900f), area))
  }

  @Test
  fun aCardCutAnywhereElseIsAFault() {
    // Cut by something below the area's edge (a bar over the area): it ends at y=1800, not at the area's edge.
    assertEquals(RowState.CUT, rowState(card(1700f, 2000f), Rect(0f, 90f, 1078f, 1800f), area))
    // Cut on a side: the full width does not show.
    assertEquals(RowState.CUT, rowState(card(400f, 700f), Rect(0f, 90f, 600f, 1900f), area))
    // A card cut inside the area, shorter than its box, though it crosses no edge.
    assertEquals(RowState.CUT, rowState(card(1000f, 1500f), Rect(0f, 90f, 1078f, 1400f), area))
    // Nothing scrolls: any cut is a fault.
    assertEquals(RowState.CUT, rowState(card(1700f, 2000f), Rect(0f, 90f, 1078f, 1900f), null))
  }

  @Test
  fun aLineInAScrollCutRowIsExcusedOnlyFromItsCutNotFromTheButton() {
    val half = TextLine(3, "half", Rect(64f, 1850f, 1014f, 1913f), Rect(64f, 1850f, 300f, 1913f), Rect(0f, 90f, 1078f, 1900f))
    assertTrue(half.problem("strict")!!.contains("cut by an edge"))
    assertNull(half.problem("scrolled", scrollArea = area))
    assertTrue(half.problem("scrolled", Rect(100f, 1800f, 200f, 1950f), scrollArea = area)!!.contains("under the pinned control"))
  }

  @Test
  fun aLineClippedSidewaysInAnExcusedRowIsStillCut() {
    // Box x=64..1014, 250 px of its left side clipped away, y inside the area: the vertical excuse says nothing about it.
    val sideways = TextLine(4, "side", Rect(64f, 1700f, 1014f, 1763f), Rect(64f, 1700f, 300f, 1763f), Rect(314f, 90f, 1078f, 1900f))
    assertTrue(sideways.problem("sideways", scrollArea = area)!!.contains("cut by an edge"))
    // The same sideways clip on a line that the bottom edge also cuts: the edge explains only its own part.
    val both = TextLine(5, "both", Rect(64f, 1850f, 1014f, 1913f), Rect(64f, 1850f, 300f, 1913f), Rect(314f, 90f, 1078f, 1900f))
    assertTrue(both.problem("both", scrollArea = area)!!.contains("cut by an edge"))
  }

  @Test
  fun aLineCutByAnAncestorAboveTheScrollEdgeIsStillCut() {
    // The area ends at y=1900 but something above it cuts the line at y=1870: not the edge's doing.
    val line = TextLine(6, "ancestor", Rect(64f, 1850f, 1014f, 1913f), Rect(64f, 1850f, 300f, 1913f), Rect(0f, 90f, 1078f, 1870f))
    assertTrue(line.problem("ancestor", scrollArea = area)!!.contains("cut by an edge"))
    // Cut exactly at the edge: excused.
    assertNull(TextLine(7, "edge", Rect(64f, 1850f, 1014f, 1913f), Rect(64f, 1850f, 300f, 1913f), Rect(0f, 90f, 1078f, 1900f)).problem("edge", scrollArea = area))
  }

  // --- the same on real layouts: a scroll area at y=90..1900 holding five 400 px selectable cards ---

  private fun Int.px(): Dp = with(compose.density) { this@px.toDp() }

  /**
   * A bar of 90 px, then the scroll area (1810 px tall, so y=90..1900) inside an ancestor [ancestorPx]
   * tall that clips it, with five cards of 400 px whose content is [card]. A Download-like button is drawn over
   * the window from y=[buttonTopPx], when given.
   */
  private fun scrollAreaWithCards(ancestorPx: Int = 1810, buttonTopPx: Int? = null, card: @Composable BoxScope.(Int) -> Unit) {
    compose.setContent {
      Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
          Spacer(Modifier.height(90.px()))
          Box(Modifier.fillMaxWidth().height(ancestorPx.px()).clipToBounds()) {
            Column(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).height(1810.px()).verticalScroll(rememberScrollState())) {
              repeat(5) { i -> Box(Modifier.fillMaxWidth().height(400.px()).selectable(selected = false, onClick = {})) { card(i) } }
            }
          }
        }
        if (buttonTopPx != null) {
          Button(onClick = {}, modifier = Modifier.fillMaxWidth().offset { IntOffset(0, buttonTopPx) }.height(130.px())) { Text("Download") }
        }
      }
    }
    compose.waitForIdle()
  }

  private fun scrollBy(px: Float) {
    compose.onNode(verticalScroll, useUnmergedTree = true).performSemanticsAction(SemanticsActions.ScrollBy) { it.invoke(0f, px) }
    compose.waitForIdle()
  }

  private fun unmergedLines(): List<TextLine> =
    compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes().flatMap { it.textLines() }

  /** Three 63 px lines, 50 px below the card's top. */
  private val threeLinesIn: @Composable BoxScope.(Int) -> Unit = { Text("one\ntwo\nthree", Modifier.padding(start = 64.px(), top = 50.px()), style = ROW) }

  @Test
  fun cardsAndLinesCutByTheScrollAreasOwnTopAndBottomEdgesPass() {
    scrollAreaWithCards(card = threeLinesIn)
    val area = compose.scrollAreaBounds()
    assertEquals(90f, area.top, 0.5f)
    assertEquals(1900f, area.bottom, 0.5f)

    // Bottom edge: the last card starts at y=1690, its third line (y=1866..1929) is cut at 1900.
    val bottom = compose.assertRowsWhole("bottom", area)
    assertEquals(1, bottom.rows.size)
    assertTrue("a line is really cut here: ${unmergedLines().joinToString("; ") { it.describe() }}", unmergedLines().any { !it.hidden && !it.whole })
    assertTrue(failure { compose.assertFrameIsClean("bottom, strict") }.contains("cut by an edge"))
    compose.assertFrameIsClean("bottom", scrollCut = bottom)

    // Top edge too: scrolled by 100 px, the first card (y=-10..390) is cut at 90 and its first line (y=40..103) with it.
    scrollBy(100f)
    val both = compose.assertRowsWhole("top and bottom", area)
    assertEquals(2, both.rows.size)
    assertTrue(failure { compose.assertFrameIsClean("top, strict") }.contains("cut by an edge"))
    compose.assertFrameIsClean("top and bottom", scrollCut = both)
  }

  @Test
  fun aCardCutByAnAncestorAboveTheScrollAreasEdgeIsAFault() {
    // The ancestor ends at y=1800, 100 px above the scroll area's own edge at 1900: the semantics bounds of the
    // scroll area end at 1800 too, and read as its edge they would excuse a card that the ancestor cuts.
    scrollAreaWithCards(ancestorPx = 1710, card = threeLinesIn)
    val clipped = compose.onNode(verticalScroll, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    assertEquals("the ancestor clips the scroll area's bounds: $clipped", 1800f, clipped.bottom, 1f)
    val area = compose.scrollAreaBounds()
    assertEquals(1900f, area.bottom, 0.5f)
    assertEquals("read against the clipped bounds the last card would be excused", RowState.CUT_BY_SCROLL_AREA, compose.selectableRows(clipped).last().state)
    assertEquals("read against the layout bounds it is cut", RowState.CUT, compose.selectableRows(area).last().state)
    val message = failure { compose.assertRowsWhole("ancestor cut", area) }
    assertTrue(message, message.contains("something other than the scroll area"))
  }

  @Test
  fun aLineClippedSidewaysInsideAnExcusedCardFails() {
    // The last card is cut by the scroll area's bottom edge (excused); its label is cut on the left side, 250 px of
    // 350, at y=1740, well above the edge: nothing the edge explains.
    scrollAreaWithCards {
      if (it == 4) {
        Box(Modifier.padding(start = 64.px(), top = 50.px()).width(100.px()).clipToBounds()) { Text("wide label", Modifier.requiredWidth(350.px())) }
      }
    }
    val cut = compose.assertRowsWhole("sideways", compose.scrollAreaBounds())
    assertEquals(1, cut.rows.size)
    val message = failure { compose.assertFrameIsClean("sideways", scrollCut = cut) }
    assertTrue(message, message.contains("cut by an edge") && message.contains("wide label"))
  }

  // --- the picker audit passes the real Download button ---

  /** The last card's third line is y=1850..1913, shown down to the area's edge at 1900. */
  private val lastCardLinesLow: @Composable BoxScope.(Int) -> Unit = { i ->
    if (i == 4) Text("one\ntwo\nthree", Modifier.padding(start = 64.px(), top = 34.px()), style = ROW)
  }

  @Test
  fun glyphsUnderTheDownloadButtonOnAScrollCutRowFail() {
    scrollAreaWithCards(buttonTopPx = 1860, card = lastCardLinesLow)
    val message = failure { compose.assertPickerFrameIsClean("picker", "Download") }
    assertTrue(message, message.contains("under the pinned control") && message.contains("three"))
  }

  @Test
  fun theSameScrollCutRowWithTheDownloadButtonClearOfItPasses() {
    scrollAreaWithCards(buttonTopPx = 2100, card = lastCardLinesLow)
    assertEquals(1, compose.assertPickerFrameIsClean("picker", "Download").rows.size)
  }

  @Test
  fun aDownloadButtonThatIsNotThereFailsThePickerAudit() {
    scrollAreaWithCards(card = lastCardLinesLow)
    val message = failure { compose.assertPickerFrameIsClean("picker", "Download") }
    assertTrue(message, message.contains("exactly one node"))
  }

  /** A pinned control at x=900..1030, y=2000..2150. */
  private val cover = Rect(900f, 2000f, 1030f, 2150f)

  private fun centredLabel(inkLeft: Float, inkRight: Float, top: Float = 2050f) =
    TextLine(2, "centred", Rect(64f, top, 1014f, top + 50f), Rect(inkLeft, top, inkRight, top + 50f), screen)

  @Test
  fun aCentredLabelClearOfTheButtonPassesEvenInANodeThatSpansIt() {
    // Glyphs at x=480..590; the node x=64..1014 overlaps the button's x range, the glyphs do not.
    val line = centredLabel(480f, 590f)
    assertTrue(line.full.overlaps(cover))
    assertNull(line.problem("clear", cover))
  }

  @Test
  fun glyphsActuallyUnderTheButtonFailOnBothAxes() {
    assertTrue(centredLabel(950f, 1010f).problem("under", cover)!!.contains("under the pinned control"))
    // Same x as the button, but a line above it.
    assertNull(centredLabel(950f, 1010f, top = 1900f).problem("above", cover))
    // Touching edge to edge is not under it.
    assertNull(centredLabel(800f, 900f).problem("beside", cover))
  }

  // --- the button check on real frames ---

  private fun textAndButton(textAt: Alignment) {
    compose.setContent {
      Box(Modifier.fillMaxSize().padding(16.dp)) {
        // The original fixture of the review (run 47015420398): a default-styled wrap-content label, no explicit size.
        Text("covered by the button", Modifier.align(textAt))
        ExtendedFloatingActionButton(onClick = {}, modifier = Modifier.align(Alignment.BottomEnd), text = { Text("Add") }, icon = {})
      }
    }
    compose.waitForIdle()
  }

  private val addButton = hasClickAction() and hasAnyDescendant(hasText("Add"))

  @Test
  fun textUnderTheButtonFails() {
    textAndButton(Alignment.BottomEnd)
    assertTrue(failure(::geometry) { compose.assertFrameIsClean("under the button", covering = addButton) }.contains("under the pinned control"))
  }

  @Test
  fun aWrapContentLabelsGlyphsSpanItsWholeNodeAsDrawn() {
    // The drawn label is one line as wide as its node; the semantics layout of the same node came back wrapped
    // (first line ending 19 px before the button), which is what let the overlap through.
    textAndButton(Alignment.BottomEnd)
    val label = lines().single { it.text == "covered by the button" }
    val button = compose.onAllNodes(addButton, useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
    assertEquals("one drawn line: ${label.describe()}", 1, lines().count { it.text.isNotEmpty() && it.nodeId == label.nodeId })
    assertTrue("glyphs reach the node's right edge: ${label.describe()}", label.ink.right >= label.full.right - 1f)
    assertTrue("glyphs reach the button: ${label.describe()} vs $button", label.ink.overlaps(button))
  }

  @Test
  fun textClearOfTheButtonPasses() {
    textAndButton(Alignment.TopStart)
    compose.assertFrameIsClean("clear of the button", covering = addButton)
  }

  @Test
  fun aCentredLabelWhoseNodeSpansTheButtonButWhoseGlyphsDoNotPasses() {
    compose.setContent {
      Box(Modifier.fillMaxSize()) {
        Text("centred", Modifier.align(Alignment.BottomStart).fillMaxWidth(), textAlign = TextAlign.Center)
        ExtendedFloatingActionButton(onClick = {}, modifier = Modifier.align(Alignment.BottomEnd), text = { Text("Add") }, icon = {})
      }
    }
    compose.waitForIdle()
    val label = lines().single { it.text == "centred" }
    val button = compose.onAllNodes(addButton, useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
    assertTrue("the node box must reach the button for this to prove anything: ${label.describe()} vs $button", label.full.overlaps(button))
    assertTrue("glyphs must not: ${label.describe()} vs $button", !label.ink.overlaps(button))
    compose.assertFrameIsClean("centred beside the button", covering = addButton)
  }

  @Test
  fun aButtonMatcherThatFindsNothingFails() {
    textAndButton(Alignment.TopStart)
    val message = failure { compose.assertFrameIsClean("no button", covering = hasClickAction() and hasAnyDescendant(hasText("Nowhere"))) }
    assertTrue(message, message.contains("exactly one node"))
  }
}
