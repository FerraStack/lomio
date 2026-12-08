package dev.lomio.ui.models

import dev.lomio.data.hf.HfFile
import dev.lomio.data.hf.HfModel
import dev.lomio.data.hf.HfSort
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Hugging Face search and repo state machine, driven through its real entry points with
 * delayed and failing answers (UI-37: another request must never mask or replace a good repo).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HfBrowserTest {
  private val hit = HfModel("org/model-GGUF", "org", 10, 2, null, false)
  private fun listing(repo: String) =
    HfRepoListing(null, listOf(HfFileRow(HfFile(repo, "$repo-Q4.gguf", 100, null), null, alreadyAdded = false)))

  private class Fixture(
    scope: TestScope,
    val searches: MutableList<Pair<String, HfSort>> = mutableListOf(),
    var search: suspend (String, HfSort) -> List<HfModel> = { _, _ -> emptyList() },
    var repo: suspend (String) -> HfRepoListing,
  ) {
    val browser =
      HfBrowser(
        scope,
        fetchSearch = { q, s ->
          searches += q to s
          search(q, s)
        },
        fetchRepo = { repo(it) },
        searchFailed = { "search failed" },
        listFailed = { "list failed" },
      )
    val state get() = browser.state.value
  }

  /** After a good search the user edits the query and taps an old hit during the debounce; the new search then fails. */
  @Test
  fun aLateSearchFailureNeverMasksTheLoadedRepo() = runTest {
    var calls = 0
    val f = Fixture(this, repo = { listing(it) })
    f.search = { _, _ -> if (++calls == 1) listOf(hit) else error("search offline") }
    f.browser.startSearch()
    runCurrent()
    assertEquals(listOf(hit), f.state.results)

    f.browser.setQuery("qwen")
    f.browser.openRepo(hit.id)
    advanceUntilIdle()

    assertEquals(hit.id, f.state.repo)
    assertEquals("the repo's files are what the pane shows", listOf("org/model-GGUF-Q4.gguf"), f.state.files.map { it.file.path })
    assertNull("a search failure must not occupy the repo pane", f.state.repoError)
    assertEquals("search offline", f.state.searchError)
    assertTrue(!f.state.filesLoading)
  }

  /** The reverse: a repo failure must not replace the search results the user can go back to. */
  @Test
  fun aRepoFailureLeavesTheSearchResultsAndTheirErrorAlone() = runTest {
    val f = Fixture(this, repo = { error("repo offline") })
    f.search = { _, _ -> listOf(hit) }
    f.browser.startSearch()
    runCurrent()
    f.browser.openRepo(hit.id)
    runCurrent()
    assertEquals("repo offline", f.state.repoError)
    assertNull(f.state.searchError)
    assertEquals(listOf(hit), f.state.results)
    assertTrue(f.browser.back())
    assertNull(f.state.repoError)
    assertEquals(listOf(hit), f.state.results)
  }

  /** A failure that arrives after Back (no newer repo opened) is dropped. */
  @Test
  fun aRepoFailureAfterBackIsDropped() = runTest {
    val late = CompletableDeferred<HfRepoListing>()
    val f = Fixture(this, repo = { late.await() })
    f.search = { _, _ -> listOf(hit) }
    f.browser.startSearch()
    runCurrent()
    f.browser.openRepo(hit.id)
    runCurrent()
    assertTrue(f.browser.back())
    late.completeExceptionally(IllegalStateException("late failure"))
    advanceUntilIdle()
    assertNull(f.state.repo)
    assertNull(f.state.repoError)
    assertNull(f.state.searchError)
  }

  /** Repo A answers after the user opened repo B: only B's files appear. */
  @Test
  fun aLateAnswerForAnotherRepoIsDropped() = runTest {
    val slowA = CompletableDeferred<HfRepoListing>()
    val f = Fixture(this, repo = { if (it == "a/A") slowA.await() else listing(it) })
    f.browser.openRepo("a/A")
    runCurrent()
    f.browser.openRepo("b/B")
    advanceUntilIdle()
    slowA.complete(listing("a/A"))
    advanceUntilIdle()
    assertEquals("b/B", f.state.repo)
    assertEquals(listOf("b/B-Q4.gguf"), f.state.files.map { it.file.path })
  }

  /** Typing again cancels the search in flight; the cancellation is not an error. */
  @Test
  fun aSupersededSearchWritesNothing() = runTest {
    val gate = CompletableDeferred<List<HfModel>>()
    var first = true
    val f = Fixture(this, repo = { listing(it) })
    f.search = { q, _ -> if (first) { first = false; gate.await() } else listOf(hit.copy(id = "org/$q")) }
    f.browser.setQuery("a")
    advanceTimeBy(400)
    runCurrent()
    assertTrue(f.state.loading)
    f.browser.setQuery("ab")
    gate.complete(listOf(hit))
    advanceUntilIdle()
    assertNull(f.state.searchError)
    assertEquals(listOf("org/ab"), f.state.results.map { it.id })
    assertTrue(!f.state.loading)
  }

  /** After process death the restored repo comes back with the user's own query and sort. */
  @Test
  fun backFromARestoredRepoSearchesWithTheRestoredQueryAndSort() = runTest {
    val f = Fixture(this, repo = { listing(it) })
    f.search = { _, _ -> listOf(hit) }
    f.browser.restoreSearch("qwen coder", HfSort.DOWNLOADS)
    f.browser.openRepo(hit.id)
    runCurrent()
    assertTrue(f.browser.back())
    runCurrent()
    assertEquals(listOf("qwen coder" to HfSort.DOWNLOADS), f.searches)
    assertEquals("qwen coder", f.state.query)
    assertEquals(HfSort.DOWNLOADS, f.state.sort)
    assertEquals(listOf(hit), f.state.results)
  }

  /** Leaving an open repo tells the owner of per-repo state (the projector route); back with no repo open does not. */
  @Test
  fun backFromARepoReportsItClosedAndBackFromSearchDoesNot() = runTest {
    var closed = 0
    val browser =
      HfBrowser(this, fetchSearch = { _, _ -> emptyList() }, fetchRepo = { listing(it) }, searchFailed = { "s" }, listFailed = { "l" }, onRepoClosed = { closed++ })
    browser.openRepo(hit.id)
    runCurrent()
    assertEquals(0, closed)
    assertTrue(browser.back())
    assertEquals(1, closed)
    assertTrue(!browser.back())
    assertEquals(1, closed)
  }

  /** A live browser (results already shown) is not overwritten by a late restore. */
  @Test
  fun restoreDoesNotOverwriteALiveSearch() = runTest {
    val f = Fixture(this, repo = { listing(it) })
    f.search = { _, _ -> listOf(hit) }
    f.browser.setQuery("live")
    advanceUntilIdle()
    f.browser.restoreSearch("stale", HfSort.LIKES)
    assertEquals("live", f.state.query)
    assertEquals(HfSort.TRENDING, f.state.sort)
  }

  /** UI-33: an empty list means "nothing found" only once a search answered; a failure or a pending search is not that. */
  @Test
  fun searchedIsSetOnlyByAnAnsweredSearch() = runTest {
    val gate = CompletableDeferred<List<HfModel>>()
    var answer: suspend () -> List<HfModel> = { gate.await() }
    val f = Fixture(this, repo = { listing(it) })
    f.search = { _, _ -> answer() }
    assertTrue("nothing asked yet", !f.state.searched)

    f.browser.startSearch()
    runCurrent()
    assertTrue(f.state.loading)
    assertTrue("a pending search has not answered", !f.state.searched)

    gate.complete(emptyList())
    runCurrent()
    assertTrue(f.state.results.isEmpty())
    assertTrue("an answer of no models is an answer", f.state.searched)

    // A failed next search is an error, not "nothing found": the page shows the error first.
    answer = { error("offline") }
    f.browser.setSort(HfSort.LIKES)
    runCurrent()
    assertEquals("offline", f.state.searchError)
    assertTrue(f.state.results.isEmpty())

    // A fresh browser whose first search fails never claims "nothing found".
    val failing = Fixture(this, repo = { listing(it) })
    failing.search = { _, _ -> error("offline") }
    failing.browser.startSearch()
    runCurrent()
    assertEquals("offline", failing.state.searchError)
    assertTrue(!failing.state.searched)
  }
}
