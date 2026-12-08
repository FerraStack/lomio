package dev.lomio.data

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import dev.lomio.domain.ExitInfoSource
import dev.lomio.domain.ExitRecord

/**
 * The system's record of how this app's earlier processes ended (`ApplicationExitInfo`, API 30+).
 * Below API 30 there is no such history, so the list is empty and no notice is ever shown.
 */
class AndroidExitInfoSource(private val context: Context) : ExitInfoSource {
  override fun recent(max: Int): List<ExitRecord> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) read(max) else emptyList()

  @RequiresApi(Build.VERSION_CODES.R)
  private fun read(max: Int): List<ExitRecord> {
    val am = context.getSystemService(ActivityManager::class.java) ?: return emptyList()
    // null package = this app; pid 0 = every process. Never throws for our own package, but a
    // vendor ROM may, and a missing notice must not cost the user the app.
    return runCatching {
        am.getHistoricalProcessExitReasons(null, 0, max).map { ExitRecord(it.timestamp, it.reason, it.pid) }
      }
      .getOrDefault(emptyList())
  }
}
