package dev.lomio.ui.drawer

import dev.lomio.ui.components.LocalPermanentDrawer
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.width

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.outlined.FileDownload
import dev.lomio.ui.ExportFormat
import dev.lomio.ui.components.ExportFormatDialog
import androidx.compose.ui.draw.clip
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Button
import dev.lomio.ui.components.LomioMark
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lomio.data.db.ConversationSummary
import dev.lomio.domain.HistoryBucket
import dev.lomio.ui.chat.TextInputDialog
import androidx.compose.ui.res.stringResource
import dev.lomio.R
import androidx.annotation.StringRes
import dev.lomio.ui.components.chatTitle
import dev.lomio.ui.components.title

enum class Destination(@StringRes val label: Int, val icon: ImageVector) {
  CHAT(R.string.nav_chat, Icons.Outlined.ChatBubbleOutline),
  MODELS(R.string.nav_models, Icons.Outlined.Inventory2),
  BENCHMARK(R.string.nav_benchmark, Icons.Outlined.Speed),
  SETTINGS(R.string.nav_settings, Icons.Outlined.Settings),
  ABOUT(R.string.nav_about, Icons.Outlined.Info),
}

class DrawerActions(
  val onNewChat: () -> Unit = {},
  val onNavigate: (Destination) -> Unit = {},
  val onOpenChat: (String) -> Unit = {},
  val onSearch: (String) -> Unit = {},
  val onPin: (String, Boolean) -> Unit = { _, _ -> },
  val onRename: (String, String) -> Unit = { _, _ -> },
  val onDelete: (String) -> Unit = {},
  /** Opens the message search results for the query. */
  val onOpenSearch: (String) -> Unit = {},
  val onExport: (id: String, title: String, format: ExportFormat) -> Unit = { _, _, _ -> },
)

/** Drawer per RESEARCH.md §9.0: new chat, destinations, searchable date-grouped history. */
@Composable
fun DrawerContent(
  current: Destination,
  currentChatId: String?,
  query: String,
  history: List<Pair<HistoryBucket, List<ConversationSummary>>>,
  actions: DrawerActions,
) {
  var renaming by remember { mutableStateOf<ConversationSummary?>(null) }
  var deleting by remember { mutableStateOf<ConversationSummary?>(null) }
  var exporting by remember { mutableStateOf<ConversationSummary?>(null) }
  DrawerSheet {
    // While a query is typed the drawer is a search view: the field comes first and the hits
    // right below it, so the query and a selectable result stay visible together even when the
    // IME leaves a short viewport (landscape). The field's clear button (or opening a hit) brings
    // the navigation back.
    val searching = query.isNotBlank()
    // Entering or leaving the search view removes or inserts the navigation above the field. A lazy
    // list keeps its first visible item anchored by key, but when that item is itself removed (a
    // destination scrolled to the top) it falls back to the old index, which now points below the
    // field and the clear control; leaving inserts the navigation above the anchored field. Either
    // way the viewport must start at the top of the new layout: the field, the clear control, the
    // message-search action and the first hit.
    val listState = rememberLazyListState()
    // A focused search field asks the list to scroll it into view whenever its text or the layout
    // changes, which after the reset above would push the navigation offscreen again (and keep the
    // keyboard up over a short viewport). Leaving the search view therefore ends the field's focus and
    // the keyboard first; only then does the list go back to the top.
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val endSearch: () -> Unit = {
      focus.clearFocus(force = true)
      keyboard?.hide()
      actions.onSearch("")
    }
    var wasSearching by remember { mutableStateOf(searching) }
    LaunchedEffect(searching) {
      if (wasSearching != searching) {
        if (!searching) {
          focus.clearFocus(force = true)
          keyboard?.hide()
        }
        listState.scrollToItem(0)
      }
      wasSearching = searching
    }
    LazyColumn(state = listState, modifier = Modifier.imePadding().padding(horizontal = 12.dp).testTag("drawer_viewport")) {
      if (!searching) {
        item(key = "new-chat") {
          Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            LomioMark(Modifier.size(44.dp))
            Spacer(Modifier.size(12.dp))
            Button(onClick = actions.onNewChat, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f)) {
              Icon(Icons.Outlined.Add, null)
              Spacer(Modifier.size(8.dp))
              Text(stringResource(R.string.chat_new))
            }
          }
        }
        items(Destination.entries, key = { "destination-${it.name}" }) { d ->
          NavigationDrawerItem(
            label = { Text(stringResource(d.label)) },
            icon = { Icon(d.icon, null) },
            shape = RoundedCornerShape(14.dp),
            selected = d == current,
            onClick = { actions.onNavigate(d) },
          )
        }
      }
      item(key = "search-field") {
        Column {
          if (!searching) HorizontalDivider(Modifier.padding(vertical = 8.dp))
          OutlinedTextField(
            value = query,
            onValueChange = actions.onSearch,
            placeholder = { Text(stringResource(R.string.drawer_search_chats)) },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            // The way out of the search view: an empty query brings the navigation back.
            trailingIcon = {
              if (query.isNotEmpty()) {
                IconButton(onClick = endSearch) { Icon(Icons.Outlined.Close, stringResource(R.string.search_clear)) }
              }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { if (query.isNotBlank()) actions.onOpenSearch(query) }),
            modifier = Modifier.fillMaxWidth().testTag("drawer_search_input"),
          )
        }
      }
      // Right under the field, before any number of hits.
      if (searching) {
        item(key = "search-messages") {
          NavigationDrawerItem(
            label = { Text(stringResource(R.string.drawer_search_messages_for, query.trim()), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            icon = { Icon(Icons.AutoMirrored.Outlined.ManageSearch, null) },
            selected = false,
            onClick = { actions.onOpenSearch(query) },
          )
        }
      }
      if (history.isEmpty()) {
        item {
          Text(
            if (query.isBlank()) stringResource(R.string.drawer_no_chats) else stringResource(R.string.drawer_no_chats_match, query.trim()),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
          )
        }
      }
      history.forEach { (bucket, items) ->
        // The hits of a search are one list: date headings would push the first hit under the keyboard
        // of a short landscape window (the viewport above it holds the field, the message-search row
        // and one hit, no more).
        if (!searching) {
          item(key = "h-${bucket.name}") {
            Text(
              bucket.title(),
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
            )
          }
        }
        items(items, key = { it.id }) { c ->
          HistoryRow(
            c,
            selected = c.id == currentChatId && current == Destination.CHAT,
            actions = actions,
            // Opening a hit ends the search: the query would otherwise hide the navigation for good.
            onOpen = {
              if (searching) endSearch()
              actions.onOpenChat(c.id)
            },
            onRename = { renaming = c },
            onDelete = { deleting = c },
            onExport = { exporting = c },
          )
        }
      }
    }
  }
  exporting?.let { c ->
    ExportFormatDialog(
      stringResource(R.string.drawer_export_named, chatTitle(c.title)),
      onPick = {
        exporting = null
        actions.onExport(c.id, c.title, it)
      },
      onDismiss = { exporting = null },
    )
  }
  deleting?.let { c ->
    AlertDialog(
      onDismissRequest = { deleting = null },
      title = { Text(stringResource(R.string.drawer_delete_title)) },
      text = { Text(stringResource(R.string.drawer_delete_body, chatTitle(c.title))) },
      confirmButton = {
        TextButton(onClick = { deleting = null; actions.onDelete(c.id) }) {
          Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
    )
  }
  renaming?.let { c ->
    TextInputDialog(stringResource(R.string.chat_rename_title), c.title, singleLine = true, onDismiss = { renaming = null }) {
      actions.onRename(c.id, it)
      renaming = null
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryRow(
  c: ConversationSummary,
  selected: Boolean,
  actions: DrawerActions,
  onOpen: () -> Unit,
  onRename: () -> Unit,
  onDelete: () -> Unit,
  onExport: () -> Unit,
) {
  var menu by remember { mutableStateOf(false) }
  Box {
    Surface(
      color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0f),
      shape = RoundedCornerShape(14.dp),
      modifier =
        Modifier.fillMaxWidth()
          .clip(RoundedCornerShape(14.dp))
          .combinedClickable(
            onClick = onOpen,
            onLongClick = { menu = true },
            onLongClickLabel = stringResource(R.string.drawer_chat_options),
          ),
    ) {
      Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (c.pinned) {
          Icon(Icons.Outlined.PushPin, stringResource(R.string.drawer_pinned), Modifier.size(14.dp))
          Spacer(Modifier.size(8.dp))
        }
        Text(
          chatTitle(c.title),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          style = MaterialTheme.typography.bodyLarge,
          modifier = Modifier.weight(1f).padding(vertical = 12.dp),
        )
        // The long press stays; this button shows a sighted user that the row has options (pin,
        // rename, export, delete) and opens the same menu.
        IconButton(onClick = { menu = true }) {
          Icon(Icons.Outlined.MoreVert, stringResource(R.string.drawer_chat_options), Modifier.size(20.dp))
        }
      }
    }
    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
      DropdownMenuItem(
        text = { Text(stringResource(if (c.pinned) R.string.drawer_unpin else R.string.drawer_pin)) },
        leadingIcon = { Icon(Icons.Outlined.PushPin, null) },
        onClick = { menu = false; actions.onPin(c.id, !c.pinned) },
      )
      DropdownMenuItem(
        text = { Text(stringResource(R.string.action_rename)) },
        leadingIcon = { Icon(Icons.Outlined.Edit, null) },
        onClick = { menu = false; onRename() },
      )
      DropdownMenuItem(
        text = { Text(stringResource(R.string.action_export)) },
        leadingIcon = { Icon(Icons.Outlined.FileDownload, null) },
        onClick = { menu = false; onExport() },
      )
      DropdownMenuItem(
        text = { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) },
        leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) },
        onClick = { menu = false; onDelete() },
      )
    }
  }
}

/** Modal sheet on phones, permanent sheet beside the content on large screens. */
@Composable
private fun DrawerSheet(content: @Composable ColumnScope.() -> Unit) {
  if (LocalPermanentDrawer.current) {
    PermanentDrawerSheet(Modifier.width(320.dp), content = content)
  } else {
    ModalDrawerSheet(content = content)
  }
}
