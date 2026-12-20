package dev.lomio.ui.models

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lomio.R
import dev.lomio.data.ModelRepository
import dev.lomio.data.transfer.ExportPart
import dev.lomio.data.transfer.exportParts
import dev.lomio.data.transfer.writeTo
import dev.lomio.ui.components.Format
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ModelExportState(
  val id: String,
  val parts: List<ExportPart> = emptyList(),
  val saving: Int? = null,
  val copied: Long = 0,
  val saved: Set<Int> = emptySet(),
  val error: Int? = null,
)

/** Lives with ModelsViewModel so that a rotation neither interrupts nor restarts a large copy. */
internal class ModelExport(private val models: ModelRepository, private val scope: CoroutineScope) {
  val state = MutableStateFlow<ModelExportState?>(null)
  private var job: Job? = null

  private suspend fun parts(id: String) = withContext(Dispatchers.IO) {
    exportParts(models.modelsDir, requireNotNull(models.get(id)))
  }

  fun open(id: String) {
    if (job?.isActive == true) return
    state.value = ModelExportState(id)
    job = scope.launch {
      try {
        state.value = ModelExportState(id, parts(id))
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Exception) {
        state.value = ModelExportState(id, error = R.string.gguf_export_unavailable)
      }
    }
  }

  fun close() {
    if (state.value?.saving != null) {
      job?.cancel()
    } else {
      job?.cancel()
      state.value = null
    }
  }

  fun pickerUnavailable() {
    state.update { it?.copy(error = R.string.gguf_export_unavailable) }
  }

  fun save(resolver: ContentResolver, uri: Uri, id: String, index: Int, name: String) {
    if (job?.isActive == true) return
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return pickerUnavailable()
    val original = state.value?.takeIf { it.id == id } ?: ModelExportState(id)
    state.value = original.copy(saving = index, copied = 0, error = null)
    job = scope.launch {
      var complete = false
      try {
        // Re-read the record after the picker. It may have been open during a process restart.
        val files = parts(id)
        val part = files[index]
        check(part.name == name && (original.parts.isEmpty() || original.parts == files))
        state.update { it?.copy(parts = files) }
        withContext(Dispatchers.IO) {
          requireNotNull(resolver.openOutputStream(uri, "wt")).use { output ->
            part.writeTo(output) { bytes -> state.update { it?.copy(copied = bytes) } }
          }
          complete = true
        }
        state.update { it?.copy(saved = it.saved + index) }
      } catch (cancel: CancellationException) {
        state.update { it?.copy(error = R.string.gguf_export_cancelled) }
        throw cancel
      } catch (_: Exception) {
        state.update { it?.copy(error = R.string.gguf_export_failed) }
      } finally {
        // CreateDocument returns a new document. Ask its provider to remove only our unfinished copy.
        if (!complete) withContext(NonCancellable + Dispatchers.IO) {
          runCatching { DocumentsContract.deleteDocument(resolver, uri) }
        }
        state.update { it?.copy(saving = null) }
      }
    }
  }
}

@Composable
internal fun ModelExportHost(export: ModelExport) {
  val state by export.state.collectAsStateWithLifecycle()
  val resolver = LocalContext.current.contentResolver
  var pendingId by rememberSaveable { mutableStateOf<String?>(null) }
  var pendingIndex by rememberSaveable { mutableStateOf(0) }
  var pendingName by rememberSaveable { mutableStateOf("") }
  val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
    val id = pendingId
    pendingId = null
    if (uri != null && id != null) export.save(resolver, uri, id, pendingIndex, pendingName)
  }
  state?.let { current ->
    ModelExportDialog(current, export::close) { i ->
      pendingId = current.id
      pendingIndex = i
      pendingName = current.parts[i].name
      try {
        create.launch(pendingName)
      } catch (_: android.content.ActivityNotFoundException) {
        pendingId = null
        export.pickerUnavailable()
      }
    }
  }
}

@Composable
internal fun ModelExportDialog(state: ModelExportState, close: () -> Unit, save: (Int) -> Unit) {
  val busy = state.saving != null
  AlertDialog(
    onDismissRequest = { if (!busy) close() },
    title = { Text(stringResource(R.string.gguf_export)) },
    text = {
      Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.gguf_export_hint))
        if (state.parts.size > 1) Text(stringResource(R.string.gguf_export_many))
        state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        if (state.parts.isEmpty() && state.error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.parts.forEachIndexed { i, file ->
          val progress = state.saving == i
          if (!busy || progress) {
            OutlinedButton(onClick = { save(i) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
              Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(file.name, style = MaterialTheme.typography.titleSmall)
                val label = when {
                  progress -> stringResource(R.string.gguf_export_progress, Format.bytes(state.copied), Format.bytes(file.bytes))
                  i in state.saved -> stringResource(R.string.gguf_export_saved, Format.bytes(file.bytes))
                  file.projector -> stringResource(R.string.gguf_export_projector, Format.bytes(file.bytes))
                  else -> stringResource(R.string.gguf_export_save, Format.bytes(file.bytes))
                }
                Text(label, style = MaterialTheme.typography.bodySmall)
              }
            }
            if (progress) LinearProgressIndicator(
              progress = { (state.copied.toDouble() / file.bytes).toFloat().coerceIn(0f, 1f) },
              modifier = Modifier.fillMaxWidth(),
            )
          }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = close) {
        Text(stringResource(if (busy) R.string.action_cancel else R.string.action_dismiss))
      }
    },
  )
}
