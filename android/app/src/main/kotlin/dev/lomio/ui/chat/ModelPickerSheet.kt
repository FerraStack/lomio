package dev.lomio.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.lomio.R
import dev.lomio.ui.components.Format

/** Search only files on the device. Filtering never starts a download or changes the active model. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(
  models: List<PickerModel>,
  onPick: (String) -> Unit,
  onManage: () -> Unit,
  onDismiss: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val keyboard = LocalSoftwareKeyboardController.current
  var query by rememberSaveable { mutableStateOf("") }
  val searchable = models.size >= 6 || query.isNotEmpty()
  val results = remember(models, query) {
    val term = query.trim()
    models.filter { term.isBlank() || it.name.contains(term, true) || it.quant.orEmpty().contains(term, true) }
      .sortedByDescending { it.loaded }
  }
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
  ) {
    // Keep the list tall while filtering so typing doesn't move the search field.
    Column(if (searchable) Modifier.fillMaxHeight(0.88f) else Modifier) {
      LazyColumn(
        modifier = Modifier.fillMaxWidth().weight(1f, fill = searchable).testTag("chat_picker_models"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        item("heading") {
          Text(
            stringResource(R.string.chat_picker_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp).semantics { heading() },
          )
        }
        if (searchable) {
          item("search") {
            OutlinedTextField(
              value = query,
              onValueChange = { query = it },
              singleLine = true,
              placeholder = { Text(stringResource(R.string.chat_picker_search)) },
              leadingIcon = { Icon(Icons.Outlined.Search, null) },
              trailingIcon = if (query.isEmpty()) null else {
                { IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, stringResource(R.string.search_clear)) } }
              },
              keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
              keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
              shape = RoundedCornerShape(16.dp),
              modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("chat_picker_search"),
            )
          }
        }
        if (results.isEmpty()) {
          item("empty") {
            Text(
              stringResource(if (models.isEmpty()) R.string.chat_picker_empty else R.string.chat_picker_no_match),
              modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
              color = colors.onSurfaceVariant,
            )
          }
        }
        items(results, key = { "model-${it.id}" }) { model ->
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(14.dp))
              .then(if (model.loaded) Modifier.background(colors.secondaryContainer) else Modifier)
              .clickable(role = Role.Button) { onPick(model.id) }
              .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 10.dp),
          ) {
            val primary = if (model.loaded) colors.onSecondaryContainer else colors.onSurface
            val secondary = if (model.loaded) colors.onSecondaryContainer else colors.onSurfaceVariant
            Icon(if (model.loaded) Icons.Outlined.CheckCircle else Icons.Outlined.Memory, null, Modifier.size(21.dp), tint = secondary)
            Column(Modifier.weight(1f)) {
              Text(model.name, style = MaterialTheme.typography.titleMedium, color = primary)
              val details = listOfNotNull(
                stringResource(R.string.chat_picker_loaded).takeIf { model.loaded },
                model.quant?.takeIf { it.isNotBlank() },
                Format.bytes(model.sizeBytes),
                stringResource(R.string.vision_badge).takeIf { model.vision },
              )
              Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = secondary)
            }
          }
        }
      }
      HorizontalDivider(Modifier.padding(top = 8.dp), color = colors.outlineVariant)
      TextButton(onClick = onManage, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(stringResource(R.string.chat_manage_models))
      }
    }
  }
}
