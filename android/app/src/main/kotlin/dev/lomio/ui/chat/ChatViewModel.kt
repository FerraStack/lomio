package dev.lomio.ui.chat

import dev.lomio.ui.assertMainThread
import kotlinx.coroutines.flow.map

import dev.lomio.domain.SettingsResolver

import dev.lomio.domain.SettingsJson

import dev.lomio.domain.GenerationSettings

import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import androidx.savedstate.SavedStateRegistry
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.lomio.AppContainer
import dev.lomio.data.db.ModelState
import dev.lomio.data.db.downloadBytes
import dev.lomio.data.db.hasVision
import dev.lomio.domain.ChatReducer
import dev.lomio.domain.ContextUsage
import dev.lomio.domain.ExitNotice
import dev.lomio.engine.LoadOutcome
import dev.lomio.engine.localized
import dev.lomio.llama.EngineState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.lomio.data.ImageRejected
import dev.lomio.R

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(private val c: AppContainer, handle: SavedStateHandle = SavedStateHandle()) : ViewModel() {
  private val conversationId = MutableStateFlow<String?>(null)
  private val thinking = MutableStateFlow(true)
  private val localError = MutableStateFlow<String?>(null)
  private val scrollTarget = MutableStateFlow<String?>(null)
  private val loadError = MutableStateFlow<String?>(null)
  private val dismissedFailure = MutableStateFlow<EngineState.Failed?>(null)

  /**
   * The one owner of the unsent extras: text another app shared (never sent by itself) and the
   * images picked for the next message. Saved with [handle], so it survives process death.
   */
  private val draft = Draft(handle.get<Bundle>(DRAFT_KEY), AppDraftFiles(c)) { localError.value = it }

  init {
    handle.setSavedStateProvider(
      DRAFT_KEY,
      object : SavedStateRegistry.SavedStateProvider {
        override fun saveState(): Bundle = draft.save()
      },
    )
  }

  private val local =
    combine(thinking, localError, loadError, dismissedFailure, draft.images) { think, err, loadErr, dismissed, images ->
      Local(think, err, loadErr, dismissed, images)
    }

  /** Writes from a dialog opened in one chat: dropped once another chat is the open one. */
  private val edits = ChatEdits(c.chats) { conversationId.value }

  private val conversation =
    conversationId.flatMapLatest { id -> if (id == null) flowOf(null) else c.chats.observeConversation(id) }
  private val dbMessages =
    conversationId.flatMapLatest { id -> if (id == null) flowOf(emptyList()) else c.chats.observeMessages(id) }

  private val activeModelGen =
    c.modelManager.activeModelId.flatMapLatest { id ->
      if (id == null) flowOf(null) else c.models.observeSettings(id).map { SettingsJson.decodeGen(it?.genJson) }
    }

  private val modelBits =
    combine(
      c.models.observeModels(),
      c.modelManager.activeModelId,
      c.modelManager.engineState,
      c.modelManager.crashedModelId,
      combine(activeModelGen, c.modelManager.gpuNotice, c.exitNotices.notice, ::Triple),
    ) { models, activeId, engine, crashedId, (modelGen, gpuNotice, exitNotice) ->
      ModelBits(models, activeId, engine, crashedId, modelGen, gpuNotice, exitNotice)
    }

  val state: StateFlow<ChatUiState> =
    combine(
        combine(conversationId, conversation, dbMessages, ::Triple),
        c.chatService.state,
        modelBits,
        c.settings.settings,
        local,
      ) { (id, observed, msgs), gen, bits, settings, (think, err, loadErr, dismissed, pendingImages) ->
        // Room can still be delivering the previous chat after the selected ID changes.
        val conv = observed?.takeIf { it.id == id }
        assertMainThread("Chat UI state")
        val ready = bits.models.filter { it.state == ModelState.READY }
        val active = ready.firstOrNull { it.id == bits.activeId }
        val status =
          when (bits.engine) {
            is EngineState.Loading -> ModelStatus.LOADING
            is EngineState.Loaded, is EngineState.Generating -> ModelStatus.LOADED
            is EngineState.Failed -> ModelStatus.FAILED
            EngineState.Idle -> ModelStatus.NONE
          }
        val loadingModel =
          (bits.engine as? EngineState.Loading)?.let { l -> ready.firstOrNull { it.filePath == l.path } }
        val info =
          (bits.engine as? EngineState.Loaded)?.info ?: (bits.engine as? EngineState.Generating)?.info
        val visible = ChatReducer.visibleMessages(id, msgs, gen)
        val pickers =
          ready.map {
            PickerModel(it.id, it.displayName, it.quant, it.downloadBytes, it.id == bits.activeId, vision = it.hasVision)
          }
        ChatUiState(
          conversationId = id,
          title = conv?.title ?: "New chat",
          messages = visible,
          contextUsage = ContextUsage.of(visible, info?.nCtx),
          isGenerating = gen.isGenerating && gen.conversationId == id,
          modelName = (active ?: loadingModel)?.displayName,
          modelStatus = if (active == null && status == ModelStatus.LOADED) ModelStatus.NONE else status,
          downloadedModels = pickers,
          lastModel = pickers.firstOrNull { it.id == settings.lastModelId } ?: pickers.firstOrNull(),
          showStats = settings.showStats,
          supportsThinking = info?.supportsThinking == true,
          supportsVision = info?.supportsVision == true,
          attachments = pendingImages.map(c.chats.attachmentPath),
          thinkingEnabled = think,
          systemPrompt = conv?.systemPrompt,
          gpuNotice = bits.gpuNotice,
          exitNotice = bits.exitNotice,
          crashedModelName = bits.crashedId?.let { cid -> bits.models.firstOrNull { it.id == cid }?.displayName ?: c.text.getString(R.string.the_last_model) },
          loadError =
            loadErr
              ?: (bits.engine as? EngineState.Failed)?.takeIf { it != dismissed }?.let { f ->
                val name = bits.models.firstOrNull { it.filePath == f.path }?.displayName
                val reason = f.problem?.localized(c.text, f.projector) ?: f.message
                if (name != null) c.text.getString(R.string.err_couldnt_load_named, name, reason)
                else c.text.getString(R.string.err_couldnt_load, reason)
              },
          error = err ?: gen.error,
          genBase = SettingsResolver.chatBase(settings.generation, if (active != null) bits.modelGen else null),
          gen = SettingsJson.decodeGen(conv?.genOverrideJson) ?: GenerationSettings(),
        )
      }
      .combine(scrollTarget) { s, target -> s.copy(scrollToMessageId = target) }
      .combine(draft.shared) { s, shared -> s.copy(sharedDraft = shared) }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatUiState())

  fun open(id: String?) {
    select(id)
    // A draft belongs to the new chat it was made for: opening any chat ends it, and an image
    // still being copied for it is dropped when it finishes.
    draft.clear()
  }

  private fun select(id: String?) {
    conversationId.value = id
    scrollTarget.value = null
  }

  /**
   * Content shared from another app: [text] becomes a draft of its own and [image] is attached to
   * the next message. An image-only share gets its draft (empty text, instruction chips) once the
   * image has landed; a refused image leaves none. Nothing is sent.
   */
  fun receiveShare(text: String?, truncated: Boolean, image: Uri?) {
    // A new chat holding the share, in one step: no frame shows the new chat empty first.
    select(null)
    when {
      !text.isNullOrEmpty() -> {
        draft.startShared(SharedDraft(text, truncated))
        if (image != null) viewModelScope.launch { draft.attach(listOf(image), checkType = true) }
      }
      image != null -> viewModelScope.launch { draft.startSharedImage(image) }
      else -> draft.clear()
    }
  }

  /** Opens a chat on the branch that contains [messageId] and scrolls to it. */
  fun openAt(conversationId: String, messageId: String) =
    viewModelScope.launch {
      c.chats.selectBranch(conversationId, messageId)
      open(conversationId)
      scrollTarget.value = messageId
    }

  fun scrolledToMessage() {
    scrollTarget.value = null
  }

  /** Returns the conversation to send into, creating one on first message. */
  private suspend fun ensureConversation(): String =
    conversationId.value
      ?: c.chats.create(c.modelManager.activeModelId.value).id.also { conversationId.value = it }

  fun send(text: String) {
    // Cheap synchronous checks first so a double tap can't create a second, empty chat.
    val images = draft.images.value
    if ((text.isBlank() && images.isEmpty()) || c.chatService.isBusy) return
    // The draft is sent: it ends here, and an image still being copied for it is dropped.
    draft.clear()
    viewModelScope.launch { c.chatService.send(ensureConversation(), text, thinking.value, images) }
  }

  /** Copies picked images into app storage and adds them to the next message. */
  fun attach(uris: List<Uri>) = viewModelScope.launch { draft.attach(uris) }

  /** @param path absolute path as shown in [ChatUiState.attachments]. */
  fun removeAttachment(path: String) {
    draft.images.value.firstOrNull { c.chats.attachmentPath(it) == path }?.let(draft::remove)
  }

  fun edit(messageId: String, text: String) {
    val id = conversationId.value ?: return
    c.chatService.edit(id, messageId, text, thinking.value)
  }

  fun regenerate(messageId: String? = null) {
    val id = conversationId.value ?: return
    c.chatService.regenerate(id, thinking.value, messageId)
  }

  fun stepVersion(messageId: String, step: Int) {
    if (c.chatService.isBusy) return
    val id = conversationId.value ?: return
    viewModelScope.launch { c.chats.stepVersion(id, messageId, step) }
  }

  fun deleteMessage(chatId: String, messageId: String) {
    if (c.chatService.isBusy) return
    viewModelScope.launch { edits.deleteMessage(chatId, messageId) }
  }

  fun stop() = c.chatService.stop()

  /** Summarize & continue (see ChatService.summarize). */
  fun summarize() {
    val id = conversationId.value ?: return
    c.chatService.summarize(id)
  }

  fun toggleThinking() {
    thinking.value = !thinking.value
  }

  fun loadModel(id: String) =
    viewModelScope.launch {
      if (c.chatService.state.value.isGenerating) c.chatService.stop()
      loadError.value = null
      when (val r = c.modelManager.load(id)) {
        is LoadOutcome.Loaded -> Unit
        // Memory warning: the app-wide confirmation dialog takes over.
        is LoadOutcome.NeedsConfirmation -> Unit
        is LoadOutcome.Failed -> loadError.value = c.text.getString(R.string.err_couldnt_load, r.message)
      }
    }

  fun rename(chatId: String, title: String) = viewModelScope.launch { edits.rename(chatId, title) }

  fun setSystemPrompt(chatId: String, prompt: String) = viewModelScope.launch { edits.setSystemPrompt(chatId, prompt) }

  fun delete(id: String) {
    viewModelScope.launch {
      if (conversationId.value != id) return@launch
      c.chats.delete(id)
      // Do not close a different chat opened while the deletion was suspended.
      conversationId.compareAndSet(id, null)
    }
  }

  /** Per-chat sampler overrides; an empty set clears them. Creates the chat if needed. */
  fun setGenerationOverride(g: GenerationSettings) =
    viewModelScope.launch {
      val id = ensureConversation()
      c.chats.setGenerationOverride(id, g.takeIf { it != GenerationSettings() })
    }

  /** Moves this chat's overrides into the loaded model's defaults. */
  fun saveGenerationAsModelDefault() =
    viewModelScope.launch {
      val modelId = c.modelManager.activeModelId.value ?: return@launch
      val chatId = conversationId.value ?: return@launch
      val own = SettingsJson.decodeGen(c.chats.conversation(chatId)?.genOverrideJson) ?: return@launch
      val s = c.models.settings(modelId)
      val merged = (SettingsJson.decodeGen(s?.genJson) ?: GenerationSettings()).overlay(own)
      c.models.saveSettings(modelId, merged, SettingsJson.decodeLoad(s?.loadJson), s?.systemPrompt)
      c.chats.setGenerationOverride(chatId, null)
    }

  fun dismissCrash() = c.modelManager.dismissCrashNotice()

  fun dismissGpuNotice() = c.modelManager.dismissGpuNotice()

  fun dismissExitNotice() = c.exitNotices.dismiss()

  /** Off the main thread: the controller commits to disk. */
  fun exitNoticeShown() {
    c.scope.launch { c.exitNotices.markShown() }
  }

  fun dismissLoadError() {
    loadError.value = null
    dismissedFailure.value = c.modelManager.engineState.value as? EngineState.Failed
  }

  fun errorShown() {
    localError.value = null
    c.chatService.errorShown()
  }

  private data class Local(
    val thinking: Boolean,
    val error: String?,
    val loadError: String?,
    val dismissed: EngineState.Failed?,
    val pending: List<String>,
  )

  companion object {
    /** The [SavedStateHandle] key the draft is saved under. */
    private const val DRAFT_KEY = "draft"
  }

  private data class ModelBits(
    val models: List<dev.lomio.data.db.ModelEntity>,
    val activeId: String?,
    val engine: EngineState,
    val crashedId: String?,
    val modelGen: GenerationSettings?,
    val gpuNotice: String?,
    val exitNotice: ExitNotice?,
  )
}

/** [DraftFiles] on the app's attachment store and its words. */
private class AppDraftFiles(private val c: AppContainer) : DraftFiles {
  override suspend fun import(uri: Uri): String = c.attachments.import(c.appContext.contentResolver, uri)

  override suspend fun typeOf(uri: Uri): String? =
    withContext(Dispatchers.IO) { c.appContext.contentResolver.getType(uri) }

  override fun discard(name: String) = c.attachments.delete(name)

  override fun notAnImage(): String = c.text.getString(R.string.err_share_not_image)

  override fun couldntAttach(cause: Exception): String =
    when (cause) {
      is ImageRejected.TooBig -> c.text.getString(R.string.err_image_too_big, cause.limit / (1024 * 1024))
      is ImageRejected.TooLarge -> c.text.getString(R.string.err_image_too_large)
      else -> cause.message ?: c.text.getString(R.string.err_attach_image)
    }
}
