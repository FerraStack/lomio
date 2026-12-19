package dev.lomio.ui.settings

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.lomio.R
import dev.lomio.data.settings.AppSettings
import dev.lomio.data.settings.Palette
import dev.lomio.ui.theme.resolveDarkTheme
import dev.lomio.ui.theme.scheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PaletteChoices(settings: AppSettings, onChange: ((AppSettings) -> AppSettings) -> Unit) {
  val dark = resolveDarkTheme(settings.theme, isSystemInDarkTheme())
  val wallpaper = settings.dynamicColor && Build.VERSION.SDK_INT >= 31
  Text(stringResource(R.string.theme_palette), style = MaterialTheme.typography.bodyLarge)
  FlowRow(
    Modifier.fillMaxWidth().selectableGroup().padding(vertical = 4.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
    maxItemsInEachRow = 2,
  ) {
    Palette.entries.forEach { palette ->
      val scheme = palette.scheme(dark)
      val selected = !wallpaper && settings.palette == palette
      val shape = RoundedCornerShape(16.dp)
      Row(
        Modifier.weight(1f).heightIn(min = 52.dp).clip(shape)
          .background(scheme.surfaceContainerLow)
          .border(if (selected) 2.dp else 1.dp, if (selected) scheme.primary else scheme.outlineVariant, shape)
          .selectable(selected, role = Role.RadioButton) { onChange { it.copy(palette = palette, dynamicColor = false) } }
          .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(Modifier.size(24.dp).background(scheme.primary, CircleShape), contentAlignment = Alignment.Center) {
          if (selected) Icon(Icons.Filled.Check, null, Modifier.size(16.dp), tint = scheme.onPrimary)
        }
        val name = when (palette) {
          Palette.LAGOON -> R.string.theme_lagoon
          Palette.IRIS -> R.string.theme_iris
          Palette.EMBER -> R.string.theme_ember
          Palette.GROVE -> R.string.theme_grove
        }
        Text(stringResource(name), color = scheme.onSurface, style = MaterialTheme.typography.labelLarge)
      }
    }
  }
}
