package dev.lomio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import androidx.core.graphics.ColorUtils
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs

/**
 * Screenshots for the e2e tests (pulled by scripts/ci/emulator-e2e.sh from [DIR]). The busy CI
 * emulator's own apps sometimes ANR; the script hides error dialogs, and as a fallback an
 * "isn't responding" dialog that still has focus is dismissed (Back = "Wait") before capturing.
 */
object E2eShots {
  const val DIR = "/data/local/tmp/e2e"

  fun shell(cmd: String): String {
    val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
    return ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes().decodeToString() }
  }

  fun dismissAnrDialog() {
    repeat(2) {
      val focus = shell("dumpsys window").lineSequence().firstOrNull { "mCurrentFocus=" in it }.orEmpty()
      if ("Application Not Responding" !in focus) return
      shell("input keyevent KEYCODE_BACK")
      Thread.sleep(500)
    }
  }

  fun capture(name: String) {
    dismissAnrDialog()
    shell("mkdir -p $DIR")
    shell("screencap -p $DIR/$name.png")
  }

  private fun shellBytes(cmd: String): ByteArray {
    val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
    return ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes() }
  }

  /**
   * Saves a screenshot as [name] and measures it from the saved file itself: the frame that is
   * published is the frame that is judged. Returns the contrast of each navigation glyph (the
   * three buttons, or the gesture handle) against the bar behind it, in reading order; empty when
   * no glyph is found in [region].
   */
  fun captureAndMeasure(name: String, region: Rect, horizontal: Boolean): List<Double> {
    capture(name)
    val bytes = shellBytes("cat $DIR/$name.png")
    val shot = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return emptyList()
    return glyphContrasts(shot, region, horizontal)
  }

  /**
   * The glyphs of a bar are the runs, along its long axis, of lines that hold pixels differing from
   * the bar's most common colour; each run is measured on its own (contrast of its furthest
   * colour against that background), so one readable glyph cannot hide an unreadable one.
   * [horizontal] is true for a bottom bar (glyphs side by side), false for a side bar.
   */
  fun glyphContrasts(shot: Bitmap, region: Rect, horizontal: Boolean): List<Double> {
    val r = Rect(region)
    if (!r.intersect(0, 0, shot.width, shot.height) || r.isEmpty) return emptyList()
    val w = r.width()
    val h = r.height()
    val pixels = IntArray(w * h)
    shot.getPixels(pixels, 0, w, r.left, r.top, w, h)
    val counts = HashMap<Int, Int>()
    for (p in pixels) counts.merge(p or (0xFF shl 24), 1) { a, b -> a + b }
    val background = counts.maxByOrNull { it.value }?.key ?: return emptyList()
    fun ink(p: Int): Boolean {
      val q = p or (0xFF shl 24)
      return abs(Color.red(q) - Color.red(background)) + abs(Color.green(q) - Color.green(background)) +
        abs(Color.blue(q) - Color.blue(background)) > 24
    }
    val lines = if (horizontal) w else h
    val across = if (horizontal) h else w
    fun at(line: Int, i: Int) = if (horizontal) pixels[i * w + line] else pixels[line * w + i]
    val hasInk = BooleanArray(lines) { line -> (0 until across).count { ink(at(line, it)) } >= 2 }
    val runs = ArrayList<IntRange>()
    var start = -1
    var lastInk = -1
    for (line in 0 until lines) {
      if (!hasInk[line]) continue
      if (start >= 0 && line - lastInk > 12) {
        runs += start..lastInk
        start = -1
      }
      if (start < 0) start = line
      lastInk = line
    }
    if (start >= 0) runs += start..lastInk
    return runs.map { run ->
      var best = 1.0
      for (line in run) for (i in 0 until across) {
        val p = at(line, i)
        if (ink(p)) best = maxOf(best, ColorUtils.calculateContrast(p or (0xFF shl 24), background))
      }
      best
    }
  }
}
