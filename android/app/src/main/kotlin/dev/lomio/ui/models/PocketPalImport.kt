package dev.lomio.ui.models

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.Button
import androidx.compose.material3.Scaffold
import androidx.compose.ui.Alignment
import dev.lomio.ui.components.listScreenInsets
import dev.lomio.ui.components.readableWidth
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.lomio.R
import dev.lomio.data.transfer.HubModel
import dev.lomio.data.transfer.PocketPalModels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PocketPalImport(onGguf: () -> Unit, onLookup: (HubModel) -> Unit, onClose: () -> Unit) {
  val resolver = LocalContext.current.contentResolver
  val scope = rememberCoroutineScope()
  var value by rememberSaveable { mutableStateOf("") }
  // Large Pal collections can exceed Android’s saved-state transaction limit.
  var targets by remember { mutableStateOf(emptyList<String>()) }
  var reading by remember { mutableStateOf(false) }
  var error by rememberSaveable { mutableStateOf(false) }
  val pickPal = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null && uri.scheme == "content") {
      scope.launch {
        reading = true
        val found = withContext(Dispatchers.IO) {
          runCatching { resolver.openInputStream(uri)?.use(PocketPalModels::read) }.getOrNull().orEmpty()
        }
        targets = found.map { it.label }
        error = found.isEmpty()
        reading = false
      }
    }
  }
  val target = remember(value) { PocketPalModels.reference(value) }
  BackHandler(onBack = onClose)
  Scaffold(contentWindowInsets = listScreenInsets) { insets ->
    Column(Modifier.fillMaxSize().padding(insets).imePadding().readableWidth(600.dp).padding(16.dp)) {
      Text(stringResource(R.string.pocket_import), style = MaterialTheme.typography.headlineSmall)
      Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Text(stringResource(R.string.pocket_files), style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = onGguf, modifier = Modifier.fillMaxWidth()) {
          Text(stringResource(R.string.pocket_gguf))
        }
        Text(stringResource(R.string.pocket_hub), style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(
          onClick = { pickPal.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
          enabled = !reading,
          modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.pocket_pal)) }
        if (reading) CircularProgressIndicator()
        if (error) Text(stringResource(R.string.pocket_bad), color = MaterialTheme.colorScheme.error)
        targets.forEach { label ->
          TextButton(onClick = { PocketPalModels.reference(label)?.let(onLookup) }) { Text(label) }
        }
        OutlinedTextField(
          value, { value = it.take(2048) }, Modifier.fillMaxWidth(),
          label = { Text(stringResource(R.string.pocket_link)) }, placeholder = { Text("owner/repo/model.gguf") },
          isError = value.isNotBlank() && target == null, maxLines = 3,
        )
        if (value.isNotBlank() && target == null) {
          Text(stringResource(R.string.pocket_bad_link), color = MaterialTheme.colorScheme.error)
        }
      }
      Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        TextButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.action_cancel)) }
        Button(enabled = target != null, onClick = { target?.let(onLookup) }, modifier = Modifier.weight(1.5f)) {
          Text(stringResource(R.string.pocket_find))
        }
      }
    }
  }
}
