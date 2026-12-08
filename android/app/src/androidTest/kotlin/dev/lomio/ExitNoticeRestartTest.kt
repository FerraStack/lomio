package dev.lomio

import android.content.Context
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lomio.data.AndroidExitInfoSource
import dev.lomio.domain.ExitInfoSource
import dev.lomio.domain.ExitNotice
import dev.lomio.domain.ExitNoticeController
import dev.lomio.domain.ExitReasons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Exit notices across REAL process restarts, on a real device history (`ApplicationExitInfo`), with
 * the stored state in real SharedPreferences on disk. Three phases, each its own instrumentation run
 * (so its own process), driven in order by scripts/ci/emulator-e2e.sh:
 *
 *  A. a first process records its baseline, then dies of SIGABRT (what ggml's abort() does);
 *  B. a new process sees that exit as news even though the clock is "set back" (the exit's timestamp
 *     is shifted a year into the past, before every exit already known): the notice appears;
 *  C. another new process sees the same history: the exit is known, nothing is shown again.
 *
 * Recreating a controller inside one process (what the unit tests do) can't show any of this: the
 * stored state must survive a process dying and the system's history must be what feeds it.
 */
@RunWith(AndroidJUnit4::class)
class ExitNoticeRestartTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context: Context = instrumentation.targetContext
  private val probe = context.getSharedPreferences("exit_restart_probe", Context.MODE_PRIVATE)
  private val prefs = context.getSharedPreferences("exit_notices_restart", Context.MODE_PRIVATE)
  private val real = AndroidExitInfoSource(context)

  private fun phase() = InstrumentationRegistry.getArguments().getString("exitRestartPhase")

  /** The system's history, with the exit of process [dyingPid] stamped a year before everything else (a clock set back). */
  private fun rolledBackSource(dyingPid: Int) =
    ExitInfoSource { max ->
      real.recent(max).map { if (it.pid == dyingPid) it.copy(timestampMs = it.timestampMs - YEAR_MS) else it }
    }

  private fun log(what: String) = Log.i(TAG, what)

  @Test
  fun phaseA_baselineThenDieOfSigabrt() {
    assumeTrue(phase() == "A")
    val c = ExitNoticeController(prefs, real)
    c.checkOnce()
    log("A: baseline stored; history=${real.recent(16)}")
    assertNull("nothing to report on the first run", c.notice.value)
    assertTrue(prefs.contains("seen_exit_ids"))
    probe.edit().putInt("dyingPid", Os.getpid()).commit()
    log("A: dying now (pid ${Os.getpid()})")
    Os.kill(Os.getpid(), OsConstants.SIGABRT)
    Thread.sleep(30_000) // never reached: the process is gone
  }

  @Test
  fun phaseB_theNewExitIsShownEvenThoughItsTimeIsBeforeEveryKnownOne() {
    assumeTrue(phase() == "B")
    val dyingPid = probe.getInt("dyingPid", -1)
    assertTrue("phase A left its pid", dyingPid > 0)
    assertTrue("this is a new process", Os.getpid() != dyingPid)
    val history = real.recent(16)
    log("B: history=$history dyingPid=$dyingPid")
    val exit = history.firstOrNull { it.pid == dyingPid }
    assertNotNull("the system recorded the death of pid $dyingPid", exit)
    log("B: the system's reason for it: ${exit!!.reason}")
    assertEquals("a SIGABRT in app code is a native crash to the system", ExitReasons.REASON_CRASH_NATIVE, exit.reason)

    val c = ExitNoticeController(prefs, rolledBackSource(dyingPid))
    c.checkOnce()
    assertEquals(ExitNotice.NATIVE_CRASH, c.notice.value)
    c.markShown() // what the chat screen does when it draws the banner
    probe.edit().putBoolean("shownInB", true).commit()
  }

  @Test
  fun phaseC_theSameExitIsNotShownAgainAfterAnotherRestart() {
    assumeTrue(phase() == "C")
    assertTrue("phase B showed it", probe.getBoolean("shownInB", false))
    val dyingPid = probe.getInt("dyingPid", -1)
    log("C: history=${real.recent(16)}")
    val c = ExitNoticeController(prefs, rolledBackSource(dyingPid))
    c.checkOnce()
    assertNull("a known exit is not replayed by a later process", c.notice.value)
    assertTrue("it is remembered on disk", prefs.getString("seen_exit_ids", "")!!.contains(":${ExitReasons.REASON_CRASH_NATIVE}"))
  }

  private companion object {
    const val TAG = "lomio-exit-restart"
    const val YEAR_MS = 365L * 24 * 3600 * 1000
  }
}
