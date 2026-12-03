package dev.lomio.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import dev.lomio.R
import dev.lomio.data.hf.HfFile
import dev.lomio.data.hf.HfModel
import dev.lomio.data.hf.HfSort
import dev.lomio.ui.models.HfBrowser
import dev.lomio.ui.models.HfFileRow
import dev.lomio.ui.models.HfRepoListing
import dev.lomio.ui.models.HfSearchScreen
import dev.lomio.ui.theme.LomioTheme
import dev.lomio.data.settings.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Hugging Face route through the production saved-state boundary: the real [HfRoute] and
 * [HfSearchScreen] are composed, the process "dies" (state restoration with a brand-new browser, as
 * a new view model would be), and Back from the restored repo must search with what the user had
 * typed. If [HfRoute] stopped saving the query, the sort or the repo, these cases fail.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class HfRouteTest {
  @get:Rule val compose = createComposeRule()

  private val hit = HfModel("org/qwen-coder-GGUF", "org", 1_200_000, 340, null, false)

  /** A fake Hugging Face that records what a browser asked for. */
  private class Server {
    val searches = mutableListOf<Pair<String, HfSort>>()
    val repos = mutableListOf<String>()
  }

  private fun browser(server: Server) =
    HfBrowser(
      // Unconfined and without a debounce: every request completes inside the call that starts it.
      scope = CoroutineScope(Dispatchers.Unconfined),
      fetchSearch = { q, s ->
        server.searches += q to s
        listOf(hit)
      },
      fetchRepo = { repo ->
        server.repos += repo
        HfRepoListing(null, listOf(HfFileRow(HfFile(repo, "qwen-coder-Q4_K_M.gguf", 4_000_000, null), null, alreadyAdded = false)))
      },
      searchFailed = { "search failed" },
      listFailed = { "list failed" },
      debounceMs = 0,
    )

  private fun string(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

  private val shownName = hit.id.substringAfter('/')

  private fun shot(name: String, dark: Boolean) =
    compose.onRoot().captureRoboImage("build/outputs/roborazzi/${name}_${if (dark) "dark" else "light"}.png")

  @Test fun backFromARestoredRepoShowsTheSearchTheUserHadLight() = backFromARestoredRepo(dark = false)

  @Test fun backFromARestoredRepoShowsTheSearchTheUserHadDark() = backFromARestoredRepo(dark = true)

  private fun backFromARestoredRepo(dark: Boolean) {
    val before = Server()
    val after = Server()
    var current = browser(before)
    var exited = false
    val tester = StateRestorationTester(compose)
    tester.setContent {
      LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) {
        val route = rememberHfRoute(current, Screen.HF_SEARCH)
        val state by route.state.collectAsState()
        HfSearchScreen(state, route.actions(onExit = { exited = true }, onDownload = {}))
      }
    }
    compose.waitForIdle()

    // The user types a query, picks a non-default sort and opens a hit.
    compose.onNode(hasSetTextAction()).performTextInput("qwen coder")
    compose.onNodeWithText(string(R.string.hf_sort_downloads)).performClick()
    compose.waitForIdle()
    assertEquals("qwen coder" to HfSort.DOWNLOADS, before.searches.last())
    compose.onNodeWithText(shownName).performClick()
    compose.waitForIdle()
    assertEquals(listOf(hit.id), before.repos)
    compose.onNodeWithText("qwen-coder-Q4_K_M.gguf").assertIsDisplayed()
    shot("hf_repo_open", dark)

    // The process dies: saved instance state is restored into a fresh browser with nothing loaded.
    val restored = browser(after)
    current = restored
    tester.emulateSavedInstanceStateRestore()
    compose.waitForIdle()

    assertEquals("the same repo is loaded again", listOf(hit.id), after.repos)
    compose.onNodeWithText("qwen-coder-Q4_K_M.gguf").assertIsDisplayed()
    assertTrue("no search has run yet: the repo is open", after.searches.isEmpty())
    shot("hf_repo_restored", dark)

    // Back goes to the search the user had, and it runs and renders with the restored inputs.
    compose.onNodeWithContentDescription(string(R.string.action_back)).performClick()
    compose.waitForIdle()
    assertFalse("Back from a repo only closes the repo", exited)
    assertEquals(listOf("qwen coder" to HfSort.DOWNLOADS), after.searches)
    compose.onNode(hasSetTextAction()).assertTextContains("qwen coder")
    assertEquals(HfSort.DOWNLOADS, restored.state.value.sort)
    compose.onNodeWithText(shownName).assertIsDisplayed()
    shot("hf_restored_back_to_search", dark)

    // A second Back leaves the route.
    compose.onNodeWithContentDescription(string(R.string.action_back)).performClick()
    assertTrue(exited)
  }

  @Test fun aRestoredSearchWithoutARepoSearchesWithItsQueryAndSortLight() = restoredSearchWithoutARepo(dark = false)

  @Test fun aRestoredSearchWithoutARepoSearchesWithItsQueryAndSortDark() = restoredSearchWithoutARepo(dark = true)

  private fun restoredSearchWithoutARepo(dark: Boolean) {
    val before = Server()
    val after = Server()
    var current = browser(before)
    val tester = StateRestorationTester(compose)
    tester.setContent {
      LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) {
        val route = rememberHfRoute(current, Screen.HF_SEARCH)
        val state by route.state.collectAsState()
        HfSearchScreen(state, route.actions(onExit = {}, onDownload = {}))
      }
    }
    compose.waitForIdle()
    compose.onNode(hasSetTextAction()).performTextInput("llama")
    compose.onNodeWithText(string(R.string.hf_sort_likes)).performClick()
    compose.waitForIdle()

    val restored = browser(after)
    current = restored
    tester.emulateSavedInstanceStateRestore()
    compose.waitForIdle()

    assertEquals(listOf("llama" to HfSort.LIKES), after.searches)
    compose.onNode(hasSetTextAction()).assertTextContains("llama")
    assertEquals(HfSort.LIKES, restored.state.value.sort)
    compose.onNodeWithText(shownName).assertIsDisplayed()
    shot("hf_restored_search", dark)
  }
}
