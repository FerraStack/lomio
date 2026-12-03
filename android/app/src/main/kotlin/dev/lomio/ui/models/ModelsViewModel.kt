package dev.lomio.ui.models

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.lomio.data.hf.HfFile
import dev.lomio.data.hf.HfSort
import dev.lomio.domain.MemoryFit
import dev.lomio.domain.ModelShape
import dev.lomio.engine.LoadOutcome
import dev.lomio.llama.EngineState
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import dev.lomio.R
import dev.lomio.data.download.InsufficientStorageException
import dev.lomio.ui.components.Format

@OptIn(FlowPreview::class)
class ModelsViewModel(private val d: ModelsDeps) : ViewModel() {
  private val message = MutableStateFlow<String?>(null)
  private val route = HfRepoRoute(d.models)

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
              else d.text.getString(R.string.models_import_failed, e.message.orEmpty())
            },
          )
    }

  fun messageShown() {
    message.value = null
  }

  // --- Hugging Face search ---

  private val _hf = MutableStateFlow(HfUiState())
  val hf: StateFlow<HfUiState> = _hf.asStateFlow()
  private var searchJob: Job? = null

  fun startSearch() {
    if (_hf.value.results.isEmpty()) search(debounce = false)
  }

  fun setQuery(q: String) {
    _hf.update { it.copy(query = q) }
    search(debounce = true)
  }

  fun setSort(sort: HfSort) {
    _hf.update { it.copy(sort = sort) }
    search(debounce = false)
  }

  private fun search(debounce: Boolean) {
    searchJob?.cancel()
    searchJob =
      viewModelScope.launch {
        if (debounce) delay(350)
        _hf.update { it.copy(loading = true, error = null) }
        val s = _hf.value
        runCatching { d.hfClient.search(s.query, s.sort) }
          .onSuccess { r -> _hf.update { it.copy(loading = false, results = r) } }
          .onFailure { e -> _hf.update { it.copy(loading = false, error = e.message ?: d.text.getString(R.string.hf_search_failed)) } }
      }
  }

  fun openRepo(repo: String): Job {
    route.close()
    _hf.update { it.copy(repo = repo, files = emptyList(), projector = null, filesLoading = true, error = null) }
    return viewModelScope.launch {
      runCatching { d.hfClient.ggufFiles(repo) }
        .onSuccess { files ->
          val mem = d.memory.current()
          val existing = d.models.all().mapNotNull { m -> m.hfFile?.let { m.hfRepo to it } }.toSet()
          // A repo with an mmproj file is a vision model: the projector downloads with any quant,
          // and projector files are not rows of their own.
          val listing = route.open(files)
          val projector = listing.projector
          _hf.update {
            it.copy(
              filesLoading = false,
              projector = projector,
              files =
                listing.weights.map { f ->
                  val vision = projector != null
                  // Without the header we only know the size: estimate with weights + overhead.
                  val shape =
                    ModelShape(f.sizeBytes, null, null, null, null, projectorBytes = projector?.sizeBytes ?: 0)
                  val fit = MemoryFit.verdict(MemoryFit.estimate(shape, DEFAULT_CTX), mem.availableBytes, mem.totalBytes)
                  HfFileRow(f, fit, (f.repo to f.path) in existing, vision = vision)
                },
            )
          }
        }
        .onFailure { e -> _hf.update { it.copy(filesLoading = false, error = e.message ?: d.text.getString(R.string.hf_list_failed)) } }
    }
  }

  /** Back inside the HF screen: repo → search. Returns false when the screen should close. */
  fun hfBack(): Boolean {
    if (_hf.value.repo == null) return false
    route.close()
    _hf.update { it.copy(repo = null, files = emptyList(), error = null) }
    return true
  }

  /** A starter card's Download: the weights and the projector the catalog entry pins. */
  fun downloadRecommended(r: RecommendedModel) = queue(r.toHfFile()) { route.download(r) }

  /** A file row of the open repository: the weights and that repository's projector. */
  fun download(file: HfFile) = queue(file) { route.download(file) }

  private fun queue(file: HfFile, enqueue: suspend () -> Unit) =
    viewModelScope.launch {
      runCatching { enqueue() }
        .onSuccess {
          _hf.update { s -> s.copy(files = s.files.map { if (it.file == file) it.copy(alreadyAdded = true) else it }) }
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
