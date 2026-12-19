package dev.lomio.ui.models

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
  var value by remember { mutableStateOf("") }
  var targets by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
  var reading by remember { mutableStateOf(false) }
  var error by rememberSaveable { mutableStateOf(false) }
  val pickPal = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null && uri.scheme == "content") {
      scope.launch {
        reading = true
        val found = withContext(Dispatchers.IO) {
          runCatching { resolver.openInputStream(uri)?.use(PocketPalModels::read) }.getOrNull().orEmpty()
        }
        targets = ArrayList(found.map { it.label })
        error = found.isEmpty()
        reading = false
      }
    }
  }
  val target = remember(value) { PocketPalModels.reference(value) }
  AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.pocket_import)) },
    text = {
      Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
    },
    confirmButton = {
      TextButton(enabled = target != null, onClick = { target?.let(onLookup) }) { Text(stringResource(R.string.pocket_find)) }
    },
    dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_cancel)) } },
  )
}
