package dev.lomio.ui.models

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.lomio.AppContainer
import dev.lomio.data.ModelRepository
import dev.lomio.data.partCount
import dev.lomio.data.db.ModelSource
import dev.lomio.data.db.downloadBytes
import dev.lomio.data.db.hasVision
import dev.lomio.data.hf.HfFile
import dev.lomio.data.hf.HfSort
import dev.lomio.data.hf.Projectors
import dev.lomio.data.hf.Shards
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
class ModelsViewModel(private val c: AppContainer) : ViewModel() {
  private val message = MutableStateFlow<String?>(null)

  val state: StateFlow<ModelsUiState> =
    combine(c.models.observeModels(), c.modelManager.activeModelId, c.modelManager.engineState, message) {
        models, activeId, engine, msg ->
        val loadingPath = (engine as? EngineState.Loading)?.path
        val mem = c.memory.current()
        ModelsUiState(
          models =
            models.map { m ->
              ModelCardState(
                id = m.id,
                name = m.displayName,
                subtitle = if (m.source == ModelSource.HF) m.hfRepo.orEmpty() else c.text.getString(R.string.models_imported_file),
                quant = m.quant,
                sizeBytes = m.downloadBytes,
                vision = m.hasVision,
                parts = m.partCount,
                params = m.nParams,
                contextLength = m.nCtxTrain,
                arch = m.arch,
                layers = m.nLayers,
                filePath = m.filePath,
                state = m.state,
                bytesDone = m.bytesDone,
                error = m.errorMessage,
                loaded = m.id == activeId,
                loading = loadingPath != null && loadingPath == m.filePath,
                fit =
                  MemoryFit.verdict(
                    MemoryFit.estimate(ModelRepository.shapeOf(m), DEFAULT_CTX),
                    mem.availableBytes,
                    mem.totalBytes,
                  ),
              )
            },
          recommended =
            c.recommended.map { r ->
              RecommendedCardState(
                model = r,
                fit =
                  MemoryFit.verdict(
                    MemoryFit.estimate(
                      ModelShape(r.sizeBytes, null, null, null, null, projectorBytes = r.projector?.sizeBytes ?: 0),
                      DEFAULT_CTX,
                    ),
                    mem.availableBytes,
                    mem.totalBytes,
                  ),
                added = models.any { it.hfRepo == r.repo && it.hfFile == r.file },
              )
            },
          message = msg,
        )
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ModelsUiState())

  fun load(id: String) =
    viewModelScope.launch {
      when (val r = c.modelManager.load(id)) {
        is LoadOutcome.Loaded -> message.value = c.text.getString(R.string.models_loaded_msg, r.info.description)
        is LoadOutcome.Failed -> message.value = r.message
        is LoadOutcome.NeedsConfirmation -> Unit // app-wide confirmation dialog
      }
    }

  fun unload() = viewModelScope.launch { c.modelManager.unload() }

  fun delete(id: String) =
    viewModelScope.launch {
      if (c.modelManager.activeModelId.value == id) c.modelManager.unload()
      c.models.delete(id)
    }

  fun pause(id: String) = viewModelScope.launch { c.models.pause(id) }

  fun resume(id: String) = viewModelScope.launch { c.models.resume(id) }

  fun import(uri: Uri) =
    viewModelScope.launch {
      message.value = c.text.getString(R.string.models_importing)
      message.value =
        runCatching { c.models.importLocal(uri) }
          .fold(
            { c.text.getString(R.string.models_imported_msg, it.displayName) },
            { e ->
              if (e is InsufficientStorageException) c.text.getString(R.string.err_no_space, Format.bytes(e.needed), Format.bytes(e.free))
              else c.text.getString(R.string.models_import_failed, e.message.orEmpty())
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
        runCatching { c.hfClient.search(s.query, s.sort) }
          .onSuccess { r -> _hf.update { it.copy(loading = false, results = r) } }
          .onFailure { e -> _hf.update { it.copy(loading = false, error = e.message ?: c.text.getString(R.string.hf_search_failed)) } }
      }
  }

  fun openRepo(repo: String) {
    _hf.update { it.copy(repo = repo, files = emptyList(), projector = null, filesLoading = true, error = null) }
    viewModelScope.launch {
      runCatching { c.hfClient.ggufFiles(repo) }
        .onSuccess { files ->
          val mem = c.memory.current()
          val existing = c.models.all().mapNotNull { m -> m.hfFile?.let { m.hfRepo to it } }.toSet()
          // A repo with an mmproj file is a vision model: the projector downloads with any quant.
          val projector = Projectors.pick(files)
          _hf.update {
            it.copy(
              filesLoading = false,
              projector = projector,
              // The parts of a split model become one row (downloaded together, loaded via part 1).
              files =
                Shards.group(files).map { f ->
                  val vision = projector != null && !f.isProjector
                  // Without the header we only know the size: estimate with weights + overhead.
                  val shape =
                    ModelShape(f.sizeBytes, null, null, null, null, projectorBytes = if (vision) projector!!.sizeBytes else 0)
                  val fit = MemoryFit.verdict(MemoryFit.estimate(shape, DEFAULT_CTX), mem.availableBytes, mem.totalBytes)
                  HfFileRow(f, fit, (f.repo to f.path) in existing, vision = vision)
                },
            )
          }
        }
        .onFailure { e -> _hf.update { it.copy(filesLoading = false, error = e.message ?: c.text.getString(R.string.hf_list_failed)) } }
    }
  }

  /** Back inside the HF screen: repo → search. Returns false when the screen should close. */
  fun hfBack(): Boolean {
    if (_hf.value.repo == null) return false
    _hf.update { it.copy(repo = null, files = emptyList(), error = null) }
    return true
  }

  fun downloadRecommended(r: RecommendedModel) = download(r.toHfFile(), r.toProjectorFile())

  /** [mmproj] is given for a starter model; files from an open repo listing bring the repo's projector instead. */
  fun download(file: HfFile, mmproj: HfFile? = null) =
    viewModelScope.launch {
      val projector = mmproj ?: _hf.value.projector?.takeIf { it.repo == file.repo && !file.isProjector }
      runCatching { c.models.download(file, projector) }
        .onSuccess {
          _hf.update { s -> s.copy(files = s.files.map { if (it.file == file) it.copy(alreadyAdded = true) else it }) }
          message.value = c.text.getString(R.string.models_downloading_msg, file.fileName)
        }
        .onFailure { e ->
          message.value =
            if (e is InsufficientStorageException) c.text.getString(R.string.err_no_space, Format.bytes(e.needed), Format.bytes(e.free))
            else e.message ?: c.text.getString(R.string.models_download_failed)
        }
    }

  companion object {
    const val DEFAULT_CTX = 4096
  }
}
