package dev.lomio.domain

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.data.AndroidExitInfoSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * What the app tells the user about how its previous run ended. Records are replayed through a fake
 * source (the shape `ApplicationExitInfo` gives), with a frozen clock and fixed timestamps.
 */
@RunWith(AndroidJUnit4::class)
class ExitNoticesTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val prefs get() = context.getSharedPreferences("exit_notices_test", Context.MODE_PRIVATE)

  /** The frozen "now": every record below is stamped relative to it. */
  private val now = 1_800_000_000_000L

  @Before fun clean() = prefs.edit().clear().commit().let { }

  private fun controller(records: List<ExitRecord>) = ExitNoticeController(prefs, { records.take(it) })

  private fun record(agoMs: Long, reason: Int) = ExitRecord(now - agoMs, reason)

  /** A controller that has already run once with nothing to report, so the stored baseline is [now]. */
  private fun established() = controller(emptyList()).also { it.checkOnce() }

  @Test
  fun everyReasonMapsToExactlyTheRightNotice() {
    assertEquals(ExitNotice.LOW_MEMORY, ExitReasons.noticeFor(3))
    assertEquals(ExitNotice.NATIVE_CRASH, ExitReasons.noticeFor(5))
    assertEquals(ExitNotice.ANR, ExitReasons.noticeFor(6))
    // exit-self, signaled, java crash, dependency died, permission change, excessive resource usage,
    // user requested, user stopped, initialization failure, other, freezer, ...: nothing to say.
    for (silent in listOf(0, 1, 2, 4, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 99, -1)) {
      assertNull("reason $silent must be silent", ExitReasons.noticeFor(silent))
    }
  }

  @Test
  fun userStopAndNormalExitSayNothingAndDoNotComeBack() {
    established()
    val records = listOf(record(1_000, 10), record(2_000, 11), record(3_000, 1))
    // These happened after the baseline (clock moved on), so they are looked at, and ignored.
    val c = controller(records.map { it.copy(timestampMs = it.timestampMs + 10_000) })
    c.checkOnce()
    assertNull(c.notice.value)
  }

  @Test
  fun lowMemoryKillIsShownOnceAfterTheBaseline() {
    established()
    val kill = ExitRecord(now + 5_000, ExitReasons.REASON_LOW_MEMORY)
    val first = controller(listOf(kill))
    first.checkOnce()
    assertEquals(ExitNotice.LOW_MEMORY, first.notice.value)
    // "A restart": a new controller on the same stored state sees the same history and stays quiet.
    val second = controller(listOf(kill))
    second.checkOnce()
    assertNull(second.notice.value)
  }

  @Test
  fun nativeCrashAndAnrAreShown() {
    for ((reason, expected) in listOf(5 to ExitNotice.NATIVE_CRASH, 6 to ExitNotice.ANR)) {
      prefs.edit().clear().commit()
      established()
      val c = controller(listOf(ExitRecord(now + 1, reason)))
      c.checkOnce()
      assertEquals(expected, c.notice.value)
    }
  }

  @Test
  fun firstRunIgnoresOldHistoryInsteadOfReportingItAsNews() {
    // Nothing stored yet: the crash a month ago is not shown, but the baseline is now.
    val old = listOf(record(30L * 24 * 3600 * 1000, ExitReasons.REASON_CRASH_NATIVE))
    val c = controller(old)
    c.checkOnce()
    assertNull(c.notice.value)
    // And the next real crash, after the baseline, is not swallowed by it.
    val next = controller(old + ExitRecord(now + 1, ExitReasons.REASON_LOW_MEMORY))
    next.checkOnce()
    assertEquals(ExitNotice.LOW_MEMORY, next.notice.value)
  }

  @Test
  fun theNewestNotableExitWinsAndOlderOnesAreMarkedSeen() {
    established()
    val history =
      listOf(
        ExitRecord(now + 3_000, 10), // newest: the user swiped the app away: silent
        ExitRecord(now + 2_000, ExitReasons.REASON_ANR),
        ExitRecord(now + 1_000, ExitReasons.REASON_LOW_MEMORY),
      )
    val c = controller(history)
    c.checkOnce()
    assertEquals(ExitNotice.ANR, c.notice.value)
    // The older low-memory kill must not appear on the next launch either.
    val again = controller(history)
    again.checkOnce()
    assertNull(again.notice.value)
  }

  @Test
  fun eachNewExitIsShownOnceEvenWhenTheSameReasonRepeats() {
    established()
    val k1 = ExitRecord(now + 1_000, ExitReasons.REASON_LOW_MEMORY)
    val c1 = controller(listOf(k1))
    c1.checkOnce()
    assertEquals(ExitNotice.LOW_MEMORY, c1.notice.value)
    val k2 = ExitRecord(now + 5_000, ExitReasons.REASON_LOW_MEMORY)
    val c2 = controller(listOf(k2, k1))
    c2.checkOnce()
    assertEquals("a second, newer kill is news", ExitNotice.LOW_MEMORY, c2.notice.value)
    val c3 = controller(listOf(k2, k1))
    c3.checkOnce()
    assertNull(c3.notice.value)
  }

  @Test
  fun checkingTwiceInOneProcessReadsTheHistoryOnce() {
    established()
    var reads = 0
    val c =
      ExitNoticeController(prefs, { reads++; listOf(ExitRecord(now + 1, ExitReasons.REASON_ANR)) })
    c.checkOnce()
    c.dismiss()
    c.checkOnce()
    assertEquals(1, reads)
    assertNull("a dismissed notice does not come back in the same process", c.notice.value)
  }

  @Test
  fun dismissClearsTheNotice() {
    established()
    val c = controller(listOf(ExitRecord(now + 1, ExitReasons.REASON_CRASH_NATIVE)))
    c.checkOnce()
    assertEquals(ExitNotice.NATIVE_CRASH, c.notice.value)
    c.dismiss()
    assertNull(c.notice.value)
  }

  @Test
  fun aSourceThatThrowsOrReturnsGarbageNeverCrashesTheApp() {
    established()
    val boom = ExitNoticeController(prefs, { error("vendor ROM bug") })
    boom.checkOnce()
    assertNull(boom.notice.value)

    // Future timestamps, negative ones and a Long.MAX_VALUE one: one notice at most, none repeated.
    val odd = listOf(ExitRecord(Long.MAX_VALUE, 3), ExitRecord(-5, 5), ExitRecord(0, 6))
    val c = controller(odd)
    c.checkOnce()
    assertEquals(ExitNotice.LOW_MEMORY, c.notice.value)
    val again = controller(odd)
    again.checkOnce()
    assertNull("every one of them is remembered, so none is repeated", again.notice.value)
  }

  @Test
  fun nothingIsReportedWhenTheHistoryIsEmpty() {
    val c = controller(emptyList())
    c.checkOnce()
    assertNull(c.notice.value)
    assertTrue("the baseline is stored even with no history", prefs.contains("seen_exit_ids"))
  }

  @Test
  @Config(sdk = [29])
  fun belowApi30TheSourceIsEmptyAndNoNoticeIsEver_shown() {
    assertEquals(emptyList<ExitRecord>(), AndroidExitInfoSource(context).recent(8))
    val c = ExitNoticeController(prefs, AndroidExitInfoSource(context))
    c.checkOnce()
    assertNull(c.notice.value)
  }

  @Test
  @Config(sdk = [35])
  fun onApi30PlusTheSourceAnswersWithoutThrowing() {
    // Robolectric's ActivityManager has no recorded exits; the point is the real call path runs.
    assertEquals(emptyList<ExitRecord>(), AndroidExitInfoSource(context).recent(8))
  }

  // --- the device clock set back: a new exit is not older than the ones already handled ---

  @Test
  fun anExitStampedBeforeEveryKnownOneIsStillNews() {
    // Handled exits at T..T+2 s; then the clock is set back a year and the app is killed: the system
    // stamps the new exit a year earlier than anything remembered.
    val known = listOf(ExitRecord(now + 2_000, 3, pid = 20), ExitRecord(now + 1_000, 5, pid = 19))
    controller(emptyList()).checkOnce() // the baseline
    val shown = controller(known)
    shown.checkOnce()
    assertEquals(ExitNotice.LOW_MEMORY, shown.notice.value)

    val yearMs = 365L * 24 * 3600 * 1000
    val rolledBack = ExitRecord(now + 3_000 - yearMs, ExitReasons.REASON_LOW_MEMORY, pid = 21)
    val c = controller(listOf(known[0], known[1], rolledBack))
    c.checkOnce()
    assertEquals("the new exit is shown although its time is far before the others", ExitNotice.LOW_MEMORY, c.notice.value)
  }

  @Test
  fun exitsAlreadyHandledAreNotReplayedWhenTheClockMovesEitherWay() {
    controller(emptyList()).checkOnce()
    val handled = ExitRecord(now + 1_000, ExitReasons.REASON_CRASH_NATIVE, pid = 7)
    val first = controller(listOf(handled))
    first.checkOnce()
    assertEquals(ExitNotice.NATIVE_CRASH, first.notice.value)
    val yearMs = 365L * 24 * 3600 * 1000
    // The next launches see the same exit and a later, rolled-back low-memory one; only the new one is shown, once.
    val newer = ExitRecord(now - yearMs, ExitReasons.REASON_LOW_MEMORY, pid = 8)
    val second = controller(listOf(newer, handled))
    second.checkOnce()
    assertEquals(ExitNotice.LOW_MEMORY, second.notice.value)
    val third = controller(listOf(newer, handled))
    third.checkOnce()
    assertNull(third.notice.value)
    // And the clock jumping far forward later changes nothing about what is known.
    val fourth = controller(listOf(newer, handled))
    fourth.checkOnce()
    assertNull(fourth.notice.value)
  }

  @Test
  fun twoExitsWithTheSameTimestampAndReasonAreToldApartByTheirProcess() {
    controller(emptyList()).checkOnce()
    val a = ExitRecord(now + 1_000, ExitReasons.REASON_LOW_MEMORY, pid = 1)
    controller(listOf(a)).also { it.checkOnce() }
    val b = ExitRecord(now + 1_000, ExitReasons.REASON_LOW_MEMORY, pid = 2)
    val c = controller(listOf(b, a))
    c.checkOnce()
    assertEquals(ExitNotice.LOW_MEMORY, c.notice.value)
  }

  @Test
  fun aSourceThatFailsDoesNotForgetWhatWasHandled() {
    controller(emptyList()).checkOnce()
    val handled = ExitRecord(now + 1_000, ExitReasons.REASON_ANR, pid = 3)
    controller(listOf(handled)).checkOnce()
    ExitNoticeController(prefs, { error("vendor ROM bug") }).checkOnce()
    val c = controller(listOf(handled))
    c.checkOnce()
    assertNull("the exit handled before the failure is not shown again", c.notice.value)
  }

  @Test
  fun theRememberedListStaysBounded() {
    controller(emptyList()).checkOnce()
    repeat(200) { i -> controller(listOf(ExitRecord(now + i, 10, pid = i))).checkOnce() }
    assertTrue(prefs.getString("seen_exit_ids", "")!!.split(',').size <= ExitReasons.MAX_REMEMBERED)
  }
}
