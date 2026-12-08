package dev.lomio.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import dev.lomio.data.hf.HfModel
import dev.lomio.data.hf.HfSort
import dev.lomio.ui.models.HfUiState
import org.junit.Assert.assertNotNull
import org.junit.Test

/** The back stack must survive a rotation (UI audit UI-01): it is saved as plain names. */
class BackStackTest {
  @Test
  fun roundTripKeepsOrder() {
    val stack = listOf(Screen.CHAT, Screen.MODELS, Screen.MODEL_SETTINGS)
    assertEquals(stack, backStackFromNames(backStackToNames(stack)))
  }

  @Test
  fun saverRoundTrip() {
    val original = mutableStateListOf(Screen.CHAT, Screen.SETTINGS)
    val saved = with(BackStackSaver) { SaverScope { true }.save(original) }
    assertNotNull(saved)
    val restored = BackStackSaver.restore(saved!!)
    assertEquals(listOf(Screen.CHAT, Screen.SETTINGS), restored?.toList())
  }

  @Test
  fun unknownScreenNamesAreDropped() {
    assertEquals(listOf(Screen.CHAT, Screen.STORAGE), backStackFromNames(listOf("CHAT", "REMOVED_IN_UPDATE", "STORAGE")))
  }

  @Test
  fun backNeverPopsTheRootEvenWhenItArrivesTwice() {
    val stack = mutableStateListOf(Screen.CHAT, Screen.MODELS)
    stack.popScreen()
    stack.popScreen()
    stack.popScreen()
    assertEquals(listOf(Screen.CHAT), stack.toList())
  }

  @Test
  fun emptyOrDamagedStackFallsBackToChat() {
    assertEquals(listOf(Screen.CHAT), backStackFromNames(emptyList()))
    assertEquals(listOf(Screen.CHAT), backStackFromNames(listOf("NOPE")))
  }

  @Test
  fun chatIsAlwaysTheBottom() {
    assertEquals(listOf(Screen.CHAT, Screen.ABOUT), backStackFromNames(listOf("ABOUT")))
    assertEquals(listOf(Screen.CHAT, Screen.ABOUT), backStackFromNames(listOf("ABOUT", "CHAT")))
  }

  private val someResult = HfModel("a/b", "a", 1, 1, null, false)

  @Test
  fun restoredRepoRouteReloadsItsRepo() {
    assertEquals(HfRestore.Repo("a/b", "", HfSort.TRENDING), hfRestorePlan(Screen.HF_SEARCH, HfUiState(), "a/b"))
  }

  /** A non-default search survives with the repo: Back from the restored repo must show it. */
  @Test
  fun restoredRepoRouteKeepsTheNonDefaultSearch() {
    assertEquals(
      HfRestore.Repo("a/b", "qwen coder", HfSort.DOWNLOADS),
      hfRestorePlan(Screen.HF_SEARCH, HfUiState(), "a/b", "qwen coder", HfSort.DOWNLOADS),
    )
    assertEquals(
      HfRestore.Search("qwen coder", HfSort.LIKES),
      hfRestorePlan(Screen.HF_SEARCH, HfUiState(), null, "qwen coder", HfSort.LIKES),
    )
  }

  @Test
  fun restoredSearchRouteWithoutRepoReloadsSearch() {
    assertEquals(HfRestore.Search("", HfSort.TRENDING), hfRestorePlan(Screen.HF_SEARCH, HfUiState(), null))
  }

  @Test
  fun aLiveViewModelOrOtherRouteIsLeftAlone() {
    assertEquals(HfRestore.None, hfRestorePlan(Screen.HF_SEARCH, HfUiState(repo = "a/b"), "a/b"))
    assertEquals(HfRestore.None, hfRestorePlan(Screen.HF_SEARCH, HfUiState(results = listOf(someResult)), null))
    assertEquals(HfRestore.None, hfRestorePlan(Screen.MODELS, HfUiState(), "a/b"))
  }
}
