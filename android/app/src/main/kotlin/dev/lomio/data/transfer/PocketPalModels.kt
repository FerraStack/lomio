package dev.lomio.data.transfer

import dev.lomio.data.hf.GgufNames
import dev.lomio.data.hf.HfLimits
import dev.lomio.domain.JsonDepth
import java.io.InputStream
import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A lookup hint, never a download URL, file path to open, or a claim that the bytes match. */
data class HubModel(val repo: String, val file: String? = null) {
  val label: String get() = file?.let { "$repo/$it" } ?: repo
}

/** Reads only model references from PocketPal's Pal export. Prompts, credentials and local paths stay out. */
object PocketPalModels {
  private const val MAX_BYTES = 4 * 1024 * 1024
  private const val MAX_PALS = 128

  // PocketPal's exportPal uses pal_<sanitized name>_v2.0_yyyy-MM-dd_HH-mm-ss.json.
  // The name only selects a local review screen. Explicit picker imports can use any name.
  private val exportName = Regex(
    """pal_[a-zA-Z0-9_]*_v[0-9]{1,3}\.[0-9]{1,3}_[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{2}-[0-9]{2}-[0-9]{2}(?: \([0-9]+\))?\.json"""
  )

  fun isExportName(name: String?) = name != null && name.length <= 255 && exportName.matches(name)

  fun reference(value: String): HubModel? {
    val input = value.trim()
    if (input.length !in 3..2048 || input.any { it.isISOControl() || it == '\\' }) return null
    val url = input.contains("://")
    val path = if (url) {
      val uri = runCatching { URI(input) }.getOrNull() ?: return null
      if (!uri.scheme.equals("https", true) || !uri.rawAuthority.equals("huggingface.co", true)) return null
      uri.path?.removePrefix("/") ?: return null
    } else input
    val parts = path.removeSuffix("/").split('/')
    if (parts.size < 2) return null
    val repo = parts.take(2).joinToString("/")
    if (!HfLimits.isRepoId(repo)) return null
    if (parts.size == 2) return HubModel(repo)
    val file = when {
      parts[2] in listOf("resolve", "blob", "tree") -> {
        // Lomio lists the current main revision. Never silently replace a requested revision.
        if (parts.getOrNull(3) != "main") return null
        if (parts[2] == "tree" && parts.size == 4) return HubModel(repo)
        parts.drop(4).joinToString("/")
      }
      url -> return null
      else -> parts.drop(2).joinToString("/")
    }
    return checked(repo, file)
  }

  private fun checked(repo: String, file: String): HubModel? {
    if (!HfLimits.isRepoId(repo) || !HfLimits.isSafeRepoPath(file) || !file.endsWith(".gguf", true) ||
      file.any { it == '?' || it == '#' || it == '%' || it == ':' || Character.getType(it) == Character.FORMAT.toInt() } ||
      GgufNames.isProjector(file)
    ) return null
    return HubModel(repo, file)
  }

  private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)
    ?.takeIf { it.isString }?.content?.trim()?.takeIf { it.length in 1..2048 }

  private fun model(entry: JsonElement?): HubModel? {
    if (entry is JsonPrimitive && entry.isString) return reference(entry.content)
    val obj = entry as? JsonObject ?: return null
    // An API server can also use owner/model as its ID. It does not identify a Hub repository.
    if (obj.string("origin")?.lowercase() in setOf("local", "remote") ||
      obj["isLocal"]?.toString() == "true" || obj.string("serverId") != null ||
      obj.string("modelType").equals("projection", true)
    ) return null
    val filename = (obj["hfModelFile"] as? JsonObject)?.string("rfilename") ?: obj.string("filename")
    val author = obj.string("author")
    val repo = obj.string("repo")
    val candidates = listOfNotNull(
      obj.string("downloadUrl"), obj.string("hfUrl"), obj.string("id"),
      (obj["hfModel"] as? JsonObject)?.string("id"),
      if (repo != null && '/' in repo) repo else if (author != null && repo != null) "$author/$repo" else null,
    ).mapNotNull(::reference)
    val target = candidates.firstOrNull { it.file != null } ?: candidates.firstOrNull() ?: return null
    return if (target.file != null || filename == null) target else checked(target.repo, filename)
  }

  /** Bounded read even for a document provider with an absent or incorrect size. */
  fun read(input: InputStream): List<HubModel> {
    val data = ByteArray(MAX_BYTES + 1)
    var count = 0
    while (count < data.size) {
      val n = input.read(data, count, data.size - count)
      if (n < 0) break
      require(n > 0)
      count += n
    }
    require(count <= MAX_BYTES)
    val text = data.decodeToString(0, count, throwOnInvalidSequence = true).removePrefix("\uFEFF")
    require(!JsonDepth.exceeds(text))
    val root = Json.parseToJsonElement(text)
    val pals = when (root) {
      is JsonArray -> root
      is JsonObject -> root["pals"] as? JsonArray ?: listOf(root)
      else -> return emptyList()
    }
    require(pals.size <= MAX_PALS)
    return pals.filterIsInstance<JsonObject>().flatMap { pal ->
      listOfNotNull(model(pal["defaultModel"]), model(pal["promptGenerationModel"]))
    }.distinct()
  }
}
