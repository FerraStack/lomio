package dev.lomio.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lomio.R
import dev.lomio.domain.UiTextFile
import dev.lomio.ui.components.Format

/** A text file waiting to be sent, as the composer shows it. */
data class ComposerFile(val id: String, val name: String, val sizeBytes: Long, val truncated: Boolean = false)

/**
 * The preview and edit of a waiting file: [editor] holds the text the model reads, as the user has it
 * (kept by the view model, not in saved state), and [error] says why the last save was refused (the
 * dialog stays open with it).
 */
data class ComposerFileEdit(
  val id: String,
  val name: String,
  val sizeBytes: Long,
  val truncated: Boolean,
  val editor: TextFieldState,
  val error: String? = null,
)

internal val FileChipShape = RoundedCornerShape(12.dp)

/** Name and size of a file, and that only its beginning goes to the model when it was cut. */
@Composable
private fun FileLabel(name: String, sizeBytes: Long, truncated: Boolean, modifier: Modifier = Modifier) {
  val size = Format.bytes(sizeBytes, LocalConfiguration.current.locales[0])
  Column(modifier) {
    Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
    Text(
      if (truncated) stringResource(R.string.file_chip_truncated, size) else size,
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

/** The chip of a file on a sent message. */
@Composable
internal fun MessageFileChip(file: UiTextFile, modifier: Modifier = Modifier) {
  Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = FileChipShape, modifier = modifier) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
      Icon(Icons.Outlined.Description, stringResource(R.string.message_attached_file), Modifier.size(20.dp))
      FileLabel(file.name, file.sizeBytes, file.truncated)
    }
  }
}

/**
 * The files above the message field, each removable, and the state of what is still being read. A
 * file's name and size open its preview and edit ([onOpen]).
 */
@Composable
internal fun ComposerFiles(
  files: List<ComposerFile>,
  reading: Boolean,
  tooLong: Boolean,
  onRemove: (String) -> Unit,
  onCancelReading: () -> Unit,
  onOpen: (String) -> Unit,
) {
  Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
    // Bounded, so four files can't push the message field off a short (landscape) window.
    Column(
      verticalArrangement = Arrangement.spacedBy(4.dp),
      modifier = Modifier.heightIn(max = 176.dp).verticalScroll(rememberScrollState()).testTag("composer_files"),
    ) {
      files.forEach { file ->
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = FileChipShape, modifier = Modifier.fillMaxWidth()) {
          Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
            Icon(Icons.Outlined.Description, null, Modifier.size(20.dp))
            FileLabel(
              file.name,
              file.sizeBytes,
              file.truncated,
              Modifier
                .weight(1f)
                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.chat_edit_file)) { onOpen(file.id) }
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .testTag("composer_file_label"),
            )
            IconButton(onClick = { onRemove(file.id) }) {
              Icon(Icons.Outlined.Close, stringResource(R.string.chat_remove_file, file.name), Modifier.size(18.dp))
            }
          }
        }
      }
    }
    if (reading) {
      Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 12.dp)) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(
          stringResource(R.string.file_reading),
          style = MaterialTheme.typography.labelMedium,
          modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        IconButton(onClick = onCancelReading) {
          Icon(Icons.Outlined.Close, stringResource(R.string.action_cancel), Modifier.size(18.dp))
        }
      }
    }
    val note =
      when {
        tooLong -> stringResource(R.string.files_too_long)
        files.any { it.truncated } -> stringResource(R.string.file_truncated_status)
        else -> null
      }
    note?.let {
      Text(
        it,
        style = MaterialTheme.typography.labelMedium,
        color = if (tooLong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp).testTag("files_note"),
      )
    }
  }
}

/**
 * The preview and edit of a waiting file: its text in an editable field, which is what the model
 * reads. Save is off while the text is blank. Cancel, or tapping outside, keeps the file as it was.
 */
@Composable
internal fun FileEditDialog(edit: ComposerFileEdit, onSave: (String) -> Unit, onDismiss: () -> Unit) {
  val value = edit.editor
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.chat_edit_file)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FileLabel(edit.name, edit.sizeBytes, edit.truncated)
        Text(
          stringResource(R.string.file_edit_hint),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
          state = value,
          lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 6, maxHeightInLines = 12),
          supportingText = edit.error?.let { error -> { Text(error, color = MaterialTheme.colorScheme.error) } },
          modifier = Modifier.fillMaxWidth().testTag("file_edit_text"),
        )
      }
    },
    confirmButton = {
      TextButton(enabled = value.text.isNotBlank(), onClick = { onSave(value.text.toString()) }) {
        Text(stringResource(R.string.action_save))
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
  )
}
