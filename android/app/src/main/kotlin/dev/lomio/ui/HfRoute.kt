package dev.lomio.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.lomio.data.hf.HfFile
import dev.lomio.data.hf.HfSort
import dev.lomio.ui.models.HfActions
import dev.lomio.ui.models.HfBrowser
import dev.lomio.ui.models.HfUiState
import kotlinx.coroutines.flow.StateFlow

/**
 * The Hugging Face route as the app wires it: the open repo and the search it came from (query and
 * sort) live in saved instance state, and every action that changes them goes through here, so a
 * process that dies and comes back with an empty [HfBrowser] can put the same repo and the same
 * search back. [LomioRoot] and the restoration test use this one class.
 */
@Stable
class HfRoute internal constructor(
  private val browser: HfBrowser,
  repoState: MutableState<String?>,
  queryState: MutableState<String>,
  sortState: MutableState<String>,
) {
  private var repo by repoState
  private var savedQuery by queryState
  private var sortName by sortState

  val state: StateFlow<HfUiState> get() = browser.state

  fun startSearch() = browser.startSearch()

  fun openRepo(repo: String) {
    this.repo = repo
    browser.openRepo(repo)
  }

  /** Repo → search. False when no repo was open (the screen should close). */
  fun back(): Boolean {
    repo = null
    return browser.back()
  }

  fun setQuery(q: String) {
    savedQuery = q
    browser.setQuery(q)
  }

  fun setSort(sort: HfSort) {
    sortName = sort.name
    browser.setSort(sort)
  }

  /** The screen's actions; [onExit] closes the route when no repo is open. */
  fun actions(onExit: () -> Unit, onDownload: (HfFile) -> Unit) =
    HfActions(
      onBack = { if (!back()) onExit() },
      onQuery = this::setQuery,
      onSort = this::setSort,
      onOpenRepo = this::openRepo,
      onDownload = onDownload,
    )

  /** After process death the restored route has an empty browser: load what the user had open. */
  internal fun restore(screen: Screen) {
    val sort = HfSort.entries.firstOrNull { it.name == sortName } ?: HfSort.TRENDING
    when (val plan = hfRestorePlan(screen, browser.state.value, repo, savedQuery, sort)) {
      is HfRestore.Repo -> {
        browser.restoreSearch(plan.query, plan.sort)
        openRepo(plan.repo)
      }
      is HfRestore.Search -> {
        browser.restoreSearch(plan.query, plan.sort)
        browser.startSearch()
      }
      HfRestore.None -> Unit
    }
  }
}

@Composable
fun rememberHfRoute(browser: HfBrowser, screen: Screen): HfRoute {
  val repo = rememberSaveable { mutableStateOf<String?>(null) }
  val query = rememberSaveable { mutableStateOf("") }
  val sort = rememberSaveable { mutableStateOf(HfSort.TRENDING.name) }
  val route = remember(browser) { HfRoute(browser, repo, query, sort) }
  LaunchedEffect(route) { route.restore(screen) }
  return route
}
