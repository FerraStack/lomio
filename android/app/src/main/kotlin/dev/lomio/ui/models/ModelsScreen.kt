package dev.lomio.ui.models

import dev.lomio.ui.components.DrawerMenuButton
import dev.lomio.ui.components.WindowWidths
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints

import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.WarningAmber
import dev.lomio.ui.components.InfoChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lomio.data.db.ModelState
import dev.lomio.domain.Fit
import dev.lomio.ui.components.Format
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.lomio.R
import dev.lomio.data.download.DownloadRunner

data class ModelCardState(
  val id: String,
  val name: String,
  val subtitle: String,
  val quant: String? = null,
  val sizeBytes: Long = 0,
  val params: Long? = null,
  val contextLength: Int? = null,
  val arch: String? = null,
  val layers: Int? = null,
  val filePath: String? = null,
  val state: ModelState = ModelState.READY,
  val bytesDone: Long = 0,
  val error: String? = null,
  val loaded: Boolean = false,
  val loading: Boolean = false,
  val fit: Fit? = null,
  /** Comes with a vision projector: can read images. */
  val vision: Boolean = false,
  /** Files the weights are split into (gguf-split); 1 for an ordinary model. */
  val parts: Int = 1,
) {
  val progress: Float
    get() = if (sizeBytes > 0) (bytesDone.toFloat() / sizeBytes).coerceIn(0f, 1f) else 0f
}

data class RecommendedCardState(val model: RecommendedModel, val fit: Fit?, val added: Boolean)

data class ModelsUiState(
  val models: List<ModelCardState> = emptyList(),
  val recommended: List<RecommendedCardState> = emptyList(),
  val message: String? = null,
)

class ModelsActions(
  val onOpenDrawer: () -> Unit = {},
  val onSearchHf: () -> Unit = {},
  val onOpenRepo: (String) -> Unit = {},
  val onDownloadRecommended: (RecommendedModel) -> Unit = {},
  val onImport: () -> Unit = {},
  val onExport: (String) -> Unit = {},
  val onLoad: (String) -> Unit = {},
  val onUnload: () -> Unit = {},
  val onDelete: (String) -> Unit = {},
  val onPause: (String) -> Unit = {},
  val onResume: (String) -> Unit = {},
  val onSettings: (String) -> Unit = {},
  val onMessageShown: () -> Unit = {},
  val onStorage: () -> Unit = {},
  val onPocketPal: (dev.lomio.data.transfer.HubModel) -> Unit = { onOpenRepo(it.repo) },
)

/** Stable handle for the Add model button, whatever language its label is in. */
const val MODELS_ADD_TAG = "models-add"

/** Models screen per RESEARCH.md §9.2. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ModelsScreen(state: ModelsUiState, actions: ModelsActions, modifier: Modifier = Modifier) {
  var fabMenu by remember { mutableStateOf(false) }
  var coding by rememberSaveable { mutableStateOf(false) }
  var importing by rememberSaveable { mutableStateOf(false) }
  if (importing) {
    PocketPalImport(
      onGguf = { importing = false; actions.onImport() },
      onLookup = { importing = false; actions.onPocketPal(it) },
      onClose = { importing = false },
    )
    return
  }
  var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
  state.models.firstOrNull { it.id == deletingId }?.let { m ->
    DeleteModelDialog(m, onConfirm = { deletingId = null; actions.onDelete(m.id) }, onDismiss = { deletingId = null })
  }
  val snackbar = remember { SnackbarHostState() }
  LaunchedEffect(state.message) {
    state.message?.let {
      snackbar.showSnackbar(it)
      actions.onMessageShown()
    }
  }
  // The Add model button lives in the bottom bar, not over the list: Scaffold ends the list's
  // viewport above the button (whatever its height at large text or in a long translation), so a
  // row scrolled into view, whichever one, is never under it.
  Scaffold(
    modifier = modifier,
    snackbarHost = { SnackbarHost(snackbar) },
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.models_title), fontWeight = FontWeight.SemiBold) },
        navigationIcon = { DrawerMenuButton(actions.onOpenDrawer) },
        actions = {
          IconButton(onClick = actions.onSearchHf) { Icon(Icons.Outlined.Search, stringResource(R.string.models_search_hf)) }
          IconButton(onClick = actions.onStorage) { Icon(Icons.Outlined.Storage, stringResource(R.string.models_storage)) }
        },
      )
    },
    bottomBar = {
      // The footer row reserves the space; the button and its menu share one wrap-content anchor,
      // so the popup opens beside the button, not the full-width footer.
      Box(
        contentAlignment = Alignment.CenterEnd,
        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
      ) {
        Box {
          DropdownMenu(expanded = fabMenu, onDismissRequest = { fabMenu = false }) {
            DropdownMenuItem(
              text = { Text(stringResource(R.string.models_search_hf)) },
              leadingIcon = { Icon(Icons.Outlined.Search, null) },
              onClick = { fabMenu = false; actions.onSearchHf() },
            )
            DropdownMenuItem(
              text = { Text(stringResource(R.string.models_import)) },
              leadingIcon = { Icon(Icons.Outlined.FileOpen, null) },
              onClick = { fabMenu = false; actions.onImport() },
            )
            DropdownMenuItem(
              text = { Text(stringResource(R.string.pocket_import)) },
              leadingIcon = { Icon(Icons.Outlined.Download, null) },
              onClick = { fabMenu = false; importing = true },
            )
          }
          val addModelLabel = stringResource(R.string.models_add)
          ExtendedFloatingActionButton(
            onClick = { fabMenu = true },
            icon = { Icon(Icons.Outlined.Add, null) },
            text = { Text(addModelLabel) },
            modifier = Modifier.testTag(MODELS_ADD_TAG).semantics { contentDescription = addModelLabel },
          )
        }
      }
    },
  ) { padding ->
    BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
    // Centered column on wide screens; the whole width still scrolls.
    val side = maxOf(16.dp, (maxWidth - WindowWidths.Readable) / 2)
    LazyColumn(
      contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = 16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
      modifier = Modifier.fillMaxSize(),
    ) {
      item {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          SectionTitle(stringResource(R.string.models_on_device))
          Spacer(Modifier.weight(1f))
          val readyBytes = state.models.filter { it.state == ModelState.READY }.sumOf { it.sizeBytes.coerceAtLeast(0L) }
          if (readyBytes > 0L) {
            Text(
              Format.bytes(readyBytes), color = MaterialTheme.colorScheme.onSurfaceVariant,
              style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp),
            )
          }
        }
      }
      if (state.models.isEmpty()) {
        item {
          Text(
            stringResource(R.string.models_empty),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
      items(state.models, key = { it.id }) { ModelCard(it, actions, onDeleteReady = { id -> deletingId = id }) }
      if (state.recommended.isNotEmpty()) {
        val hasCoding = state.recommended.any { it.model.coding }
        val showCoding = hasCoding && (coding || state.recommended.all { it.model.coding })
        item {
          Column {
            SectionTitle(stringResource(R.string.models_recommended))
            if (hasCoding && state.recommended.any { !it.model.coding }) {
              FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !showCoding, onClick = { coding = false }, label = { Text(stringResource(R.string.models_general)) })
                FilterChip(selected = showCoding, onClick = { coding = true }, label = { Text(stringResource(R.string.models_coding)) })
              }
            }
            if (showCoding) Text(
              stringResource(R.string.models_coding_note),
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              style = MaterialTheme.typography.bodyMedium,
            )
          }
        }
        items(state.recommended.filter { it.model.coding == showCoding }, key = { it.model.repo + "/" + it.model.file }) {
          RecommendedCard(it, actions)
        }
      }
    }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecommendedCard(card: RecommendedCardState, actions: ModelsActions) {
  val r = card.model
  OutlinedCard(Modifier.fillMaxWidth().clickable { actions.onOpenRepo(r.repo) }) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Column {
        Text(r.title, style = MaterialTheme.typography.titleMedium)
        Text(r.repo, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      Text(recommendedNote(r), style = MaterialTheme.typography.bodyMedium)
      // Centred: the vision badge is shorter than a chip, and beside one it would sit at the top of the line.
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
      ) {
        listOf(
          tierLabel(r.tier),
          stringResource(R.string.rec_min_ram, r.minRamGb),
          r.quant,
          Format.bytes(r.totalBytes),
        ).forEach { InfoChip(it) }
        if (r.vision) VisionBadge()
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        FitHint(card.fit, Modifier.weight(1f))
        if (card.added) {
          OutlinedButton(onClick = {}, enabled = false) { Text(stringResource(R.string.state_added)) }
        } else {
          Button(onClick = { actions.onDownloadRecommended(r) }) {
            Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.action_download))
          }
        }
      }
    }
  }
}

/** The catalog's note in the user's language (English when the catalog has none for it). */
@Composable
fun recommendedNote(r: RecommendedModel): String = r.note(LocalConfiguration.current.locales[0].language)

@Composable
private fun tierLabel(tier: ModelTier): String =
  stringResource(
    when (tier) {
      ModelTier.TINY -> R.string.rec_tier_tiny
      ModelTier.SMALL -> R.string.rec_tier_small
      ModelTier.MEDIUM -> R.string.rec_tier_medium
    }
  )

/** "Fits your device" / "Tight on memory" / "May not fit" from the memory estimate. */
@Composable
fun FitHint(fit: Fit?, modifier: Modifier = Modifier) {
  if (fit == null) {
    Spacer(modifier)
    return
  }
  val (text, color, icon) =
    when (fit) {
      Fit.FITS -> Triple(stringResource(R.string.fit_fits), MaterialTheme.colorScheme.primary, Icons.Outlined.CheckCircle)
      Fit.TIGHT -> Triple(stringResource(R.string.fit_tight), MaterialTheme.colorScheme.tertiary, Icons.Outlined.WarningAmber)
      Fit.WONT_FIT -> Triple(stringResource(R.string.fit_wont_fit), MaterialTheme.colorScheme.error, Icons.Outlined.WarningAmber)
    }
  Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    Icon(icon, null, Modifier.size(16.dp), tint = color)
    Spacer(Modifier.size(6.dp))
    Text(text, style = MaterialTheme.typography.labelMedium, color = color)
  }
}

/** Small "Vision" pill for models that can read images. */
@Composable
fun VisionBadge(modifier: Modifier = Modifier) {
  val visionDescription = stringResource(R.string.vision_badge_a11y)
  Surface(
    color = MaterialTheme.colorScheme.tertiaryContainer,
    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    shape = RoundedCornerShape(50),
    modifier = modifier.semantics(mergeDescendants = true) { contentDescription = visionDescription },
  ) {
    Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
      Icon(Icons.Outlined.Image, null, Modifier.size(14.dp))
      Spacer(Modifier.size(4.dp))
      Text(stringResource(R.string.vision_badge), style = MaterialTheme.typography.labelSmall)
    }
  }
}

@Composable
private fun SectionTitle(text: String) {
  Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
}

/** Deleting a downloaded model removes up to tens of GB from the phone: ask first. */
@Composable
private fun DeleteModelDialog(m: ModelCardState, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.storage_delete_title, m.name)) },
    text = {
      Text(
        listOfNotNull(
            stringResource(R.string.storage_delete_frees, Format.bytes(m.sizeBytes)),
            if (m.loaded) stringResource(R.string.storage_delete_unloaded) else null,
            stringResource(R.string.storage_delete_keep_chats),
          )
          .joinToString(" ")
      )
    },
    confirmButton = {
      TextButton(onClick = onConfirm) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.storage_keep)) } },
  )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelCard(m: ModelCardState, actions: ModelsActions, onDeleteReady: ((String) -> Unit)? = null) {
  var expanded by rememberSaveable(m.id) { mutableStateOf(false) }
  val scheme = MaterialTheme.colorScheme
  val active = m.loaded && m.state == ModelState.READY
  OutlinedCard(
    onClick = { expanded = !expanded },
    shape = RoundedCornerShape(20.dp),
    modifier = Modifier.fillMaxWidth(),
    colors = CardDefaults.outlinedCardColors(
      containerColor = if (active) scheme.surfaceContainer else scheme.surfaceContainerLow,
    ),
    border = BorderStroke(1.dp, if (active) scheme.primary else scheme.outlineVariant.copy(alpha = 0.4f)),
  ) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (active) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
          ) {
            Icon(Icons.Outlined.CheckCircle, null, Modifier.size(16.dp), tint = scheme.primary)
            Text(stringResource(R.string.chat_picker_loaded), color = scheme.primary, style = MaterialTheme.typography.labelMedium)
          }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(
            m.name,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
          )
          if (m.vision) {
            Spacer(Modifier.size(8.dp))
            VisionBadge()
          }
          Spacer(Modifier.size(6.dp))
          Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.size(20.dp), tint = scheme.onSurfaceVariant)
        }
        Text(m.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOfNotNull(
            Format.params(m.params),
            m.quant,
            Format.bytes(m.sizeBytes),
            if (m.parts > 1) pluralStringResource(R.plurals.model_parts, m.parts, m.parts) else null,
            Format.context(m.contextLength)?.let { stringResource(R.string.models_ctx_chip, it) },
          )
          .forEach { InfoChip(it) }
      }
      if (m.fit == Fit.WONT_FIT || m.fit == Fit.TIGHT) FitHint(m.fit)
      when (m.state) {
        ModelState.QUEUED, ModelState.DOWNLOADING, ModelState.PAUSED -> {
          if (m.state == ModelState.QUEUED && m.bytesDone == 0L) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
          } else {
            LinearProgressIndicator(progress = { m.progress }, modifier = Modifier.fillMaxWidth())
          }
          // Text on its own line and the buttons under it: beside them the text was squeezed into a
          // narrow column (wrapping every few characters with large text or a long translation).
          Column {
            Text(
              when (m.state) {
                ModelState.QUEUED ->
                  if (m.error != null) stringResource(R.string.models_waiting, Format.bytes(m.bytesDone), Format.bytes(m.sizeBytes))
                  else stringResource(R.string.models_queued)
                else ->
                  stringResource(
                    if (m.state == ModelState.PAUSED) R.string.models_progress_paused else R.string.models_progress,
                    (m.progress * 100).toInt(),
                    Format.bytes(m.bytesDone),
                    Format.bytes(m.sizeBytes),
                  )
              },
              style = MaterialTheme.typography.labelMedium,
              modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
              if (m.state != ModelState.PAUSED) TextButton(onClick = { actions.onPause(m.id) }) { Text(stringResource(R.string.action_pause)) }
              else TextButton(onClick = { actions.onResume(m.id) }) { Text(stringResource(R.string.action_resume)) }
              TextButton(onClick = { actions.onDelete(m.id) }) { Text(stringResource(R.string.action_cancel)) }
            }
          }
          m.error?.takeIf { m.state != ModelState.PAUSED }?.let { raw ->
            val note = if (raw == DownloadRunner.NO_NOTIFICATION) stringResource(R.string.dl_no_notification) else raw
            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
        ModelState.ERROR -> {
          Text(m.error ?: stringResource(R.string.models_download_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
          Row {
            TextButton(onClick = { actions.onResume(m.id) }) { Text(stringResource(R.string.action_retry)) }
            TextButton(onClick = { actions.onDelete(m.id) }) { Text(stringResource(R.string.action_remove)) }
          }
        }
        ModelState.READY ->
          Row(verticalAlignment = Alignment.CenterVertically) {
            when {
              m.loading -> OutlinedButton(onClick = {}, enabled = false) { Text(stringResource(R.string.state_loading)) }
              m.loaded -> OutlinedButton(onClick = actions.onUnload, shape = RoundedCornerShape(13.dp)) {
                Text(stringResource(R.string.action_unload))
              }
              else -> Button(onClick = { actions.onLoad(m.id) }, shape = RoundedCornerShape(13.dp)) {
                Text(stringResource(R.string.action_load))
              }
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { actions.onSettings(m.id) }) { Icon(Icons.Outlined.Tune, stringResource(R.string.models_settings_named, m.name)) }
            IconButton(onClick = { onDeleteReady?.invoke(m.id) ?: actions.onDelete(m.id) }) {
              Icon(Icons.Outlined.Delete, stringResource(R.string.models_delete_named, m.name))
            }
          }
        ModelState.REMOTE -> Unit
      }
      if (expanded) {
        Column {
          if (m.state == ModelState.READY && m.filePath != null) {
            OutlinedButton(onClick = { actions.onExport(m.id) }, modifier = Modifier.fillMaxWidth()) {
              Text(stringResource(R.string.gguf_export))
            }
            Spacer(Modifier.size(8.dp))
          }
          listOfNotNull(
              m.arch?.let { stringResource(R.string.models_arch, it) },
              m.layers?.let { stringResource(R.string.models_layers, it) },
              m.contextLength?.let { stringResource(R.string.models_trained_ctx, it) },
              m.filePath?.let { stringResource(R.string.models_file, it) },
            )
            .forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
      }
    }
  }
}
