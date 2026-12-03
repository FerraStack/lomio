package dev.lomio.domain

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Why the previous process ended, in the cases worth telling the user about. */
enum class ExitNotice {
  /** The system killed the app because the device ran low on memory. */
  LOW_MEMORY,
  /** A native crash, which in this app almost always means inside llama.cpp. */
  NATIVE_CRASH,
  /** The app stopped responding and the system closed it. */
  ANR,
}

/** One entry of the system's exit history (`ApplicationExitInfo`): when and why a process ended. */
data class ExitRecord(val timestampMs: Long, val reason: Int)

/** Where the exit history comes from; a fake in tests, `ActivityManager` on a device. */
fun interface ExitInfoSource {
  /** The newest records first, at most [max]. Empty when the system keeps no history (API < 30). */
  fun recent(max: Int): List<ExitRecord>
}

/**
 * Turns the system's exit history into at most one notice. Pure: no Android classes, so every
 * reason is tested on the JVM. The numbers are `ApplicationExitInfo.REASON_*` (API 30).
 */
object ExitReasons {
  const val REASON_LOW_MEMORY = 3
  const val REASON_CRASH_NATIVE = 5
  const val REASON_ANR = 6

  // Said nothing about, on purpose: the user did it (REASON_USER_REQUESTED = 10, REASON_USER_STOPPED = 11)
  // or the app left by itself (REASON_EXIT_SELF = 1). Other reasons (Java crash, signal, dependency
  // died, ...) are not in the product requirement either.

  /** The notice for one reason, or null when the reason is not worth interrupting for. */
  fun noticeFor(reason: Int): ExitNotice? =
    when (reason) {
      REASON_LOW_MEMORY -> ExitNotice.LOW_MEMORY
      REASON_CRASH_NATIVE -> ExitNotice.NATIVE_CRASH
      REASON_ANR -> ExitNotice.ANR
      else -> null
    }

  /** What to show now and the timestamp to remember so the same exit is never shown twice. */
  data class Evaluation(val notice: ExitNotice?, val seenUpTo: Long)

  /**
   * @param lastSeen the newest exit already handled; null on the first run with this feature, where
   *   [now] becomes the baseline so an old crash from before the update is not reported as news.
   */
  fun evaluate(records: List<ExitRecord>, lastSeen: Long?, now: Long): Evaluation {
    val baseline = lastSeen ?: now
    val fresh = records.filter { it.timestampMs > baseline }
    // A hostile or broken clock can put records in the future; they still count as "seen" below,
    // so the next launch does not repeat them.
    val newest = fresh.maxOfOrNull { it.timestampMs } ?: baseline
    // The most recent notable exit wins; older ones are marked seen and dropped.
    val notice = fresh.sortedByDescending { it.timestampMs }.firstNotNullOfOrNull { noticeFor(it.reason) }
    return Evaluation(notice, newest)
  }
}

/**
 * Looks at the exit history once per process (on the first foreground, when someone can read the
 * notice), remembers the newest exit it has seen and exposes the notice until it is dismissed.
 * Everything stays on the device: no network, no telemetry.
 */
class ExitNoticeController(
  private val prefs: SharedPreferences,
  private val source: ExitInfoSource,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  private val _notice = MutableStateFlow<ExitNotice?>(null)
  val notice: StateFlow<ExitNotice?> = _notice.asStateFlow()

  private var checked = false

  /** Reads the history the first time it is called in this process; later calls do nothing. */
  @Synchronized
  fun checkOnce() {
    if (checked) return
    checked = true
    val records = runCatching { source.recent(MAX_RECORDS) }.getOrDefault(emptyList())
    val stored = if (prefs.contains(KEY_SEEN)) prefs.getLong(KEY_SEEN, 0L) else null
    val result = ExitReasons.evaluate(records, stored, clock())
    // Persisted before the notice is shown, so a notice appears at most once even if the app is
    // killed again right away.
    if (result.seenUpTo != stored) prefs.edit(commit = true) { putLong(KEY_SEEN, result.seenUpTo) }
    _notice.value = result.notice
  }

  fun dismiss() {
    _notice.value = null
  }

  private companion object {
    const val KEY_SEEN = "last_seen_exit_ms"
    const val MAX_RECORDS = 16
  }
}
