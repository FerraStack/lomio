package dev.lomio.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LatestRequestTest {
  @Test
  fun onlyTheNewestTokenIsCurrent() {
    val r = LatestRequest()
    val a = r.start()
    val b = r.start()
    assertFalse(r.isCurrent(a))
    assertTrue(r.isCurrent(b))
  }

  @Test
  fun cancelInvalidatesOutstandingTokens() {
    val r = LatestRequest()
    val a = r.start()
    r.cancel()
    assertFalse(r.isCurrent(a))
    assertTrue(r.isCurrent(r.start()))
  }

  /** Repo A is slow and the user opens B before A answers: A's late files must not appear under B. */
  @Test
  fun outOfOrderResponsesOnlyApplyTheLatestRepo() = runTest {
    val r = LatestRequest()
    var shown: String? = null
    val slowA = CompletableDeferred<String>()
    val fastB = CompletableDeferred<String>()
    val tokenA = r.start()
    val jobA = async { slowA.await().also { if (r.isCurrent(tokenA)) shown = it } }
    val tokenB = r.start()
    val jobB = async { fastB.await().also { if (r.isCurrent(tokenB)) shown = it } }
    fastB.complete("files of B")
    jobB.await()
    slowA.complete("files of A")
    jobA.await()
    assertEquals("files of B", shown)
  }

  /** The late answer for A arrives first, then B's: B still wins. */
  @Test
  fun delayedOlderResponseBeforeTheNewerOneIsDropped() = runTest {
    val r = LatestRequest()
    var shown: String? = null
    val a = CompletableDeferred<String>()
    val b = CompletableDeferred<String>()
    val tokenA = r.start()
    val jobA = async { a.await().also { if (r.isCurrent(tokenA)) shown = it } }
    val tokenB = r.start()
    val jobB = async { b.await().also { if (r.isCurrent(tokenB)) shown = it } }
    a.complete("files of A")
    jobA.await()
    assertEquals(null, shown)
    b.complete("files of B")
    jobB.await()
    assertEquals("files of B", shown)
  }

  /** Back while loading: the late answer is dropped even though no newer repo was opened. */
  @Test
  fun backWhileLoadingDropsTheLateAnswer() = runTest {
    val r = LatestRequest()
    var applied = false
    val token = r.start()
    r.cancel()
    val late = CompletableDeferred<String>()
    val job = async { late.await().also { if (r.isCurrent(token)) applied = true } }
    late.complete("late")
    job.await()
    assertFalse(applied)
  }
}
