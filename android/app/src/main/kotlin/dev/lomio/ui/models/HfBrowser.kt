package dev.lomio.ui.models

import dev.lomio.data.hf.HfFile
import dev.lomio.data.hf.HfModel
import dev.lomio.data.hf.HfSort
import dev.lomio.domain.LatestRequest
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The files of one repo as the screen shows them. */
data class HfRepoListing(val projector: HfFile?, val files: List<HfFileRow>)

/**
 * The Hugging Face search and repo state machine behind [HfSearchScreen], free of Android so it is
 * tested on the JVM. Two requests can be in flight at once (a search and a repo listing); each has
 * its own token and its own error field, so only the newest request of a kind writes its result
 * and one kind's failure never replaces the other's answer.
 */
class HfBrowser(
  private val scope: CoroutineScope,
  private val fetchSearch: suspend (query: String, sort: HfSort) -> List<HfModel>,
  private val fetchRepo: suspend (repo: String) -> HfRepoListing,
  private val searchFailed: () -> String,
  private val listFailed: () -> String,
  private val debounceMs: Long = 350,
  /** Called when the open repo is left (see [back]), so a caller holding state about it can drop it. */
  private val onRepoClosed: () -> Unit = {},
  /** A failure in words for the screen; null falls back to [searchFailed] or [listFailed]. */
  private val describe: (Throwable) -> String? = { it.message },
) {
  private val _state = MutableStateFlow(HfUiState())
  val state: StateFlow<HfUiState> = _state.asStateFlow()

  private var searchJob: Job? = null
  private var repoJob: Job? = null
  private val searchRequest = LatestRequest()
  // Only the repo the user is looking at may write its files or its failure into the state.
  private val repoRequest = LatestRequest()

  fun update(transform: (HfUiState) -> HfUiState) = _state.update(transform)

  fun startSearch() {
    if (_state.value.results.isEmpty()) search(debounce = false)
  }

  /** Puts back the search a restored screen had (no request: the caller starts one or opens a repo). */
  fun restoreSearch(query: String, sort: HfSort) {
    _state.update { if (it.results.isEmpty() && it.repo == null) it.copy(query = query, sort = sort) else it }
  }

  fun setQuery(q: String) {
    _state.update { it.copy(query = q) }
    search(debounce = true)
  }

  fun setSort(sort: HfSort) {
    _state.update { it.copy(sort = sort) }
    search(debounce = false)
  }

  private fun search(debounce: Boolean) {
    val token = searchRequest.start()
    searchJob?.cancel()
    searchJob =
      scope.launch {
        if (debounce) delay(debounceMs)
        _state.update { it.copy(loading = true, searchError = null) }
        val s = _state.value
        val result = runCatching { fetchSearch(s.query, s.sort) }
        if (result.exceptionOrNull() is CancellationException || !searchRequest.isCurrent(token)) return@launch
        result
          .onSuccess { r -> _state.update { it.copy(loading = false, results = r, searched = true) } }
          .onFailure { e -> _state.update { it.copy(loading = false, searchError = describe(e) ?: searchFailed()) } }
      }
  }

  fun openRepo(repo: String) {
    val token = repoRequest.start()
    repoJob?.cancel()
    _state.update { it.copy(repo = repo, files = emptyList(), projector = null, filesLoading = true, repoError = null) }
    repoJob =
      scope.launch {
        val result = runCatching { fetchRepo(repo) }
        if (result.exceptionOrNull() is CancellationException || !repoRequest.isCurrent(token)) return@launch
        result
          .onSuccess { l -> _state.update { it.copy(filesLoading = false, projector = l.projector, files = l.files) } }
          .onFailure { e -> _state.update { it.copy(filesLoading = false, repoError = describe(e) ?: listFailed()) } }
      }
  }

  /** Back inside the HF screen: repo → search. Returns false when the screen should close. */
  fun back(): Boolean {
    if (_state.value.repo == null) return false
    repoRequest.cancel()
    repoJob?.cancel()
    onRepoClosed()
    _state.update { it.copy(repo = null, files = emptyList(), projector = null, filesLoading = false, repoError = null) }
    // After a restored repo the search list is empty: load it so the screen is not blank.
    if (_state.value.results.isEmpty()) search(debounce = false)
    return true
  }
}
