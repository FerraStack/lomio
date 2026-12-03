package dev.lomio.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The frame audit has to fail on what it exists to catch. Each case here renders a frame with one
 * defect and asserts that [assertFrameIsClean] rejects it, next to the clean frame it accepts.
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
    // 2 px short of the line's bottom: a sliver of the glyph box, nothing like half a line.
    clipTo(second.bottom - 2f)
    assertTrue(failure { compose.assertFrameIsClean("sliver cut") }.contains("cut by an edge"))
  }

  @Test
  fun anEdgeBetweenTwoLinesPasses() {
    threeLinesInABox()
    clipTo(lines()[1].full.bottom)
    assertEquals(listOf(false, false, true), lines().map { it.hidden })
    compose.assertFrameIsClean("edge between lines")
  }

  private fun textAndButton(textAt: Alignment) {
    compose.setContent {
      Box(Modifier.fillMaxSize().padding(16.dp)) {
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
  fun textClearOfTheButtonPasses() {
    textAndButton(Alignment.TopStart)
    compose.assertFrameIsClean("clear of the button", covering = addButton)
  }

  @Test
  fun aButtonMatcherThatFindsNothingFails() {
    textAndButton(Alignment.TopStart)
    val message = failure { compose.assertFrameIsClean("no button", covering = hasClickAction() and hasAnyDescendant(hasText("Nowhere"))) }
    assertTrue(message, message.contains("exactly one node"))
  }

  /** Thirty rows of exactly 24 sp (63 px at this density) in a window of exactly five rows. */
  private fun thirtyRowsInFiveRowWindow() {
    compose.setContent {
      Box(Modifier.height(120.dp)) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
          (1..30).forEach { Text("row $it of thirty", style = ROW) }
        }
      }
    }
    compose.waitForIdle()
  }

  @Test
  fun aScrollOffsetIsFoundWhereNoLineIsHalfInViewAndTheWantedRowShows() {
    thirtyRowsInFiveRowWindow()
    compose.scrollToCleanFrame("rows", verticalScroll, mustShow = listOf("row 12 of thirty"), preferEnd = false)
    compose.assertFrameIsClean("rows")
    assertTrue(lines().any { it.text == "row 12 of thirty" && it.whole })
  }

  @Test
  fun noScrollOffsetIsFoundWhenTheWantedRowCannotShowWhole() {
    thirtyRowsInFiveRowWindow()
    // Six rows are wanted at once in a window of five.
    val six = (1..6).map { "row $it of thirty" }
    assertTrue(failure { compose.scrollToCleanFrame("six rows", verticalScroll, mustShow = six, preferEnd = false) }.contains("no scroll offset"))
  }
}
