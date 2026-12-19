package dev.lomio.ui.chat

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import dev.lomio.ui.components.DrawerMenuButton
import dev.lomio.ui.components.readableWidth

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.QuestionAnswer
import androidx.compose.material.icons.outlined.Summarize
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.SideEffect
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.CompareArrows
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.TextField
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import dev.lomio.domain.ShareAction
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lomio.data.db.MessageRole
import dev.lomio.domain.ContextUsage
import dev.lomio.domain.ExitNotice
import dev.lomio.domain.TextFiles
import dev.lomio.domain.UiMessage
import dev.lomio.ui.ExportFormat
import dev.lomio.ui.components.ExportFormatDialog
import kotlinx.coroutines.delay
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateColorAsState
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.SheetState
import dev.lomio.ui.settings.OverridableGenerationControls
import dev.lomio.domain.GenerationSettings
import dev.lomio.ui.components.Format
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import androidx.annotation.StringRes
import dev.lomio.R
import dev.lomio.ui.components.chatTitle
import dev.lomio.ui.settings.InheritedFrom

/** Messages stay at a comfortable reading width on tablets and in landscape. */
private val MessageMaxWidth = 800.dp

enum class ModelStatus { NONE, LOADING, LOADED, FAILED }

data class PickerModel(
  val id: String,
  val name: String,
  val quant: String?,
  val sizeBytes: Long,
  val loaded: Boolean,
  val vision: Boolean = false,
)

data class ChatUiState(
  val conversationId: String? = null,
  val title: String = "New chat",
  val messages: List<UiMessage> = emptyList(),
  /** Context fill after the latest reply; the top bar shows it once the chat nears the limit. */
  val contextUsage: ContextUsage? = null,
  val isGenerating: Boolean = false,
  val modelName: String? = null,
  val modelStatus: ModelStatus = ModelStatus.NONE,
  val downloadedModels: List<PickerModel> = emptyList(),
  val lastModel: PickerModel? = null,
  val showStats: Boolean = true,
  val supportsThinking: Boolean = false,
  /** The loaded model has a vision projector: show the attach-image button. */
  val supportsVision: Boolean = false,
  /** Images picked for the next message (absolute paths). */
  val attachments: List<String> = emptyList(),
  /** Text files picked for the next message. */
  val textFiles: List<ComposerFile> = emptyList(),
  /** The file whose preview and edit is open, if any. */
  val fileEdit: ComposerFileEdit? = null,
  /** A picked file is still being read; Send waits for it. */
  val readingFile: Boolean = false,
  /** The picked files no longer fit the loaded model's context. */
  val filesTooLong: Boolean = false,
  val thinkingEnabled: Boolean = true,
  val systemPrompt: String? = null,
  val crashedModelName: String? = null,
  /** GPU acceleration fell back to the CPU, or was turned off after a crash. */
  val gpuNotice: String? = null,
  /** Why the app's previous run ended (killed for memory, native crash, ANR), until dismissed. */
  val exitNotice: ExitNotice? = null,
  /** Why the last model load failed (shown as a banner until dismissed). */
  val loadError: String? = null,
  val error: String? = null,
  /** A message to scroll to and briefly highlight (opened from search). */
  val scrollToMessageId: String? = null,
  /** Text shared from another app, sitting in the message field as a draft (never sent by itself). Owned by the view model. */
  val sharedDraft: SharedDraft? = null,
  /** What this chat inherits (global, then the loaded model's settings). */
  val genBase: GenerationSettings = GenerationSettings.DEFAULTS,
  /** This chat's own overrides. */
  val gen: GenerationSettings = GenerationSettings(),
)

class ChatActions(
  val onOpenDrawer: () -> Unit = {},
  val onSend: (String) -> Unit = {},
  val onAttach: (List<Uri>) -> Unit = {},
  val onRemoveAttachment: (String) -> Unit = {},
  val onAttachFiles: (List<Uri>) -> Unit = {},
  val onRemoveFile: (id: String) -> Unit = {},
  val onCancelReadingFiles: () -> Unit = {},
  val onOpenFile: (id: String) -> Unit = {},
  val onSaveFile: (id: String, text: String) -> Unit = { _, _ -> },
  val onCloseFile: () -> Unit = {},
  val onStop: () -> Unit = {},
  val onLoadModel: (String) -> Unit = {},
  val onManageModels: () -> Unit = {},
  /** Regenerate the given assistant reply (adds a version). */
  val onRegenerate: (messageId: String) -> Unit = {},
  val onSummarize: () -> Unit = {},
  val onCopy: (String) -> Unit = {},
  val onShare: (String) -> Unit = {},
  /** Both writes below carry the chat the dialog was opened in; the receiver drops them if another chat is open now. */
  val onDeleteMessage: (conversationId: String, messageId: String) -> Unit = { _, _ -> },
  /** Show the previous (-1) or next (+1) version of a message. */
  val onStepVersion: (messageId: String, step: Int) -> Unit = { _, _ -> },
  val onEdit: (messageId: String, text: String) -> Unit = { _, _ -> },
  val onToggleThinking: () -> Unit = {},
  val onRename: (conversationId: String, title: String) -> Unit = { _, _ -> },
  val onSetSystemPrompt: (conversationId: String, prompt: String) -> Unit = { _, _ -> },
  val onSetGeneration: (GenerationSettings) -> Unit = {},
  val onSaveGenerationAsModelDefault: () -> Unit = {},
  val onOpenModelSettings: () -> Unit = {},
  val onExport: (ExportFormat) -> Unit = {},
  val onNewChat: () -> Unit = {},
  val onDelete: (conversationId: String) -> Unit = {},
  val onDismissCrash: () -> Unit = {},
  val onDismissGpuNotice: () -> Unit = {},
  val onDismissExitNotice: () -> Unit = {},
  val onExitNoticeShown: () -> Unit = {},
  val onDismissLoadError: () -> Unit = {},
  val onErrorShown: () -> Unit = {},
  val onScrolledToMessage: () -> Unit = {},
)

/** Sentence capitalisation for the message field (the Compose default is none). */
internal val COMPOSER_KEYBOARD_OPTIONS = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
  state: ChatUiState,
  actions: ChatActions,
  modifier: Modifier = Modifier,
  /** Bump to focus the message field and show the keyboard (the "Ask Lomio" tile). */
  focusComposer: Int = 0,
) {
  var showPicker by rememberSaveable { mutableStateOf(false) }
  var showMenu by rememberSaveable { mutableStateOf(false) }
  // "rename" | "system" | "gen" | "context" | "export", tied to the chat it was opened in: after a
  // switch (drawer, shortcut) the dialog and its draft are gone, so Save can never reach another chat.
  var dialogRaw by rememberSaveable { mutableStateOf<Pair<String?, String>?>(null) }
  val dialog = dialogRaw?.takeIf { it.first == state.conversationId }?.second
  LaunchedEffect(state.conversationId) {
    if (dialogRaw != null && dialogRaw?.first != state.conversationId) dialogRaw = null
  }
  var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
  var deleteTitle by rememberSaveable { mutableStateOf("") }
  LaunchedEffect(state.conversationId) {
    if (deleteId != state.conversationId) deleteId = null
  }
  var input by rememberSaveable { mutableStateOf("") }
  var starterFocus by remember { mutableStateOf(0) }
  // The edit target is tied to the chat it was started in; opening another chat drops it.
  var editingRaw by rememberSaveable { mutableStateOf<Pair<String, String>?>(null) }
  val editingId = editingRaw?.takeIf { it.first == state.conversationId }?.second
  LaunchedEffect(state.conversationId) {
    if (editingRaw != null && editingRaw?.first != state.conversationId) {
      editingRaw = null
      input = ""
    }
  }
  // Text another app shared has one owner, the draft in the view model: while there is one the
  // field shows and edits it directly (nothing is copied into `input`), and it is gone once any
  // chat is opened or a message sent.
  val draft = state.sharedDraft
  // Same for the message-delete dialog: it names a message of the chat it was opened in.
  // Only the ids are saved (a message object is not saveable); the message itself is looked up in
  // the chat's messages, so after a rotation the dialog is back, and it is gone if the message is.
  var deletingRaw by rememberSaveable { mutableStateOf<Pair<String?, String>?>(null) }
  val deleting = deletingRaw?.takeIf { it.first == state.conversationId }?.let { (_, id) -> state.messages.firstOrNull { it.id == id } }
  LaunchedEffect(state.conversationId) {
    if (deletingRaw != null && deletingRaw?.first != state.conversationId) deletingRaw = null
  }
  val snackbar = remember { SnackbarHostState() }
  // System Photo Picker: no storage permission; we copy what the user picks.
  val pickImages =
    rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PICK)) { uris ->
      if (uris.isNotEmpty()) actions.onAttach(uris)
    }

  // System document picker: no storage permission. Any type is offered, because providers report many
  // source files as plain binary; what is not text is refused when read.
  val pickFiles =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
      if (uris.isNotEmpty()) actions.onAttachFiles(uris)
    }

  LaunchedEffect(state.error) {
    state.error?.let {
      snackbar.showSnackbar(it)
      actions.onErrorShown()
    }
  }

  // Instruction chips over a shared draft: one is put in front of the text, tapping it again takes it off.
  // The instruction is written in the current language, and the draft remembers it as written.
  val locale = LocalConfiguration.current.locales[0]
  val prompts = ShareAction.entries.associateWith { sharePrompt(it, locale.getDisplayLanguage(locale)) }
  val shareChips =
    draft?.takeIf { state.messages.isEmpty() && editingId == null }?.let { d ->
      ShareChips(d.selected, d.truncated) { tapped -> d.toggle(tapped, prompts.getValue(tapped)) }
    }
  val composerText = draft?.text ?: input

  Scaffold(
    // Move the whole Scaffold (including the snackbar) above the IME. The bottom bar
    // consumes the remaining navigation inset and Scaffold positions the snackbar above it.
    modifier = modifier.imePadding(),
    snackbarHost = { SnackbarHost(snackbar) },
    topBar = {
      TopAppBar(
        navigationIcon = { DrawerMenuButton(actions.onOpenDrawer) },
        title = {
          val statusText = modelStatusText(state.modelStatus)
          Column(
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.Start,
            modifier =
              Modifier.heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button) { showPicker = true }
                .semantics { statusText?.let { stateDescription = it } },
          ) {
            Text(
              chatTitle(state.title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
              maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
              StatusDot(state.modelStatus)
              Spacer(Modifier.size(6.dp))
              Text(
                state.modelName ?: stringResource(R.string.chat_no_model),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // fill = false: a long model name gives way, the chevron stays visible.
                modifier = Modifier.weight(1f, fill = false),
              )
              Icon(Icons.Outlined.ExpandMore, stringResource(R.string.chat_choose_model), Modifier.size(16.dp))
            }
          }
        },
        actions = {
          state.contextUsage?.takeIf { it.nearlyFull }?.let { usage -> ContextMeter(usage) { dialogRaw = state.conversationId to "context" } }
          Box {
            IconButton(onClick = { showMenu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.action_more)) }
            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
              DropdownMenuItem(text = { Text(stringResource(R.string.chat_menu_gen)) }, onClick = { showMenu = false; dialogRaw = state.conversationId to "gen" })
              val canSummarize =
                !state.isGenerating && state.modelStatus == ModelStatus.LOADED && state.messages.any { it.role == MessageRole.ASSISTANT }
              DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_menu_summarize)) },
                enabled = canSummarize,
                onClick = { showMenu = false; dialogRaw = state.conversationId to "context" },
              )
              DropdownMenuItem(text = { Text(stringResource(R.string.chat_menu_system_prompt)) }, onClick = { showMenu = false; dialogRaw = state.conversationId to "system" })
              if (state.modelStatus == ModelStatus.LOADED) {
                DropdownMenuItem(text = { Text(stringResource(R.string.chat_menu_model_settings)) }, onClick = { showMenu = false; actions.onOpenModelSettings() })
              }
              DropdownMenuItem(text = { Text(stringResource(R.string.action_rename)) }, onClick = { showMenu = false; dialogRaw = state.conversationId to "rename" })
              if (state.conversationId != null) {
                DropdownMenuItem(text = { Text(stringResource(R.string.chat_menu_export)) }, onClick = { showMenu = false; dialogRaw = state.conversationId to "export" })
              }
              DropdownMenuItem(text = { Text(stringResource(R.string.chat_new)) }, onClick = { showMenu = false; actions.onNewChat() })
              state.conversationId?.let { id ->
                DropdownMenuItem(
                  text = { Text(stringResource(R.string.action_delete)) },
                  onClick = {
                    showMenu = false
                    deleteTitle = state.title
                    deleteId = id
                  },
                )
              }
            }
          }
        },
      )
    },
    bottomBar = {
      Composer(
        editing = editingId != null,
        onCancelEdit = {
          editingRaw = null
          input = ""
        },
        text = composerText,
        onTextChange = { if (draft != null) draft.text = it else input = it },
        shareChips = shareChips,
        isGenerating = state.isGenerating,
        canSend = state.modelStatus == ModelStatus.LOADED,
        supportsThinking = state.supportsThinking,
        thinkingEnabled = state.thinkingEnabled,
        onToggleThinking = actions.onToggleThinking,
        supportsVision = state.supportsVision,
        attachments = state.attachments,
        onAttach = {
          pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
        onRemoveAttachment = actions.onRemoveAttachment,
        canAttachFiles = state.modelStatus == ModelStatus.LOADED,
        textFiles = state.textFiles,
        readingFile = state.readingFile,
        filesTooLong = state.filesTooLong,
        onAttachFile = { pickFiles.launch(arrayOf("*/*")) },
        onRemoveFile = actions.onRemoveFile,
        onCancelReadingFiles = actions.onCancelReadingFiles,
        onOpenFile = actions.onOpenFile,
        onSend = {
          val id = editingId
          if (id != null) actions.onEdit(id, input) else actions.onSend(composerText)
          // What was typed before a share arrived is not the draft's to delete.
          if (draft == null) input = ""
          editingRaw = null
        },
        onStop = actions.onStop,
        focusRequest = focusComposer + starterFocus,
      )
    },
  ) { padding ->
    Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
      state.crashedModelName?.let {
        WarningBanner(
          stringResource(R.string.chat_crashed, it),
          actions.onDismissCrash,
        )
      }
      state.loadError?.let {
        WarningBanner(it, actions.onDismissLoadError, actionLabel = stringResource(R.string.chat_choose_model), onAction = { showPicker = true })
      }
      state.gpuNotice?.let { WarningBanner(it, actions.onDismissGpuNotice) }
      state.exitNotice?.let {
        // Only a notice that was drawn counts as seen; see ExitNoticeController.markShown.
        LaunchedEffect(it) { actions.onExitNoticeShown() }
        WarningBanner(stringResource(it.messageRes()), actions.onDismissExitNotice, informational = true)
      }
      Box(Modifier.weight(1f).fillMaxWidth()) {
        when {
          state.messages.isEmpty() && state.modelStatus == ModelStatus.LOADING ->
            EmptyState(title = state.modelName?.let { stringResource(R.string.chat_loading_model, it) } ?: stringResource(R.string.chat_loading_model_generic)) { CircularProgressIndicator() }
          state.messages.isEmpty() && state.downloadedModels.isEmpty() ->
            EmptyState(title = stringResource(R.string.chat_empty_no_models)) {
              if (draft != null) DraftKeptNote()
              Button(onClick = actions.onManageModels) {
                Icon(Icons.Outlined.Download, null)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.chat_browse_models))
              }
            }
          state.messages.isEmpty() && state.modelStatus != ModelStatus.LOADED ->
            EmptyState(title = stringResource(if (state.modelStatus == ModelStatus.FAILED) R.string.chat_model_failed else R.string.chat_load_to_chat)) {
              if (draft != null) DraftKeptNote()
              state.lastModel?.let { m ->
                Button(onClick = { actions.onLoadModel(m.id) }) { Text(stringResource(R.string.chat_load_named, m.name)) }
              }
              OutlinedButton(onClick = { showPicker = true }) { Text(stringResource(R.string.chat_choose_another)) }
            }
          state.messages.isEmpty() -> EmptyState(title = stringResource(R.string.chat_empty_prompt)) {
            if (draft == null && editingId == null && input.isEmpty() && !state.isGenerating &&
              !state.readingFile && state.textFiles.isEmpty() && state.attachments.isEmpty()
            ) {
              StarterActions { prompt ->
                // Nothing is sent. Keep the text editable and leave room for the user's example.
                input = prompt + "\n\n"
                starterFocus++
              }
            }
          }
          else ->
            MessageList(
              messages = state.messages,
              showStats = state.showStats,
              isGenerating = state.isGenerating,
              actions = actions,
              onEdit = { m ->
                editingRaw = state.conversationId?.let { it to m.id }
                input = m.content
              },
              onDelete = { deletingRaw = state.conversationId to it.id },
              scrollToId = state.scrollToMessageId,
            )
        }
      }
    }
  }

  state.fileEdit?.let { edit ->
    key(edit.id) {
      FileEditDialog(edit, onSave = { text -> actions.onSaveFile(edit.id, text) }, onDismiss = actions.onCloseFile)
    }
  }

  deleting?.let { m ->
    val user = m.role == MessageRole.USER
    AlertDialog(
      onDismissRequest = { deletingRaw = null },
      title = { Text(stringResource(if (user) R.string.chat_delete_message_title else R.string.chat_delete_reply_title)) },
      text = {
        Text(
          when {
            user -> stringResource(R.string.chat_delete_message_body)
            m.versionCount > 1 -> stringResource(R.string.chat_delete_version_body)
            else -> stringResource(R.string.chat_delete_reply_body)
          }
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            // The chat the dialog was opened in, not the one on screen at the moment of the tap.
            val origin = deletingRaw?.first
            deletingRaw = null
            origin?.let { actions.onDeleteMessage(it, m.id) }
          }
        ) {
          Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = { TextButton(onClick = { deletingRaw = null }) { Text(stringResource(R.string.action_cancel)) } },
    )
  }

  if (showPicker) {
    ModelPickerSheet(
      models = state.downloadedModels,
      onPick = {
        showPicker = false
        actions.onLoadModel(it)
      },
      onManage = {
        showPicker = false
        actions.onManageModels()
      },
      onDismiss = { showPicker = false },
    )
  }
  deleteId?.takeIf { it == state.conversationId }?.let { id ->
    AlertDialog(
      onDismissRequest = { deleteId = null },
      title = { Text(stringResource(R.string.drawer_delete_title)) },
      text = { Text(stringResource(R.string.drawer_delete_body, chatTitle(deleteTitle))) },
      confirmButton = {
        TextButton(onClick = { deleteId = null; actions.onDelete(id) }) {
          Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = { TextButton(onClick = { deleteId = null }) { Text(stringResource(R.string.action_cancel)) } },
    )
  }
  when (dialog) {
    "gen" ->
      ChatGenerationSheet(
        state = state,
        onChange = actions.onSetGeneration,
        onSaveAsModelDefault = {
          actions.onSaveGenerationAsModelDefault()
          dialogRaw = null
        },
        onDismiss = { dialogRaw = null },
      )
    "export" ->
      ExportFormatDialog(
        stringResource(R.string.chat_menu_export),
        onPick = {
          dialogRaw = null
          actions.onExport(it)
        },
        onDismiss = { dialogRaw = null },
      )
    "context" ->
      SummarizeDialog(
        usage = state.contextUsage,
        onConfirm = {
          dialogRaw = null
          actions.onSummarize()
        },
        onDismiss = { dialogRaw = null },
      )
    "rename" ->
      TextInputDialog(stringResource(R.string.chat_rename_title), chatTitle(state.title), singleLine = true, onDismiss = { dialogRaw = null }) {
        val origin = dialogRaw?.first
        dialogRaw = null
        origin?.let { id -> actions.onRename(id, it) }
      }
    "system" ->
      TextInputDialog(
        stringResource(R.string.chat_menu_system_prompt),
        state.systemPrompt.orEmpty(),
        singleLine = false,
        hint = stringResource(R.string.chat_system_prompt_hint),
        onDismiss = { dialogRaw = null },
      ) {
        val origin = dialogRaw?.first
        dialogRaw = null
        origin?.let { id -> actions.onSetSystemPrompt(id, it) }
      }
  }
}

@Composable
private fun MessageList(
  messages: List<UiMessage>,
  showStats: Boolean,
  isGenerating: Boolean,
  actions: ChatActions,
  onEdit: (UiMessage) -> Unit,
  onDelete: (UiMessage) -> Unit,
  scrollToId: String?,
) {
  // Reverse layout keeps the list pinned to the newest message while streaming.
  val listState = rememberLazyListState()
  val scope = rememberCoroutineScope()
  val reversed = remember(messages) { messages.asReversed() }
  val atBottom by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 } }
  var flashId by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(scrollToId, reversed) {
    val index = reversed.indexOfFirst { it.id == scrollToId }
    if (scrollToId == null || index < 0) return@LaunchedEffect
    listState.scrollToItem(index)
    actions.onScrolledToMessage()
    flashId = scrollToId
    delay(1600)
    flashId = null
  }
  Box(Modifier.fillMaxSize()) {
    LazyColumn(
      state = listState,
      reverseLayout = true,
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.Bottom),
      horizontalAlignment = Alignment.CenterHorizontally,
      modifier = Modifier.fillMaxSize(),
    ) {
      items(reversed, key = { it.id }, contentType = { it.role }) { m ->
        val messageActions =
          MessageActions(
            onCopy = { actions.onCopy(m.content) },
            onShare = { actions.onShare(m.content) },
            onDelete = { onDelete(m) },
            onEdit = { onEdit(m) },
            onRegenerate = if (!isGenerating) ({ actions.onRegenerate(m.id) }) else null,
            onStepVersion = if (!isGenerating) ({ step -> actions.onStepVersion(m.id, step) }) else null,
          )
        val flash by animateColorAsState(
          if (m.id == flashId) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else Color.Transparent,
          animationSpec = tween(400),
          label = "search-highlight",
        )
        val itemModifier = Modifier.background(flash, RoundedCornerShape(12.dp))
        when (m.role) {
          MessageRole.USER -> UserMessage(m, messageActions, itemModifier.widthIn(max = MessageMaxWidth))
          MessageRole.SYSTEM -> SummaryNote(m, itemModifier.widthIn(max = MessageMaxWidth))
          else -> AssistantMessage(m, showStats = showStats, actions = messageActions, modifier = itemModifier.widthIn(max = MessageMaxWidth))
        }
      }
    }
    if (!atBottom) {
      SmallFloatingActionButton(
        onClick = { scope.launch { listState.animateScrollToItem(0) } },
        modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp),
      ) {
        Icon(Icons.Outlined.ArrowDownward, stringResource(R.string.chat_jump_latest))
      }
    }
  }
}

@Composable
private fun Composer(
  editing: Boolean,
  onCancelEdit: () -> Unit,
  text: String,
  onTextChange: (String) -> Unit,
  isGenerating: Boolean,
  canSend: Boolean,
  supportsThinking: Boolean,
  thinkingEnabled: Boolean,
  onToggleThinking: () -> Unit,
  supportsVision: Boolean,
  attachments: List<String>,
  onAttach: () -> Unit,
  onRemoveAttachment: (String) -> Unit,
  canAttachFiles: Boolean,
  textFiles: List<ComposerFile>,
  readingFile: Boolean,
  filesTooLong: Boolean,
  onAttachFile: () -> Unit,
  onRemoveFile: (String) -> Unit,
  onCancelReadingFiles: () -> Unit,
  onOpenFile: (String) -> Unit,
  onSend: () -> Unit,
  onStop: () -> Unit,
  focusRequest: Int = 0,
  shareChips: ShareChips? = null,
) {
  val focus = remember { FocusRequester() }
  val keyboard = LocalSoftwareKeyboardController.current
  LaunchedEffect(focusRequest) {
    if (focusRequest > 0) {
      focus.requestFocus()
      keyboard?.show()
    }
  }
  val colors = MaterialTheme.colorScheme
  var fieldFocused by remember { mutableStateOf(false) }
  val stroke by animateColorAsState(
    if (fieldFocused) colors.primary else colors.outlineVariant, animationSpec = tween(140), label = "composer outline",
  )
  // Keep the string in its original owner. A template, edit or share arriving from outside
  // places the caret after the new text. Normal IME updates retain selection and composition.
  var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
  val shown = if (field.text == text) field else TextFieldValue(text, TextRange(text.length))
  SideEffect { if (field != shown) field = shown }
  Surface(color = colors.surface, modifier = Modifier.fillMaxWidth()) {
    Column(
      Modifier.fillMaxWidth()
        .navigationBarsPadding()
        .testTag("composer_controls")
        .readableWidth(MessageMaxWidth + 24.dp)
        .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
      if (editing) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.fillMaxWidth().padding(start = 12.dp, bottom = 4.dp),
        ) {
          Icon(Icons.Outlined.Edit, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
          Text(
            stringResource(R.string.chat_editing),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f).padding(start = 8.dp),
          )
          TextButton(onClick = onCancelEdit) { Text(stringResource(R.string.action_cancel)) }
        }
      }
      if (attachments.isNotEmpty()) {
        Row(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
        ) {
          attachments.forEachIndexed { i, path -> AttachmentChip(path, i + 1, onRemove = { onRemoveAttachment(path) }) }
        }
      }
      // An edit keeps the files of the message being edited; the picked ones wait for the next one.
      if (!editing && (textFiles.isNotEmpty() || readingFile)) {
        ComposerFiles(textFiles, readingFile, filesTooLong, onRemoveFile, onCancelReadingFiles, onOpenFile)
      }
      if (shareChips != null) ShareChipRow(shareChips)
      if (supportsThinking) {
        FilterChip(
          selected = thinkingEnabled,
          onClick = onToggleThinking,
          label = { Text(stringResource(R.string.chat_think)) },
          leadingIcon = { Icon(Icons.Outlined.Lightbulb, null, Modifier.size(16.dp)) },
        )
      }
      Surface(
        color = colors.surfaceContainerLow,
        shape = RoundedCornerShape(26.dp),
        border = BorderStroke(1.dp, stroke),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          verticalAlignment = Alignment.Bottom,
          modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        ) {
          if (canAttachFiles) {
            IconButton(
              onClick = onAttachFile,
              enabled = !isGenerating && !editing && textFiles.size < TextFiles.MAX_FILES,
              modifier = Modifier.size(width = 48.dp, height = 52.dp),
            ) {
              Icon(Icons.Outlined.AttachFile, stringResource(R.string.chat_attach_file))
            }
          }
          if (supportsVision) {
            IconButton(
              onClick = onAttach,
              enabled = !isGenerating && attachments.size < MAX_PICK,
              modifier = Modifier.size(52.dp),
            ) {
              Icon(Icons.Outlined.AddPhotoAlternate, stringResource(R.string.chat_attach_image))
            }
            Spacer(Modifier.size(4.dp))
          } else if (canAttachFiles) {
            Spacer(Modifier.size(4.dp))
          }
          TextField(
            value = shown,
            onValueChange = {
              field = it
              if (it.text != text) onTextChange(it.text)
            },
            placeholder = { Text(stringResource(R.string.chat_message_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            minLines = 1,
            maxLines = 6, // grows to ~6 lines, then scrolls
            keyboardOptions = COMPOSER_KEYBOARD_OPTIONS,
            shape = RoundedCornerShape(24.dp),
            colors =
              TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                disabledContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
              ),
            modifier = Modifier.weight(1f).heightIn(min = 52.dp).focusRequester(focus).onFocusChanged { fieldFocused = it.isFocused },
          )
          Spacer(Modifier.size(8.dp))
          if (isGenerating) {
            FilledIconButton(
              onClick = onStop,
              colors = IconButtonDefaults.filledIconButtonColors(containerColor = colors.onSurface, contentColor = colors.surface),
              modifier = Modifier.size(52.dp),
            ) {
              Icon(Icons.Filled.Stop, stringResource(R.string.chat_stop))
            }
          } else {
            // Files being read, or too long for the model, hold a new message back (not an edit,
            // which sends the edited message's own files).
            val filesReady = editing || (!readingFile && !filesTooLong)
            FilledIconButton(
              onClick = onSend,
              enabled = canSend && filesReady && (text.isNotBlank() || attachments.isNotEmpty() || (!editing && textFiles.isNotEmpty())),
              modifier = Modifier.size(52.dp),
            ) {
              Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.chat_send))
            }
          }
        }
      }
    }
  }
}

/**
 * Generation settings for this chat (RESEARCH.md §9.1): each value inherits the model's (or
 * global) setting until changed; "Save as model default" moves the overrides to the model.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatGenerationSheet(
  state: ChatUiState,
  onChange: (GenerationSettings) -> Unit,
  onSaveAsModelDefault: () -> Unit,
  onDismiss: () -> Unit,
  sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
) {
  val inherited = if (state.modelName != null) InheritedFrom.MODEL else InheritedFrom.GLOBAL
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
      Text(stringResource(R.string.chat_gen_title), style = MaterialTheme.typography.titleMedium)
      Text(
        state.modelName?.let { stringResource(R.string.chat_gen_body_model, it) } ?: stringResource(R.string.chat_gen_body_global),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
      )
      OverridableGenerationControls(state.genBase, state.gen, inheritedFrom = inherited, onChange = onChange)
      val customized = state.gen != GenerationSettings()
      Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        TextButton(onClick = { onChange(GenerationSettings()) }, enabled = customized) { Text(stringResource(if (state.modelName != null) R.string.chat_gen_reset_model else R.string.chat_gen_reset_global)) }
        if (state.modelName != null) {
          FilledTonalButton(onClick = onSaveAsModelDefault, enabled = customized) { Text(stringResource(R.string.chat_gen_save_default)) }
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(
  models: List<PickerModel>,
  onPick: (String) -> Unit,
  onManage: () -> Unit,
  onDismiss: () -> Unit,
) {
  ModalBottomSheet(onDismissRequest = onDismiss) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
      Text(
        stringResource(R.string.chat_picker_title),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
      )
      if (models.isEmpty()) {
        Text(
          stringResource(R.string.chat_picker_empty),
          modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      models.forEach { m ->
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { onPick(m.id) }.padding(horizontal = 24.dp, vertical = 12.dp),
        ) {
          Column(Modifier.weight(1f)) {
            Text(m.name, style = MaterialTheme.typography.bodyLarge)
            val visionLabel = stringResource(R.string.vision_badge)
            Text(
              listOfNotNull(m.quant, Format.bytes(m.sizeBytes), visionLabel.takeIf { m.vision }).joinToString(" · "),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          if (m.loaded) {
            Text(stringResource(R.string.chat_picker_loaded), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
          }
        }
      }
      TextButton(onClick = onManage, modifier = Modifier.padding(horizontal = 16.dp)) { Text(stringResource(R.string.chat_manage_models)) }
    }
  }
}

/** Most images per message (the Photo Picker enforces it too). */
private const val MAX_PICK = 4

/** Thumbnail of an image waiting to be sent, with a remove button. */
@Composable
private fun AttachmentChip(path: String, number: Int, onRemove: () -> Unit) {
  Box(Modifier.size(64.dp)) {
    AttachmentImage(
      path,
      contentDescription = stringResource(R.string.message_attached_image, number),
      modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)),
      crop = true,
    )
    // The visible button is 24dp; its touch target is 48dp (kept inside the chip: the row around
    // it scrolls and would clip anything that overhangs).
    val removeLabel = stringResource(R.string.chat_remove_image, number)
    Box(
      Modifier.align(Alignment.TopEnd)
        .size(48.dp)
        .clickable(role = Role.Button, onClick = onRemove)
        .semantics { contentDescription = removeLabel },
      contentAlignment = Alignment.TopEnd,
    ) {
      Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.8f),
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        modifier = Modifier.padding(2.dp).size(24.dp),
      ) {
        Icon(Icons.Outlined.Close, null, Modifier.padding(4.dp))
      }
    }
  }
}

/** The model state in words for screen readers (the dot beside the name is colour only). */
@Composable
private fun modelStatusText(status: ModelStatus): String? =
  when (status) {
    ModelStatus.LOADED -> stringResource(R.string.chat_picker_loaded)
    ModelStatus.LOADING -> stringResource(R.string.state_loading)
    ModelStatus.FAILED -> stringResource(R.string.chat_model_failed)
    ModelStatus.NONE -> null
  }

@Composable
private fun StatusDot(status: ModelStatus) {
  val color =
    when (status) {
      ModelStatus.LOADED -> Color(0xFF2E7D32)
      ModelStatus.LOADING -> Color(0xFFF9A825)
      ModelStatus.FAILED -> MaterialTheme.colorScheme.error
      ModelStatus.NONE -> MaterialTheme.colorScheme.outline
    }
  Box(Modifier.size(8.dp).background(color, CircleShape))
}

@Composable
private fun WarningBanner(
  text: String,
  onDismiss: () -> Unit,
  actionLabel: String? = null,
  onAction: () -> Unit = {},
  /** A note about the past rather than a problem now: the neutral container, an info icon. */
  informational: Boolean = false,
) {
  val container = if (informational) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer
  val content = if (informational) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onErrorContainer
  Surface(color = container, modifier = Modifier.fillMaxWidth()) {
    Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
      Row(verticalAlignment = Alignment.Top) {
        Icon(if (informational) Icons.Outlined.Info else Icons.Outlined.WarningAmber, null, tint = content)
        Spacer(Modifier.size(12.dp))
        Text(
          text,
          style = MaterialTheme.typography.bodyMedium,
          color = content,
          modifier = Modifier.weight(1f),
        )
      }
      // Buttons use the banner's own content color: primary (teal) on red fails contrast.
      val buttonColors = ButtonDefaults.textButtonColors(contentColor = content)
      Row(Modifier.align(Alignment.End)) {
        if (actionLabel != null) TextButton(onClick = onAction, colors = buttonColors) { Text(actionLabel) }
        TextButton(onClick = onDismiss, colors = buttonColors) { Text(stringResource(R.string.action_dismiss)) }
      }
    }
  }
}

@StringRes
internal fun ExitNotice.messageRes(): Int =
  when (this) {
    ExitNotice.LOW_MEMORY -> R.string.exit_notice_low_memory
    ExitNotice.NATIVE_CRASH -> R.string.exit_notice_native_crash
    ExitNotice.ANR -> R.string.exit_notice_anr
  }

/** Under the "no model" prompts, once something shared is waiting in the message field. */
@Composable
private fun DraftKeptNote() {
  Text(
    stringResource(R.string.share_draft_kept),
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    textAlign = TextAlign.Center,
  )
}

/**
 * What sits above a shared draft: the status line when the text was cut ([truncated]), and the
 * chips, which show the instruction in front of the text ([selected]).
 */
internal class ShareChips(val selected: ShareAction?, val truncated: Boolean, val onToggle: (ShareAction) -> Unit)

@Composable
private fun sharePrompt(action: ShareAction, language: String): String =
  when (action) {
    ShareAction.SUMMARIZE -> stringResource(R.string.share_prompt_summarize)
    ShareAction.TRANSLATE -> stringResource(R.string.share_prompt_translate, language)
    ShareAction.EXPLAIN -> stringResource(R.string.share_prompt_explain)
  }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShareChipRow(chips: ShareChips) {
  // Status above the draft, on the first screen: the text field below scrolls, so a note appended
  // to the text would sit out of sight at the end of a long draft.
  if (chips.truncated) {
    Text(
      stringResource(R.string.share_truncated_status),
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(start = 4.dp, bottom = 4.dp).testTag("share_truncated"),
    )
  }
  FlowRow(
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    modifier = Modifier.fillMaxWidth().testTag("share_chips"),
  ) {
    for (action in ShareAction.entries) {
      val selected = chips.selected == action
      FilterChip(
        selected = selected,
        onClick = { chips.onToggle(action) },
        label = {
          Text(
            stringResource(
              when (action) {
                ShareAction.SUMMARIZE -> R.string.share_chip_summarize
                ShareAction.TRANSLATE -> R.string.share_chip_translate
                ShareAction.EXPLAIN -> R.string.share_chip_explain
              }
            )
          )
        },
        leadingIcon = {
          Icon(
            if (selected) Icons.Filled.Done
            else
              when (action) {
                ShareAction.SUMMARIZE -> Icons.Outlined.Summarize
                ShareAction.TRANSLATE -> Icons.Outlined.Translate
                ShareAction.EXPLAIN -> Icons.Outlined.QuestionAnswer
              },
            null,
            Modifier.size(16.dp),
          )
        },
      )
    }
  }
}

@Composable
private fun StarterActions(pick: (String) -> Unit) {
  val actions = listOf(
    Triple(Icons.Outlined.Code, R.string.chat_starter_code, R.string.chat_starter_code_prompt),
    Triple(Icons.Outlined.Edit, R.string.chat_starter_draft, R.string.chat_starter_draft_prompt),
    Triple(Icons.Outlined.CompareArrows, R.string.chat_starter_compare, R.string.chat_starter_compare_prompt),
  )
  Column(Modifier.widthIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    for ((icon, label, promptId) in actions) {
      val prompt = stringResource(promptId)
      Surface(
        onClick = { pick(prompt) },
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          Modifier.heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
          Icon(icon, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.primary)
          Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
        }
      }
    }
  }
}

@Composable
private fun EmptyState(title: String, content: @Composable () -> Unit) {
  // Centred while it fits; scrolls instead of clipping in landscape or with large text.
  Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    Column(
      Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(32.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
      content()
    }
  }
}

/**
 * A dialog with one text field. The field is state-based (`TextFieldState`, saved across
 * rotation): the value-based field keeps a frame callback posted for as long as it sits in a dialog
 * window, so under Robolectric Compose never got idle and the dialog tests timed out at 60 s.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextInputDialog(
  title: String,
  initial: String,
  singleLine: Boolean,
  hint: String? = null,
  onDismiss: () -> Unit,
  onConfirm: (String) -> Unit,
) {
  val value = rememberTextFieldState(initial)
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
      OutlinedTextField(
        state = value,
        lineLimits = if (singleLine) TextFieldLineLimits.SingleLine else TextFieldLineLimits.MultiLine(minHeightInLines = 4),
        supportingText = hint?.let { { Text(it) } },
        modifier = Modifier.fillMaxWidth(),
      )
    },
    confirmButton = { TextButton(onClick = { onConfirm(value.text.toString()) }) { Text(stringResource(R.string.action_save)) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
  )
}

/** Small ring + percentage in the top bar once the chat nears the context limit. */
@Composable
private fun ContextMeter(usage: ContextUsage, onClick: () -> Unit) {
  val color =
    when {
      usage.fraction >= 0.9f -> MaterialTheme.colorScheme.error
      usage.fraction >= 0.75f -> MaterialTheme.colorScheme.tertiary
      else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
  val description = stringResource(R.string.context_full, usage.percent)
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier =
      Modifier.clip(RoundedCornerShape(50))
        .clickable(onClick = onClick)
        .padding(horizontal = 8.dp, vertical = 6.dp)
        .semantics(mergeDescendants = true) { contentDescription = description },
  ) {
    CircularProgressIndicator(
      progress = { usage.fraction },
      color = color,
      trackColor = MaterialTheme.colorScheme.surfaceVariant,
      strokeWidth = 2.5.dp,
      modifier = Modifier.size(16.dp),
    )
    Spacer(Modifier.size(6.dp))
    Text("${usage.percent}%", style = MaterialTheme.typography.labelMedium, color = color)
  }
}

@Composable
private fun SummarizeDialog(usage: ContextUsage?, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(usage?.let { stringResource(R.string.context_full, it.percent) } ?: stringResource(R.string.chat_menu_summarize)) },
    text = {
      val numbers = java.text.NumberFormat.getIntegerInstance()
      Text(
        listOfNotNull(
            usage?.let { stringResource(R.string.context_usage, numbers.format(it.usedTokens), numbers.format(it.nCtx)) },
            stringResource(R.string.context_summarize_body),
          )
          .joinToString("\n\n")
      )
    },
    confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.chat_menu_summarize)) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_not_now)) } },
  )
}
