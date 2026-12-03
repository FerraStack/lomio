package dev.lomio.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * A read-only fact tag ("Q4_K_M", "1.28 GB"). Looks like the outlined assist chip it replaces,
 * but is not a button: an `AssistChip(onClick = {})` ripples, is announced as a button and does
 * nothing.
 */
@Composable
fun InfoChip(text: String, modifier: Modifier = Modifier) {
  Box(
    modifier
      .heightIn(min = 32.dp)
      .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
      .padding(horizontal = 12.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
  }
}
