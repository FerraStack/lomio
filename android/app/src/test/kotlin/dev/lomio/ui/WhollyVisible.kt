package dev.lomio.ui

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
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
