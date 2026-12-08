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
   * Where the three buttons sit along a bar (fractions of its length): Back, Home and Recents each get
   * their own part. Home is centred on the bar, so its part is a narrow window around the middle: a
   * dark mark elsewhere in what used to be Home's third (an unrelated mark beside an invisible Home)
   * lies outside it and cannot stand in for the glyph.
   */
  val BUTTON_SLOTS: List<ClosedFloatingPointRange<Float>> = listOf(0.15f..0.383f, 0.435f..0.565f, 0.617f..0.85f)

  /** The gesture handle is centred on the bar. */
  val HANDLE_SLOT: List<ClosedFloatingPointRange<Float>> = listOf(0.3f..0.7f)

  /**
   * Saves a screenshot as [name] and measures it from the saved file itself: the frame that is
   * published is the frame that is judged. Returns, for each of [slots], the contrast of the glyph
   * found in that part of the navigation bar against the bar behind it (1.0 when there is none).
   */
  fun captureAndMeasure(name: String, region: Rect, horizontal: Boolean, slots: List<ClosedFloatingPointRange<Float>>): List<Double> {
    capture(name)
    val bytes = shellBytes("cat $DIR/$name.png")
    val shot = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return slots.map { 1.0 }
    return slotContrasts(shot, region, horizontal, slots)
  }

  /** Fewer ink pixels than this, or a mark thinner than [MIN_EXTENT] pixels, is not a glyph. */
  private const val MIN_INK = 60
  private const val MIN_EXTENT = 6

  /**
   * One glyph per slot, each judged on its own: a slot that holds no compact mark of real size
   * (an invisible button) scores 1.0, and an unrelated mark elsewhere on the bar cannot stand in for
   * it. A glyph's contrast is that of its 90th-percentile ink pixel against the bar's most common
   * colour, so a single stray pixel does not make an unreadable glyph pass.
   * [horizontal] is true for a bottom bar (parts side by side), false for a side bar.
   */
  fun slotContrasts(shot: Bitmap, region: Rect, horizontal: Boolean, slots: List<ClosedFloatingPointRange<Float>>): List<Double> {
    val r = Rect(region)
    if (!r.intersect(0, 0, shot.width, shot.height) || r.isEmpty) return slots.map { 1.0 }
    val w = r.width()
    val h = r.height()
    val pixels = IntArray(w * h)
    shot.getPixels(pixels, 0, w, r.left, r.top, w, h)
    val counts = HashMap<Int, Int>()
    for (p in pixels) counts.merge(p or (0xFF shl 24), 1) { a, b -> a + b }
    val background = counts.maxByOrNull { it.value }?.key ?: return slots.map { 1.0 }
    fun ink(p: Int): Boolean {
      val q = p or (0xFF shl 24)
      return abs(Color.red(q) - Color.red(background)) + abs(Color.green(q) - Color.green(background)) +
        abs(Color.blue(q) - Color.blue(background)) > 24
    }
    val lines = if (horizontal) w else h
    val across = if (horizontal) h else w
    fun at(line: Int, i: Int) = if (horizontal) pixels[i * w + line] else pixels[line * w + i]
    return slots.map { slot ->
      val from = (slot.start * lines).toInt().coerceIn(0, lines)
      val to = (slot.endInclusive * lines).toInt().coerceIn(from, lines)
      val contrasts = ArrayList<Double>()
      var minLine = Int.MAX_VALUE
      var maxLine = -1
      var minAcross = Int.MAX_VALUE
      var maxAcross = -1
      for (line in from until to) for (i in 0 until across) {
        val p = at(line, i)
        if (!ink(p)) continue
        contrasts += ColorUtils.calculateContrast(p or (0xFF shl 24), background)
        minLine = minOf(minLine, line)
        maxLine = maxOf(maxLine, line)
        minAcross = minOf(minAcross, i)
        maxAcross = maxOf(maxAcross, i)
      }
      val compact = maxLine - minLine + 1 >= MIN_EXTENT && maxAcross - minAcross + 1 >= MIN_EXTENT
      if (contrasts.size < MIN_INK || !compact) 1.0 else contrasts.sorted()[(contrasts.size * 9) / 10]
    }
  }
}
