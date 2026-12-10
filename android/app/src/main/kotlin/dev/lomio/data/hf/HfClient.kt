package dev.lomio.data.hf

import dev.lomio.domain.JsonDepth
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.decodeToSequence
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

enum class HfSort(val apiValue: String, val label: String) {
  TRENDING("trendingScore", "Trending"),
  DOWNLOADS("downloads", "Downloads"),
  LIKES("likes", "Likes"),
  UPDATED("lastModified", "Recently updated"),
}

data class HfModel(
  val id: String,
  val author: String,
  val downloads: Long,
  val likes: Long,
  val lastModified: String?,
  val gated: Boolean,
)

data class HfFile(
  val repo: String,
  val path: String,
  val sizeBytes: Long,
  /** LFS oid = sha256 of the file content. */
  val sha256: String?,
  /** Commit the listing came from; downloads are pinned to it. Null = resolve at download. */
  val revision: String? = null,
  /**
   * For a model split into several GGUF files (`name-00001-of-00003.gguf`, llama.cpp's
   * gguf-split naming): every part in order, this one (the first) included. [sizeBytes] is then
   * the total. Empty for an ordinary single file. See [Shards.group].
   */
  val parts: List<HfFile> = emptyList(),
) {
  /** A split model with every part present in the listing (loadable from the first part). */
  val isSplit: Boolean
    get() = parts.size > 1

  /** A part of a split model whose other parts are missing from the listing. */
  val isIncompleteSplit: Boolean
    get() = splitPart != null && parts.size != splitPart!!.second

  val fileName: String
    get() = path.substringAfterLast('/')

  val quant: String?
    get() = GgufNames.quant(fileName)

  val isProjector: Boolean
    get() = GgufNames.isProjector(fileName)

  val splitPart: Pair<Int, Int>?
    get() = GgufNames.splitPart(fileName)
}

/**
 * Vision projectors: a repo that ships an `mmproj*.gguf` next to its weights is a vision model
 * (the llama.cpp / ggml-org convention). One projector serves every quant of the model.
 */
object Projectors {
  /** Projector quant preference: Q8_0 is the usual small-and-good choice, then f16/bf16. */
  private val PREFERENCE = listOf("Q8_0", "F16", "BF16")

  /** The projector to download with a model from [files] (a repo listing), or null if none. */
  fun pick(files: List<HfFile>): HfFile? {
    val candidates = files.filter { it.isProjector && it.splitPart == null }
    if (candidates.isEmpty()) return null
    for (q in PREFERENCE) {
      candidates.filter { projectorQuant(it.fileName) == q }.minByOrNull { it.sizeBytes }?.let { return it }
    }
    // Unknown naming: the smallest that isn't f32.
    return candidates.filter { projectorQuant(it.fileName) != "F32" }.minByOrNull { it.sizeBytes }
      ?: candidates.minByOrNull { it.sizeBytes }
  }

  /** "mmproj-model-f16.gguf" -> "F16"; "mmproj-SmolVLM-256M-Instruct-Q8_0.gguf" -> "Q8_0". */
  fun projectorQuant(fileName: String): String? =
    GgufNames.quant(fileName)
      ?: Regex("(?i)[-_.](f16|bf16|f32)\\.gguf$").find(fileName)?.groupValues?.get(1)?.uppercase()
}

/** Groups the parts of split GGUF models in a repo listing into one entry per model. */
object Shards {
  /**
   * Single files stay as they are. The parts of a split model become one [HfFile]: the first
   * part, with [HfFile.parts] = all parts in order and [HfFile.sizeBytes] = their total. A
   * group with missing parts keeps its first part only, so the UI can say it's incomplete.
   */
  fun group(files: List<HfFile>): List<HfFile> {
    val (split, single) = files.partition { it.splitPart != null }
    val groups =
      split
        .groupBy { Triple(it.path.substringBeforeLast('/', ""), GgufNames.splitBase(it.fileName), it.splitPart!!.second) }
        .map { (key, parts) ->
          val sorted = parts.sortedBy { it.splitPart!!.first }
          val complete = sorted.map { it.splitPart!!.first } == (1..key.third).toList()
          val first = sorted.first()
          if (complete) first.copy(sizeBytes = sorted.sumOf { it.sizeBytes }, parts = sorted) else first
        }
    return (single + groups).sortedBy { it.sizeBytes }
  }
}

object GgufNames {
  private val QUANT =
    Regex(
      "(?i)(?:^|[-_.])((?:IQ[1-4]_(?:XXS|XS|S|M|NL)|Q[2-8]_K(?:_[SMLX]{1,2})?|Q2_0|Q[4-8]_[01]|F16|BF16|F32|MXFP4|TQ[12]_0))(?=[-_.]|$)"
    )
  private val SPLIT = Regex("-(\\d{5})-of-(\\d{5})\\.gguf$", RegexOption.IGNORE_CASE)

  /** `mmproj` as a whole name part: "mmproj-m-f16.gguf" and "Model-mmproj-Q8_0.gguf" both count. */
  private val PROJECTOR = Regex("(?:^|[-_.])mmproj[-_.]", RegexOption.IGNORE_CASE)

  /** True for a vision projector file; the one definition shared by repo listings and the starter catalog. */
  fun isProjector(fileName: String): Boolean = PROJECTOR.containsMatchIn(fileName.substringAfterLast('/'))

  fun quant(fileName: String): String? = QUANT.find(fileName)?.groupValues?.get(1)?.uppercase()

  fun splitPart(fileName: String): Pair<Int, Int>? =
    SPLIT.find(fileName)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }

  /** "Qwen3-32B-Q4_K_M-00001-of-00003.gguf" -> "Qwen3-32B-Q4_K_M" (unchanged if not split). */
  fun splitBase(fileName: String): String = fileName.replace(SPLIT, "").removeSuffix(".gguf").removeSuffix(".GGUF")

  /** "Qwen3-1.7B-Q4_K_M.gguf" -> "Qwen3 1.7B" (the part suffix of a split file is dropped). */
  fun displayName(fileName: String): String {
    var base = splitBase(fileName)
    quant(fileName)?.let { q -> base = base.replace(Regex("[-_.]$q$", RegexOption.IGNORE_CASE), "") }
    return base.replace('_', ' ').replace('-', ' ').trim()
  }
}

/** A reply from the Hub that Lomio refuses: too large, not the expected JSON, or carrying unsafe values. */
open class HfApiException(message: String) : IOException(message)

/** The Hub answered a request with an HTTP error. */
class HubStatusException(val code: Int) : IOException("Hugging Face returned HTTP $code")

/** Not `owner/name`: refused before any request. */
class HfRepoIdException(val repo: String) : HfApiException("Not a Hugging Face repository id: $repo")

/** A reply nested past what the JSON parser is given ([JsonDepth]). */
class HfReplyTooDeepException(what: String) : HfApiException("Hugging Face sent a $what reply that is nested too deeply")

/** A reply body over [HfLimits.MAX_BODY_BYTES]. */
class HfReplyTooLargeException : HfApiException("Hugging Face sent a reply that is too large")

/** A revision reply whose sha is not a commit id. */
class HfCommitIdException : HfApiException("Hugging Face sent an invalid commit id")

/** A repository lists more than Lomio shows: refused as a whole, so no part of a model is silently left out. */
class HfListingLimitException(val repo: String) :
  HfApiException("$repo lists more than ${HfLimits.MAX_FILES} GGUF files (or ${HfLimits.MAX_TREE_ENTRIES} entries): too many to show")

/**
 * What a Hub reply may contain before Lomio refuses it. The Hub is trusted to be the Hub, but its
 * replies are parsed as untrusted data: a mirror, a proxy or a bug can send anything, and none of it
 * may crash the app, hang it, or allocate without bound.
 */
object HfLimits {
  /** Largest reply body read into memory (a 20,000-file listing is about 4 MB). */
  const val MAX_BODY_BYTES = 8L * 1024 * 1024

  /** Models kept from one search reply, however many it holds. */
  const val MAX_MODELS = 200

  /**
   * GGUF files one repository listing may hold (weights, split parts and projectors together). A
   * listing over it is refused with a message, not cut off: a cut would drop whatever came last
   * (the projector, the rest of a split model) without telling anyone.
   */
  const val MAX_FILES = 2_000

  /** Entries of one tree reply looked at, of any kind; a listing past it is not a model repository. */
  const val MAX_TREE_ENTRIES = 100_000

  const val MAX_PATH_CHARS = 512
  const val MAX_FIELD_CHARS = 128

  /** Largest single file believed (2 TB); anything above is a corrupt size, not a model. */
  const val MAX_FILE_BYTES = 1L shl 41

  private val REPO_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,95}/[A-Za-z0-9][A-Za-z0-9._-]{0,95}")
  private val COMMIT = Regex("[0-9a-fA-F]{6,64}")

  /** `owner/name` as the Hub spells it; blocks `..`, `?`, `#`, `%` and extra segments in a URL path. */
  fun isRepoId(id: String): Boolean = REPO_ID.matches(id)

  fun isCommitSha(sha: String): Boolean = COMMIT.matches(sha)

  /** A relative path inside a repo: no `..`, no empty segment, no backslash, no control characters. */
  fun isSafeRepoPath(path: String): Boolean =
    path.isNotEmpty() &&
      path.length <= MAX_PATH_CHARS &&
      !path.startsWith('/') &&
      path.none { it < ' ' || it == '\u007F' || it == '\\' } &&
      path.split('/').none { it.isEmpty() || it == "." || it == ".." }
}

/**
 * Minimal Hugging Face Hub client: the three endpoints PocketPal uses (RESEARCH.md §6).
 * The bearer token is only ever sent to huggingface.co, never to a mirror.
 */
/** Result of checking a Hugging Face token against `/api/whoami-v2`. */
sealed interface TokenCheck {
  data class Valid(val user: String) : TokenCheck

  /** Hugging Face refused the token (HTTP 401/403). */
  data class Rejected(val code: Int) : TokenCheck

  /** [cause] says why; the screen words it in the app's language. */
  data class Unreachable(val cause: IOException) : TokenCheck
}

class HfClient(
  private val http: OkHttpClient,
  private val baseUrl: String = DEFAULT_BASE_URL,
  private val token: () -> String? = { null },
) {
  private val json = Json { ignoreUnknownKeys = true }

  @OptIn(ExperimentalSerializationApi::class)
  suspend fun search(
    query: String,
    sort: HfSort = HfSort.TRENDING,
    author: String? = null,
    limit: Int = 30,
  ): List<HfModel> {
    val url =
      base()
        .newBuilder()
        .addPathSegments("api/models")
        .apply { if (query.isNotBlank()) addQueryParameter("search", query.trim()) }
        .apply { if (!author.isNullOrBlank()) addQueryParameter("author", author.trim()) }
        .addQueryParameter("filter", "gguf")
        .addQueryParameter("sort", sort.apiValue)
        .addQueryParameter("direction", "-1")
        .addQueryParameter("limit", limit.toString())
        .build()
    val text = get(url)
    if (JsonDepth.exceeds(text)) throw HfReplyTooDeepException("search")
    // Decoded one entry at a time and stopped at the cap: what follows it is never built.
    return try {
      json
        .decodeToSequence(text.byteInputStream(), ApiModel.serializer(), DecodeSequenceMode.ARRAY_WRAPPED)
        .searchResults()
    } catch (e: IllegalArgumentException) { // SerializationException is one
      throw HfApiException("Hugging Face sent a search reply Lomio can't read")
    }
  }

  private fun Sequence<ApiModel>.searchResults(): List<HfModel> =
    this
      // An id that is not `owner/name` would be opened as a URL path later: dropped, not repaired.
      .filter { HfLimits.isRepoId(it.id) }
      .take(HfLimits.MAX_MODELS)
      .map {
        HfModel(
          id = it.id,
          author = it.author?.takeIf { a -> a.isNotBlank() && a.length <= HfLimits.MAX_FIELD_CHARS } ?: it.id.substringBefore('/'),
          downloads = (it.downloads ?: 0L).coerceAtLeast(0L),
          likes = (it.likes ?: 0L).coerceAtLeast(0L),
          lastModified = it.lastModified?.takeIf { d -> d.length <= HfLimits.MAX_FIELD_CHARS },
          gated = it.gated?.let { g -> (g as? JsonPrimitive)?.booleanOrNull ?: true } ?: false,
        )
      }
      .toList()

  /**
   * Commit sha that [revision] (a branch or tag) currently points to. A caller that has read the
   * stored token itself passes it as [token]; it goes to huggingface.co only, like any request.
   */
  suspend fun commitSha(repo: String, revision: String = "main", token: String? = this.token()): String {
    requireRepo(repo)
    val url =
      base().newBuilder().addPathSegments("api/models").addPathSegments(repo).addPathSegment("revision").addPathSegment(revision).build()
    val sha = decode<ApiRevision>(get(url, token), "revision").sha
    // The sha goes into later URLs and is stored with the model: only a real commit id is accepted.
    if (!HfLimits.isCommitSha(sha)) throw HfCommitIdException()
    return sha
  }

  /**
   * GGUF files in a repo with sizes and sha256, sorted by size, listed at the commit [revision]
   * currently resolves to (so a later download fetches exactly these bytes).
   */
  suspend fun ggufFiles(repo: String, revision: String = "main"): List<HfFile> {
    requireRepo(repo)
    val sha = runCatching { commitSha(repo, revision) }.getOrNull()
    val url =
      base()
        .newBuilder()
        .addPathSegments("api/models")
        .addPathSegments(repo)
        .addPathSegment("tree")
        .addPathSegment(sha ?: revision)
        .addQueryParameter("recursive", "true")
        .build()
    return ggufFilesIn(repo, sha, get(url))
  }

  /**
   * The GGUF files of a tree reply, smallest first. The reply is decoded one entry at a time, so
   * what is held is the GGUF files found, never the whole listing; looking at more than
   * [HfLimits.MAX_TREE_ENTRIES] entries or keeping more than [HfLimits.MAX_FILES] files is an
   * [HfListingLimitException], not a silent cut.
   */
  @OptIn(ExperimentalSerializationApi::class)
  private fun ggufFilesIn(repo: String, sha: String?, text: String): List<HfFile> {
    if (JsonDepth.exceeds(text)) throw HfReplyTooDeepException("file list")
    val found = ArrayList<HfFile>()
    var seen = 0
    try {
      for (e in json.decodeToSequence(text.byteInputStream(), ApiTreeEntry.serializer(), DecodeSequenceMode.ARRAY_WRAPPED)) {
        if (++seen > HfLimits.MAX_TREE_ENTRIES) throw HfListingLimitException(repo)
        if (e.type != "file" || !e.path.endsWith(".gguf", ignoreCase = true)) continue
        // The path becomes a file name and a URL: a path that escapes the repo is dropped, not cleaned.
        if (!HfLimits.isSafeRepoPath(e.path)) continue
        // A size that is missing, zero, negative or absurd is a corrupt entry: without the true size the
        // download can't tell the file from a stream that never ends, so the file isn't offered at all.
        val size = e.lfs?.size ?: e.size ?: 0L
        if (size !in 1..HfLimits.MAX_FILE_BYTES) continue
        // A hash that is not a short printable token is a corrupt entry too.
        val oid = e.lfs?.oid
        if (oid != null && (oid.length > HfLimits.MAX_FIELD_CHARS || oid.any { it <= ' ' || it == '\u007F' })) continue
        if (found.size >= HfLimits.MAX_FILES) throw HfListingLimitException(repo)
        found += HfFile(repo, e.path, size, oid, sha)
      }
    } catch (e: HfApiException) {
      throw e
    } catch (e: IllegalArgumentException) { // SerializationException is one
      throw HfApiException("Hugging Face sent a file list reply Lomio can't read")
    }
    return found.sortedBy { it.sizeBytes }
  }

  private fun requireRepo(repo: String) {
    if (!HfLimits.isRepoId(repo)) throw HfRepoIdException(repo.take(80))
  }

  /** Parses [text] as [T]; any JSON that doesn't fit becomes one [HfApiException], not a crash. */
  private inline fun <reified T> decode(text: String, what: String): T {
    if (JsonDepth.exceeds(text)) throw HfReplyTooDeepException(what)
    return try {
      json.decodeFromString<T>(text)
    } catch (e: IllegalArgumentException) { // SerializationException is one
      throw HfApiException("Hugging Face sent a $what reply Lomio can't read")
    }
  }

  fun downloadUrl(repo: String, path: String, revision: String = "main"): String =
    base()
      .newBuilder()
      .addPathSegments(repo)
      .addPathSegment("resolve")
      .addPathSegment(revision)
      .addPathSegments(path)
      .build()
      .toString()

  /** Asks Hugging Face who [token] belongs to. Never throws. */
  suspend fun checkToken(token: String): TokenCheck =
    withContext(Dispatchers.IO) {
      val url = base().newBuilder().addPathSegments("api/whoami-v2").build()
      val req = Request.Builder().url(url).header("Authorization", "Bearer ${token.trim()}").build()
      try {
        http.newCall(req).execute().use { resp ->
          when {
            resp.code == 401 || resp.code == 403 -> TokenCheck.Rejected(resp.code)
            !resp.isSuccessful -> TokenCheck.Unreachable(HubStatusException(resp.code))
            else -> TokenCheck.Valid(decode<ApiWhoAmI>(readBounded(resp), "account").name.take(HfLimits.MAX_FIELD_CHARS))
          }
        }
      } catch (e: IOException) {
        TokenCheck.Unreachable(e)
      }
    }

  @Serializable private data class ApiWhoAmI(val name: String)

  /** Headers for a download request to [url]; adds the token only for huggingface.co. */
  fun authHeaders(url: String, token: String? = this.token()): Map<String, String> {
    val t = token?.takeIf { it.isNotBlank() } ?: return emptyMap()
    return if (isOfficialHost(url.toHttpUrl())) mapOf("Authorization" to "Bearer $t") else emptyMap()
  }

  private fun base(): HttpUrl = baseUrl.toHttpUrl()

  private suspend fun get(url: HttpUrl, token: String? = this.token()): String =
    withContext(Dispatchers.IO) {
      val req = Request.Builder().url(url).apply {
        authHeaders(url.toString(), token).forEach { (k, v) -> header(k, v) }
      }.build()
      http.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) throw HubStatusException(resp.code)
        readBounded(resp)
      }
    }

  /** The body as text, refusing more than [HfLimits.MAX_BODY_BYTES] without buffering past that. */
  private fun readBounded(resp: Response): String {
    val body = resp.body
    if (body.contentLength() > HfLimits.MAX_BODY_BYTES) throw HfReplyTooLargeException()
    val source = body.source()
    // A chunked reply has no length up front: ask for one byte more than allowed and see if it exists.
    source.request(HfLimits.MAX_BODY_BYTES + 1)
    if (source.buffer.size > HfLimits.MAX_BODY_BYTES) throw HfReplyTooLargeException()
    return source.readUtf8()
  }

  @Serializable
  private data class ApiModel(
    val id: String,
    val author: String? = null,
    val downloads: Long? = null,
    val likes: Long? = null,
    val lastModified: String? = null,
    // false | "auto" | "manual"
    val gated: JsonElement? = null,
  )

  @Serializable private data class ApiRevision(val sha: String)

  @Serializable
  private data class ApiTreeEntry(
    val type: String,
    val path: String,
    val size: Long? = null,
    val lfs: Lfs? = null,
  )

  @Serializable
  private data class Lfs(
    val oid: String? = null,
    val size: Long? = null,
    @SerialName("pointerSize") val pointerSize: Long? = null,
  )

  companion object {
    const val DEFAULT_BASE_URL = "https://huggingface.co"

    fun isOfficialHost(url: HttpUrl): Boolean =
      url.isHttps && (url.host == "huggingface.co" || url.host.endsWith(".huggingface.co"))
  }
}
