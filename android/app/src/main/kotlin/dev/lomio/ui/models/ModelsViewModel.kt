package dev.lomio.ui.models

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.lomio.data.hf.HfFile
import dev.lomio.data.networkMessage
import dev.lomio.domain.MemoryFit
import dev.lomio.domain.ModelShape
import dev.lomio.engine.LoadOutcome
import dev.lomio.engine.localized
import dev.lomio.llama.InvalidModelFileException
import dev.lomio.llama.EngineState
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import dev.lomio.R
import dev.lomio.data.download.InsufficientStorageException
import dev.lomio.ui.components.Format

@OptIn(FlowPreview::class)
class ModelsViewModel(private val d: ModelsDeps) : ViewModel() {
  private val message = MutableStateFlow<String?>(null)
  private val route = HfRepoRoute(d.models)
  internal val export = ModelExport(d.models, viewModelScope)

  val state: StateFlow<ModelsUiState> =
    combine(d.models.observeModels(), d.activeModelId, d.engineState, message) {
        models, activeId, engine, msg ->
        val loadingPath = (engine as? EngineState.Loading)?.path
        modelsUiState(
          library = models,
          starters = d.recommended,
          activeId = activeId,
          loadingPath = loadingPath,
          memory = d.memory.current(),
          importedLabel = d.text.getString(R.string.models_imported_file),
          message = msg,
        )
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ModelsUiState())

  fun load(id: String) =
    viewModelScope.launch {
      when (val r = d.load(id)) {
        is LoadOutcome.Loaded -> message.value = d.text.getString(R.string.models_loaded_msg, r.info.description)
        is LoadOutcome.Failed -> message.value = r.message
        is LoadOutcome.NeedsConfirmation -> Unit // app-wide confirmation dialog
      }
    }

  fun unload() = viewModelScope.launch { d.unload() }

  fun delete(id: String) =
    viewModelScope.launch {
      if (d.activeModelId.value == id) d.unload()
      d.models.delete(id)
    }

  fun pause(id: String) = viewModelScope.launch { d.models.pause(id) }

  fun resume(id: String) = viewModelScope.launch { d.models.resume(id) }

  fun import(uri: Uri) =
    viewModelScope.launch {
      message.value = d.text.getString(R.string.models_importing)
      message.value =
        runCatching { d.models.importLocal(uri) }
          .fold(
            { d.text.getString(R.string.models_imported_msg, it.displayName) },
            { e ->
              if (e is InsufficientStorageException) d.text.getString(R.string.err_no_space, Format.bytes(e.needed), Format.bytes(e.free))
              else d.text.getString(R.string.models_import_failed, (e as? InvalidModelFileException)?.problem?.localized(d.text) ?: e.message.orEmpty())
            },
          )
    }

  fun messageShown() {
    message.value = null
  }

  // --- Hugging Face search ---

  /** Driven through [dev.lomio.ui.HfRoute], which also keeps the route's saved state. */
  val browser =
    HfBrowser(
      scope = viewModelScope,
      fetchSearch = { query, sort -> d.hfClient.search(query, sort) },
      fetchRepo = { repo ->
        route.close()
        val files = d.hfClient.ggufFiles(repo)
        val mem = d.memory.current()
        val existing = d.models.all().mapNotNull { m -> m.hfFile?.let { m.hfRepo to it } }.toSet()
        // A repo with an mmproj file is a vision model: the projector downloads with any quant,
        // and projector files are not rows of their own. The parts of a split model become one row
        // (downloaded together, loaded via part 1).
        val listing = route.open(files)
        val projector = listing.projector
        HfRepoListing(
          projector,
          listing.weights.map { f ->
            val vision = projector != null
            // Without the header we only know the size: estimate with weights + overhead.
            val shape = ModelShape(f.sizeBytes, null, null, null, null, projectorBytes = projector?.sizeBytes ?: 0)
            val fit = MemoryFit.verdict(MemoryFit.estimate(shape, DEFAULT_CTX), mem.availableBytes, mem.totalBytes)
            HfFileRow(f, fit, (f.repo to f.path) in existing, vision = vision)
          },
        )
      },
      searchFailed = { d.text.getString(R.string.hf_search_failed) },
      listFailed = { d.text.getString(R.string.hf_list_failed) },
      // Leaving the repository drops its projector: later picks bring none until another repository is opened.
      onRepoClosed = route::close,
      describe = { it.networkMessage(d.text) ?: it.message },
    )

  /** A starter card's Download: the weights and the projector the catalog entry pins. */
  fun downloadRecommended(r: RecommendedModel) = queue(r.toHfFile()) { route.download(r) }

  /** A file row of the open repository: the weights and that repository's projector. */
  fun download(file: HfFile) = queue(file) { route.download(file) }

  private fun queue(file: HfFile, enqueue: suspend () -> Unit) =
    viewModelScope.launch {
      runCatching { enqueue() }
        .onSuccess {
          browser.update { s -> s.copy(files = s.files.map { if (it.file == file) it.copy(alreadyAdded = true) else it }) }
          message.value = d.text.getString(R.string.models_downloading_msg, file.fileName)
        }
        .onFailure { e ->
          message.value =
            if (e is InsufficientStorageException) d.text.getString(R.string.err_no_space, Format.bytes(e.needed), Format.bytes(e.free))
            else e.message ?: d.text.getString(R.string.models_download_failed)
        }
    }

  companion object {
    const val DEFAULT_CTX = 4096
  }
}
