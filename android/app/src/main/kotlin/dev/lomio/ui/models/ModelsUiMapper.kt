package dev.lomio.ui.models

import dev.lomio.data.ModelRepository
import dev.lomio.data.db.ModelEntity
import dev.lomio.data.db.ModelSource
import dev.lomio.data.db.downloadBytes
import dev.lomio.data.db.hasVision
import dev.lomio.data.partCount
import dev.lomio.domain.MemoryFit
import dev.lomio.engine.DeviceMemory

/** A starter card reads "Added" as soon as the library holds a record (queued, downloading or ready) for its file. */
internal fun RecommendedModel.isAddedTo(library: List<ModelEntity>): Boolean =
  library.any { it.hfRepo == repo && it.hfFile == file }

/**
 * The Models screen for the [library] records and the [starters] list. The view model and the
 * screenshot tests both build their state here, so a card can never show a record and its starter
 * as inconsistent (a model still downloading next to a starter that offers it again).
 */
internal fun modelsUiState(
  library: List<ModelEntity>,
  starters: List<RecommendedModel>,
  activeId: String?,
  loadingPath: String?,
  memory: DeviceMemory,
  importedLabel: String,
  message: String? = null,
): ModelsUiState =
  ModelsUiState(
    models =
      library.map { m ->
        ModelCardState(
          id = m.id,
          name = m.displayName,
          subtitle = if (m.source == ModelSource.HF) m.hfRepo.orEmpty() else importedLabel,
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
              MemoryFit.estimate(ModelRepository.shapeOf(m), ModelsViewModel.DEFAULT_CTX),
              memory.availableBytes,
              memory.totalBytes,
            ),
        )
      },
    recommended =
      starters.map { r ->
        RecommendedCardState(
          model = r,
          fit = MemoryFit.verdict(r.memoryEstimate(ModelsViewModel.DEFAULT_CTX), memory.availableBytes, memory.totalBytes),
          added = r.isAddedTo(library),
        )
      },
    message = message,
  )
