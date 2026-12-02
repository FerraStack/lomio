package dev.lomio.ui.search

import dev.lomio.data.db.MessageRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchStatesTest {
  @Test
  fun onlyCurrentQueryCanSupplySelectableResults() = runTest {
    val query = MutableStateFlow("kyoto")
    val kyoto = SearchResult("m1", "c1", "Trip", MessageRole.USER, 1L, "Kyoto in April")
    val kyotoHits = MutableStateFlow(listOf(kyoto))
    val states = mutableListOf<SearchUiState>()
    val lookups = mutableListOf<String>()
    backgroundScope.launch {
      searchStates(query) { requested ->
        lookups += requested
        if (requested == "kyoto") kyotoHits else flow { emit(emptyList()) }
      }.collect { states += it }
    }

    runCurrent()
    assertEquals(SearchUiState(query = "kyoto"), states.last())
    assertEquals(emptyList<String>(), lookups)
    advanceTimeBy(200)
    runCurrent()
    assertEquals(SearchUiState("kyoto", listOf(kyoto), searched = true), states.last())

    query.value = "risotto"
    runCurrent()
    assertEquals(SearchUiState(query = "risotto"), states.last())
    // An update from the old Room flow during the debounce still must not leak.
    kyotoHits.value = listOf(kyoto.copy(snippet = "Kyoto in May"))
    runCurrent()
    assertEquals(SearchUiState(query = "risotto"), states.last())
    assertEquals(listOf("kyoto"), lookups)

    advanceTimeBy(200)
    runCurrent()
    assertEquals(listOf("kyoto", "risotto"), lookups)
    assertEquals(SearchUiState(query = "risotto", searched = true), states.last())
  }
}
