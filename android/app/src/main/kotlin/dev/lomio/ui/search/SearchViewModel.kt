package dev.lomio.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.lomio.AppContainer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

class SearchViewModel(private val c: AppContainer) : ViewModel() {
  private val query = MutableStateFlow("")

  val state: StateFlow<SearchUiState> =
    searchStates(query) { q ->
      c.chats.searchMessages(q).map { hits ->
        hits.map { SearchResult(it.messageId, it.conversationId, it.title, it.role, it.createdAt, it.snippet) }
      }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchUiState())

  fun setQuery(q: String) {
    query.value = q
  }
}

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
internal fun searchStates(
  query: StateFlow<String>,
  lookup: (String) -> Flow<List<SearchResult>>,
): Flow<SearchUiState> {
  val results = query.debounce(200)
    .flatMapLatest { q -> lookup(q).map { q to it } }
    .onStart { emit("" to emptyList()) }
  return combine(query, results) { q, (searchedFor, hits) ->
    val current = q.isNotBlank() && searchedFor == q
    SearchUiState(q, if (current) hits else emptyList(), searched = current)
  }
}
