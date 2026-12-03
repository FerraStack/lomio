package dev.lomio.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.snapshots.SnapshotStateList

/** Back stack as plain names, so it survives rotation and process death in saved state. */
internal fun backStackToNames(stack: List<Screen>): List<String> = stack.map { it.name }

/**
 * Inverse of [backStackToNames]. Unknown names (a screen removed in an update) are dropped, and
 * an empty or damaged result falls back to the chat, which is always the bottom of the stack.
 */
internal fun backStackFromNames(names: List<String>): List<Screen> {
  val screens = names.mapNotNull { n -> Screen.entries.firstOrNull { it.name == n } }
  return if (screens.firstOrNull() == Screen.CHAT) screens else listOf(Screen.CHAT) + screens.filter { it != Screen.CHAT }
}

internal val BackStackSaver: Saver<SnapshotStateList<Screen>, ArrayList<String>> =
  Saver(
    save = { ArrayList(backStackToNames(it)) },
    restore = { names -> mutableStateListOf<Screen>().apply { addAll(backStackFromNames(names)) } },
  )

/**
 * Leaves the screen on top, never the root: a Back that arrives twice (a double tap on a toolbar arrow
 * is dispatched before the first pop has recomposed) must not empty the stack, whose top is read on
 * every composition.
 */
internal fun MutableList<Screen>.popScreen() {
  if (size > 1) removeAt(lastIndex)
}
