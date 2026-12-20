package dev.lomio.ui.models

import android.content.Context
import android.util.Log
import dev.lomio.data.hf.GgufNames
import dev.lomio.data.hf.HfFile
import dev.lomio.domain.MemoryFit
import dev.lomio.domain.ModelShape
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Size class of a starter model; the weights decide it (see docs/recommended-models.md). */
enum class ModelTier {
  TINY,
  SMALL,
  MEDIUM,
}

/** The vision projector (mmproj GGUF) that downloads next to the weights, from the same repo. */
data class RecommendedProjector(val file: String, val sizeBytes: Long, val sha256: String)

/**
 * A curated starter model with one concrete file, so it downloads with one tap. Parsed from
 * `assets/recommended_models.json` ([RecommendedCatalog]); the file is pinned to [revision].
 */
data class RecommendedModel(
  val repo: String,
  val file: String,
  val title: String,
  val quant: String,
  val sizeBytes: Long,
  val sha256: String,
  val revision: String,
  val tier: ModelTier,
  /** Nominal device RAM target (GB), not a promise of fit with the device's available memory. */
  val minRamGb: Int,
  val projector: RecommendedProjector? = null,
  /** One sentence per language code ("en" is always present). */
  val descriptions: Map<String, String> = mapOf("en" to ""),
  /** False: listed and downloadable, but first-run setup never picks it for the user. */
  val preselect: Boolean = true,
  val coding: Boolean = false,
) {
  val vision: Boolean
    get() = projector != null

  /** What one tap downloads: weights plus the projector. */
  val totalBytes: Long
    get() = sizeBytes + (projector?.sizeBytes ?: 0)

  /** The pre-download estimate, before the app can read the local GGUF header. */
  fun memoryEstimate(nCtx: Int) =
    MemoryFit.estimate(
      ModelShape(sizeBytes, null, null, null, null, projectorBytes = projector?.sizeBytes ?: 0),
      nCtx,
    )

  /** The note in [language] (an ISO code like "uk"), English when that language has none. */
  fun note(language: String): String = descriptions[language] ?: descriptions.getValue("en")

  fun toHfFile() = HfFile(repo, file, sizeBytes, sha256, revision)

  fun toProjectorFile() = projector?.let { HfFile(repo, it.file, it.sizeBytes, it.sha256, revision) }
}

/** Reads the bundled starter list. Pure parsing lives in [parse] so it can be tested on its own. */
object RecommendedCatalog {
  const val ASSET = "recommended_models.json"
  const val CODING = "coding_models.json"

  @Serializable private class FileDto(val file: String, val sizeBytes: Long, val sha256: String)

  @Serializable
  private class EntryDto(
    val name: String,
    val repo: String,
    val revision: String,
    val file: String,
    val sizeBytes: Long,
    val sha256: String,
    val quant: String,
    val tier: String,
    val minRamGb: Int,
    val projector: FileDto? = null,
    val description: Map<String, String>,
    val preselect: Boolean = true,
  )

  @Serializable private class CatalogDto(val version: Int, val models: List<EntryDto>)

  private val json = Json { ignoreUnknownKeys = true }
  private val sha256Pattern = Regex("[0-9a-f]{64}")
  private val revisionPattern = Regex("[0-9a-f]{40}")

  /** @throws IllegalArgumentException (or a serialization error) when the file is malformed. */
  fun parse(text: String): List<RecommendedModel> {
    val catalog = json.decodeFromString<CatalogDto>(text)
    require(catalog.version == 1) { "unsupported catalog version ${catalog.version}" }
    return catalog.models.map { e ->
      val id = "${e.repo}/${e.file}"
      require(e.name.isNotBlank() && e.repo.contains('/') && e.file.endsWith(".gguf") && e.quant.isNotBlank()) { "$id: bad name, repo, file or quant" }
      require(GgufNames.splitPart(e.file) == null) { "$id: catalog weights must be a single GGUF" }
      require(revisionPattern.matches(e.revision)) { "$id: revision must be a 40-character commit sha" }
      require(e.sizeBytes > 0 && sha256Pattern.matches(e.sha256)) { "$id: bad size or sha256" }
      require(e.minRamGb > 0) { "$id: minRamGb must be positive" }
      val tier = ModelTier.entries.firstOrNull { it.name.equals(e.tier, ignoreCase = true) } ?: throw IllegalArgumentException("$id: unknown tier ${e.tier}")
      require(!e.description["en"].isNullOrBlank() && e.description.values.none { it.isBlank() }) { "$id: description needs a non-blank \"en\" entry" }
      e.projector?.let {
        require(it.file.endsWith(".gguf") && GgufNames.isProjector(it.file) && it.file != e.file) {
          "$id: projector file must be a separate mmproj GGUF"
        }
        require(GgufNames.splitPart(it.file) == null) { "$id: catalog projector must be a single GGUF" }
        require(it.sizeBytes > 0 && sha256Pattern.matches(it.sha256)) { "$id: bad projector size or sha256" }
      }
      RecommendedModel(
        repo = e.repo,
        file = e.file,
        title = e.name,
        quant = e.quant,
        sizeBytes = e.sizeBytes,
        sha256 = e.sha256,
        revision = e.revision,
        tier = tier,
        minRamGb = e.minRamGb,
        projector = e.projector?.let { RecommendedProjector(it.file, it.sizeBytes, it.sha256) },
        descriptions = e.description,
        preselect = e.preselect,
      )
    }.also { models ->
      require(models.map { it.repo to it.file }.toSet().size == models.size) { "duplicate model entries" }
    }
  }

  /**
   * The list bundled in the APK. A broken file (caught by the unit test, so only a bad build) hides
   * the starter list instead of crashing the app.
   */
  fun load(context: Context, coding: Boolean = false): List<RecommendedModel> =
    runCatching {
      val name = if (coding) CODING else ASSET
      val entries = parse(context.assets.open(name).bufferedReader().use { it.readText() })
      if (coding) entries.map { it.copy(coding = true, preselect = false) } else entries
    }
      .onFailure { Log.e("RecommendedCatalog", "cannot read $ASSET", it) }
      .getOrDefault(emptyList())
}
