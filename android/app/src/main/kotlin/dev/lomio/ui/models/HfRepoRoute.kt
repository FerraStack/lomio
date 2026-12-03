package dev.lomio.ui.models

import dev.lomio.data.ModelRepository
import dev.lomio.data.db.ModelEntity
import dev.lomio.data.hf.HfFile
import dev.lomio.data.hf.Projectors
import dev.lomio.data.hf.Shards

/**
 * The two ways a model gets queued from the Models screen, and what each brings along. Neither
 * takes a projector from its caller: a starter card brings the projector its catalog entry pins,
 * and a file picked from an open repository brings that repository's own projector.
 */
class HfRepoRoute(private val models: ModelRepository) {
  /** [projector] comes with every row of [weights]; projector files are never rows themselves. */
  class Listing(val projector: HfFile?, val weights: List<HfFile>)

  private var openListing: Listing? = null

  /** Lists an opened repository. The parts of a split model become one row (downloaded together, loaded via part 1). */
  fun open(files: List<HfFile>): Listing =
    Listing(Projectors.pick(files), Shards.group(files.filter { !it.isProjector })).also { openListing = it }

  /** The repository screen was left: later picks bring no projector until another repository is opened. */
  fun close() {
    openListing = null
  }

  /** A starter card: the weights and the projector its catalog entry pins. */
  suspend fun download(starter: RecommendedModel): ModelEntity = models.download(starter.toHfFile(), starter.toProjectorFile())

  /**
   * A file picked from the open repository, with that repository's projector (only one from the same repository).
   *
   * @throws IllegalArgumentException when [file] is itself a projector: those only download next
   *   to weights, never as a model.
   */
  suspend fun download(file: HfFile): ModelEntity {
    require(!file.isProjector) { "${file.fileName} is a vision projector, not a model" }
    return models.download(file, openListing?.projector?.takeIf { it.repo == file.repo })
  }
}
