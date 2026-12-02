package dev.lomio.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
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
  fun emptyOrDamagedStackFallsBackToChat() {
    assertEquals(listOf(Screen.CHAT), backStackFromNames(emptyList()))
    assertEquals(listOf(Screen.CHAT), backStackFromNames(listOf("NOPE")))
  }

  @Test
  fun chatIsAlwaysTheBottom() {
    assertEquals(listOf(Screen.CHAT, Screen.ABOUT), backStackFromNames(listOf("ABOUT")))
    assertEquals(listOf(Screen.CHAT, Screen.ABOUT), backStackFromNames(listOf("ABOUT", "CHAT")))
  }
}
