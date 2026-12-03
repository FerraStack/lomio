package dev.lomio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The navigation-glyph measurement itself, on synthetic bars: it must give every glyph its own
 * verdict. The case that slipped past a run counter: Home invisible, plus an unrelated mark that
 * brings the number of marks back to three.
 */
@RunWith(AndroidJUnit4::class)
class NavigationMeasurementTest {
  private val light = Color.rgb(250, 250, 250)

  /** A 1080 x 144 bottom bar, or the 144 x 1080 side bar of a 2400 x 1080 landscape frame. */
  private class Bar(val horizontal: Boolean, background: Int) {
    val bitmap: Bitmap = if (horizontal) Bitmap.createBitmap(1080, 144, Bitmap.Config.ARGB_8888) else Bitmap.createBitmap(144, 1080, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap).also { it.drawColor(background) }
    val region = Rect(0, 0, bitmap.width, bitmap.height)

    /** A filled 36 px mark centred at [at] (0..1) along the bar. */
    fun mark(at: Float, color: Int) {
      val centre = (at * (if (horizontal) bitmap.width else bitmap.height)).toInt()
      val across = (if (horizontal) bitmap.height else bitmap.width) / 2
      val paint = Paint().also { it.color = color }
      if (horizontal) canvas.drawRect((centre - 18).toFloat(), (across - 18).toFloat(), (centre + 18).toFloat(), (across + 18).toFloat(), paint)
      else canvas.drawRect((across - 18).toFloat(), (centre - 18).toFloat(), (across + 18).toFloat(), (centre + 18).toFloat(), paint)
    }
  }

  private fun measure(bar: Bar, slots: List<ClosedFloatingPointRange<Float>> = E2eShots.BUTTON_SLOTS) =
    E2eShots.slotContrasts(bar.bitmap, bar.region, bar.horizontal, slots)

  @Test
  fun threeReadableGlyphsAllPassOnBothBars() {
    for (horizontal in listOf(true, false)) {
      val bar = Bar(horizontal, light)
      for (at in listOf(0.28f, 0.5f, 0.72f)) bar.mark(at, Color.rgb(40, 40, 40))
      val c = measure(bar)
      assertEquals(3, c.size)
      assertTrue("each glyph needs 3:1: $c", c.all { it >= 3.0 })
    }
  }

  @Test
  fun anInvisibleHomeFailsEvenWithAnUnrelatedMarkBesideTheOtherTwo() {
    for (horizontal in listOf(true, false)) {
      val bar = Bar(horizontal, light)
      bar.mark(0.28f, Color.rgb(40, 40, 40))
      bar.mark(0.72f, Color.rgb(40, 40, 40))
      // Home is there but as light as the bar; an unrelated mark sits beside it, still in the part
      // of the bar that used to count as Home's (0.59), and another next to Recents.
      bar.mark(0.5f, Color.rgb(245, 245, 245))
      bar.mark(0.59f, Color.rgb(40, 40, 40))
      bar.mark(0.80f, Color.rgb(40, 40, 40))
      val c = measure(bar)
      assertTrue("Back reads: $c", c[0] >= 3.0)
      assertTrue("Home must fail on its own: $c", c[1] < 3.0)
      assertTrue("Recents reads: $c", c[2] >= 3.0)
    }
  }

  @Test
  fun anInvisibleHomeFailsWithAMarkOnTheOtherSideOfItToo() {
    for (horizontal in listOf(true, false)) {
      val bar = Bar(horizontal, light)
      bar.mark(0.28f, Color.rgb(40, 40, 40))
      bar.mark(0.72f, Color.rgb(40, 40, 40))
      bar.mark(0.5f, Color.rgb(245, 245, 245))
      bar.mark(0.40f, Color.rgb(40, 40, 40))
      val c = measure(bar)
      assertTrue("Home must fail on its own: $c", c[1] < 3.0)
    }
  }

  @Test
  fun aHomeGlyphAHairOffCentreStillReads() {
    val bar = Bar(horizontal = true, background = light)
    bar.mark(0.28f, Color.rgb(40, 40, 40))
    bar.mark(0.52f, Color.rgb(40, 40, 40))
    bar.mark(0.72f, Color.rgb(40, 40, 40))
    assertTrue("${measure(bar)}", measure(bar).all { it >= 3.0 })
  }

  @Test
  fun aFaintGlyphOnADarkBarFailsAndAReadableOneOnItPasses() {
    val dark = Color.rgb(20, 20, 20)
    val bar = Bar(horizontal = true, background = dark)
    bar.mark(0.28f, Color.rgb(235, 235, 235))
    bar.mark(0.5f, Color.rgb(45, 45, 45)) // dark on dark: the Home glyph that used to be lost
    bar.mark(0.72f, Color.rgb(235, 235, 235))
    val c = measure(bar)
    assertTrue(c[0] >= 3.0 && c[2] >= 3.0)
    assertTrue("a dark Home on a dark bar must fail: $c", c[1] < 3.0)
  }

  @Test
  fun aSingleStrayPixelIsNotAGlyph() {
    val bar = Bar(horizontal = true, background = light)
    bar.bitmap.setPixel(540, 72, Color.BLACK)
    assertTrue(measure(bar).all { it == 1.0 })
  }

  @Test
  fun theGestureHandleIsJudgedInTheMiddle() {
    val bar = Bar(horizontal = true, background = light)
    bar.mark(0.5f, Color.rgb(30, 30, 30))
    assertTrue(measure(bar, E2eShots.HANDLE_SLOT).single() >= 3.0)
    val none = Bar(horizontal = true, background = light)
    none.mark(0.05f, Color.rgb(30, 30, 30))
    assertEquals(1.0, measure(none, E2eShots.HANDLE_SLOT).single(), 0.0)
  }
}
