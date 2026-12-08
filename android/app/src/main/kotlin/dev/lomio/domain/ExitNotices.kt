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
  /** A crash in native code. The system doesn't say which part of the app, so neither does the notice. */
  NATIVE_CRASH,
  /** The app stopped responding and the system closed it. */
  ANR,
}

/**
 * One entry of the system's exit history (`ApplicationExitInfo`): when and why a process ended.
 * [pid] tells two exits at the same millisecond apart; with [timestampMs] and [reason] it names one
 * exit for good, whatever the device clock does afterwards.
 */
data class ExitRecord(val timestampMs: Long, val reason: Int, val pid: Int = 0) {
  /** What identifies this exit across launches. The clock is part of it only as a label, never compared. */
  val id: String
    get() = "$pid:$timestampMs:$reason"
}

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

  /**
   * What to show now and the exits to remember as handled so none is ever shown twice. [noticeId]
   * is the exit [notice] is about, which counts as handled only once the notice has been on screen.
   */
  data class Evaluation(val notice: ExitNotice?, val seen: List<String>, val noticeId: String? = null)

  /** How many handled exits are remembered; the system itself keeps only a few dozen. */
  const val MAX_REMEMBERED = 64

  /**
   * Decides from the exits themselves, not from what time the device clock says: a clock set back
   * (a wrong date, a dead battery, a travel setting) makes a new exit look older than an old one, and
   * comparing times would then swallow it.
   *
   * @param seen the exits already handled ([ExitRecord.id], newest first); null on the first run with
   *   this feature, where every exit in the history now counts as handled, so an old crash from
   *   before the update is not reported as news.
   */
  fun evaluate(records: List<ExitRecord>, seen: List<String>?): Evaluation {
    val current = records.map { it.id }
    if (seen == null) return Evaluation(null, current.take(MAX_REMEMBERED))
    val known = seen.toHashSet()
    val fresh = records.filter { it.id !in known }
    // The latest notable new exit wins; the others are marked handled and dropped. Ties and a
    // rolled-back clock keep the system's own order (newest first) as the tie-break.
    val winner = fresh.withIndex().sortedWith(compareByDescending<IndexedValue<ExitRecord>> { it.value.timestampMs }.thenBy { it.index })
      .firstOrNull { noticeFor(it.value.reason) != null }?.value
    val remembered = (current + seen.filter { it !in current.toHashSet() }).distinct().take(MAX_REMEMBERED)
    return Evaluation(winner?.let { noticeFor(it.reason) }, remembered, winner?.id)
  }
}

/**
 * Looks at the exit history once per process (on the first foreground), exposes the notice until it
 * is dismissed and remembers the exits it has handled. The exit behind a notice is remembered only
 * once [markShown] says the notice was drawn: a run that ends before that (still in onboarding, say)
 * shows it next time. Everything stays on the device: no network, no telemetry.
 */
class ExitNoticeController(
  private val prefs: SharedPreferences,
  private val source: ExitInfoSource,
) {
  private val _notice = MutableStateFlow<ExitNotice?>(null)
  val notice: StateFlow<ExitNotice?> = _notice.asStateFlow()

  private var checked = false

  /** What to store once the notice is on screen; null when nothing waits for that. */
  private var seenOnceShown: List<String>? = null

  /** Reads the history the first time it is called in this process; later calls do nothing. */
  @Synchronized
  fun checkOnce() {
    if (checked) return
    checked = true
    // A source that fails says nothing about the history: leave what is remembered as it is.
    val records = runCatching { source.recent(MAX_RECORDS) }.getOrNull() ?: return
    val stored = prefs.getString(KEY_SEEN, null)?.split(',')?.filter { it.isNotEmpty() }
    val result = ExitReasons.evaluate(records, stored)
    // Everything with nothing left to show is handled now; the noticed exit waits for markShown().
    val handled = result.noticeId?.let { result.seen - it } ?: result.seen
    if (handled != stored) store(handled)
    seenOnceShown = result.seen.takeIf { result.noticeId != null }
    _notice.value = result.notice
  }

  /** The notice is on screen: from now on its exit is handled, even if the app is killed right away. */
  @Synchronized
  fun markShown() {
    seenOnceShown?.let(::store)
    seenOnceShown = null
  }

  private fun store(seen: List<String>) = prefs.edit(commit = true) { putString(KEY_SEEN, seen.joinToString(",")) }

  fun dismiss() {
    _notice.value = null
  }

  private companion object {
    const val KEY_SEEN = "seen_exit_ids"
    const val MAX_RECORDS = 16
  }
}
