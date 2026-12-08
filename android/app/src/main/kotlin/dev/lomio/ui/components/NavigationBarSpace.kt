package dev.lomio.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * What a screen with a scrolling list asks its Scaffold to pad for: the status bar and the sides,
 * not the bottom. The list then runs behind the transparent navigation bar instead of stopping at
 * it, and ends with [NavigationBarSpace] so its last row still scrolls up clear of the bar.
 */
val listScreenInsets: WindowInsets
  @Composable get() = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)

/**
 * The room the navigation bar takes, as the last thing a list scrolls to. It reads the insets an
 * ancestor has already consumed, so with the keyboard up (the screen's root pads for it) it is empty.
 */
@Composable
fun NavigationBarSpace() {
  Spacer(Modifier.fillMaxWidth().navigationBarsPadding())
}

/** [NavigationBarSpace] as the last item of a lazy list. */
fun LazyListScope.navigationBarSpaceItem() {
  item(key = "navigation-bar-space") { NavigationBarSpace() }
}
