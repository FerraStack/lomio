package dev.lomio

import android.graphics.Rect
import android.os.ParcelFileDescriptor
import androidx.core.graphics.ColorUtils
import androidx.test.platform.app.InstrumentationRegistry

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

  /**
   * Contrast ratio between the most common colour inside [region] (the bar's background) and the
   * colour furthest from it (the navigation glyphs or the gesture handle), measured on a real
   * screenshot. 1.0 when the region is empty or flat.
   */
  fun glyphContrast(region: Rect): Double {
    val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return 1.0
    val r = Rect(region)
    if (!r.intersect(0, 0, shot.width, shot.height)) return 1.0
    val pixels = IntArray(r.width() * r.height())
    shot.getPixels(pixels, 0, r.width(), r.left, r.top, r.width(), r.height())
    val counts = HashMap<Int, Int>()
    for (p in pixels) counts.merge(p or (0xFF shl 24), 1) { a, b -> a + b }
    val background = counts.maxByOrNull { it.value }?.key ?: return 1.0
    return counts.keys.maxOf { ColorUtils.calculateContrast(it, background) }
  }
}
