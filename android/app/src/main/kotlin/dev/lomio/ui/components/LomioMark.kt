package dev.lomio.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import dev.lomio.R

/** Reuse the adaptive launcher artwork, removing the padding reserved for its system mask. */
@Composable
internal fun LomioMark(modifier: Modifier) {
  Box(modifier.clip(RoundedCornerShape(27)).background(Color(0xFF050407))) {
    Image(
      painter = painterResource(R.drawable.ic_launcher_foreground),
      contentDescription = null,
      modifier = Modifier.fillMaxSize().scale(1.46f),
    )
  }
}
