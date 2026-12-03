package dev.lomio.ui.models

import dev.lomio.data.ModelRepository
import dev.lomio.data.db.ModelEntity
import dev.lomio.data.hf.HfFile
import dev.lomio.data.hf.Projectors
import dev.lomio.data.hf.Shards

/**
 * The Hugging Face repository route of the Models screen: which files a repo listing offers as
 * models, and what picking one queues. Starter cards pin their own projector and go through
 * [download] as well, so both routes queue weights and projector the same way.
 */
class HfRepoRoute(private val models: ModelRepository) {
  /** [projector] comes with every row of [weights]; projector files are never rows themselves. */
  class Listing(val projector: HfFile?, val weights: List<HfFile>)

  /** The parts of a split model become one row (downloaded together, loaded via part 1). */
  fun listing(files: List<HfFile>): Listing =
    Listing(Projectors.pick(files), Shards.group(files.filter { !it.isProjector }))

  /**
   * Queues [file]. [starterProjector] is the pinned projector of a starter card; for a file picked
   * from an open repo the repo's [repoProjector] comes along instead (only from the same repo).
   *
   * @throws IllegalArgumentException when [file] is itself a projector: those only download next
   *   to weights, never as a model.
   */
  suspend fun download(file: HfFile, starterProjector: HfFile?, repoProjector: HfFile?): ModelEntity {
    require(!file.isProjector) { "${file.fileName} is a vision projector, not a model" }
    val projector = starterProjector ?: repoProjector?.takeIf { it.repo == file.repo }
    return models.download(file, projector)
  }
}
