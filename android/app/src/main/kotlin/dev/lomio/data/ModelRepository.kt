package dev.lomio.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.ModelEntity
import dev.lomio.data.db.ModelSettingsEntity
import dev.lomio.data.db.ModelSource
import dev.lomio.data.db.ModelState
import dev.lomio.data.db.downloadBytes
import dev.lomio.data.download.DownloadScheduler
import dev.lomio.data.download.DownloadWorker
import dev.lomio.data.download.InsufficientStorageException
import dev.lomio.data.hf.GgufNames
import dev.lomio.data.hf.HfFile
import dev.lomio.domain.GenerationSettings
import dev.lomio.domain.ContextConfig
import dev.lomio.domain.LoadSettings
import dev.lomio.domain.ModelShape
import dev.lomio.domain.SettingsJson
import dev.lomio.llama.GgufHeader
import dev.lomio.llama.FlashAttention
import dev.lomio.llama.GgufMetadata
import dev.lomio.llama.InvalidModelFileException
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Reads GGUF header metadata; the real implementation is native (llama.cpp gguf API). */
fun interface GgufReader {
  fun read(path: String): GgufMetadata?
}

class ModelRepository(
  private val context: Context,
  private val db: LomioDatabase,
  private val downloads: DownloadScheduler,
  private val gguf: GgufReader,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  private val dao = db.models()

  /** The last vocabulary size read from a header, keyed by path and modification time. */
  @Volatile private var lastVocab: Pair<Pair<String, Long>, Int>? = null

  /**
   * [shapeOf] plus what only the file's header knows and only [config] needs: with flash attention
   * off, the vocabulary size. An unreadable header leaves it unknown (the larger estimate).
   */
  suspend fun shapeFor(m: ModelEntity, config: ContextConfig): ModelShape {
    val shape = shapeOf(m)
    val path = m.filePath
    if (config.flashAttention != FlashAttention.OFF || path == null) return shape
    val vocab =
      withContext(Dispatchers.IO) {
        val key = path to File(path).lastModified()
        lastVocab?.takeIf { it.first == key }?.second
          ?: runCatching { gguf.read(path)?.nVocab }.getOrNull()?.also { lastVocab = key to it }
      }
    return shape.copy(nVocab = vocab)
  }

  /**
   * In noBackupFilesDir: multi-GB models must never go into cloud backup or device-to-device
   * transfer (see also res/xml/data_extraction_rules.xml).
   */
  val modelsDir: File
    get() = File(context.noBackupFilesDir, "models")

  fun observeModels(): Flow<List<ModelEntity>> = dao.observeAll()

  suspend fun get(id: String): ModelEntity? = dao.get(id)

  suspend fun all(): List<ModelEntity> = dao.observeAll().first()

  /**
   * Destination for a Hugging Face file: `models/hf_<owner>_<repo>/<file>` for a file at the top of the
   * repository, and `models/hf_<owner>_<repo>/sub_<folder>/<file>` for one inside a folder (the folder
   * escaped so that two folders never share a name). The folder is part of the destination because
   * repositories keep the same file name in several folders (`Q4_K_M/model-00001-of-00002.gguf`,
   * `Q8_0/model-00001-of-00002.gguf`): by file name alone those would be one file on disk, and a
   * download of one would replace the other's weights.
   */
  fun hfDestination(repo: String, path: String): File {
    val repoDir = File(modelsDir, "hf_" + repo.replace("/", "_"))
    val folder = path.substringBeforeLast('/', "")
    val name = path.substringAfterLast('/')
    if (folder.isEmpty()) return File(repoDir, name)
    return File(File(repoDir, folderDirName(folder)), name)
  }

  /**
   * The destination for [file] (all its parts) such that no other model already owns any
   * of the files it would write. Normally [hfDestination]; if another model's row still points at one of
   * those paths (a download made before folders counted, say), a numbered sibling folder is used instead.
   * The projector keeps its own destination: sharing one between quants of a repository is by design.
   */
  private suspend fun freeDestination(file: HfFile): File {
    val owned = dao.observeAll().first().filter { it.hfRepo != file.repo || it.hfFile != file.path }.flatMap { ModelFiles.owned(it) }.map { it.absoluteFile.normalize().path }.toSet()
    val first = hfDestination(file.repo, file.path)
    var dir = first.parentFile!!
    var n = 1
    while (true) {
      val names = (file.parts.ifEmpty { listOf(file) }).map { it.fileName }
      if (names.none { File(dir, it).absoluteFile.normalize().path in owned }) return File(dir, first.name)
      dir = File(first.parentFile!!.parentFile, first.parentFile!!.name + "~" + n++)
    }
  }

  /**
   * Queues [file] (and its vision projector [mmproj], if the repo has one) for download.
   *
   * @throws InsufficientStorageException before anything is enqueued if the files can't fit.
   */
  suspend fun download(file: HfFile, mmproj: HfFile? = null): ModelEntity {
    val existing = dao.findByHf(file.repo, file.path)
    val free = withContext(Dispatchers.IO) { modelsDir.apply { mkdirs() }.usableSpace }
    val total = file.sizeBytes + (mmproj?.sizeBytes ?: existing?.mmprojSize ?: 0)
    val needed = total - (existing?.bytesDone ?: 0) + DownloadWorker.STORAGE_MARGIN_BYTES
    if (needed > free) throw InsufficientStorageException(needed, free)
    val model =
      (existing
          ?: ModelEntity(
            id = UUID.randomUUID().toString(),
            source = ModelSource.HF,
            hfRepo = file.repo,
            hfFile = file.path,
            hfRevision = file.revision,
            displayName = GgufNames.displayName(file.fileName),
            filePath = freeDestination(file).absolutePath,
            sizeBytes = file.sizeBytes,
            sha256 = file.sha256,
            state = ModelState.REMOTE,
            quant = file.quant,
            createdAt = clock(),
            // A split model: every part, downloaded into the same folder, loaded via the first.
            shards = ModelFiles.encodeShards(file.parts.map { Shard(it.path, it.sizeBytes, it.sha256) }),
          ))
        .let { m ->
          if (mmproj == null || m.mmprojFile != null) m
          else
            m.copy(
              mmprojFile = mmproj.path,
              mmprojPath = hfDestination(mmproj.repo, mmproj.path).absolutePath,
              mmprojSize = mmproj.sizeBytes,
              mmprojSha256 = mmproj.sha256,
            )
        }
        .copy(state = ModelState.QUEUED, errorMessage = null)
    dao.upsert(model)
    downloads.enqueue(model.id, model.downloadBytes - model.bytesDone)
    return model
  }

  suspend fun pause(id: String) {
    downloads.cancel(id)
    val m = dao.get(id) ?: return
    if (m.state == ModelState.DOWNLOADING || m.state == ModelState.QUEUED) {
      dao.updateProgress(id, ModelState.PAUSED, m.bytesDone)
    }
  }

  suspend fun resume(id: String) {
    val m = dao.get(id) ?: return
    dao.updateProgress(id, ModelState.QUEUED, m.bytesDone)
    downloads.enqueue(id, m.downloadBytes - m.bytesDone)
  }

  /** Cancels any download and removes the model, its files (projector included) and settings. */
  suspend fun delete(id: String) {
    downloads.cancel(id)
    val m = dao.get(id) ?: return
    withContext(Dispatchers.IO) {
      // The projector may be shared with another quant of the same repo: keep it then.
      val projectorShared =
        m.mmprojPath != null && dao.observeAll().first().any { it.id != id && it.mmprojPath == m.mmprojPath }
      val files = ModelFiles.weights(m).map { it.path } + listOfNotNull(m.mmprojPath.takeIf { !projectorShared })
      files.forEach { path ->
        val f = File(path)
        // Only delete files we own (inside app storage).
        if (f.canonicalPath.startsWith(modelsDir.canonicalPath)) {
          f.delete()
          File("$path.part").delete()
          File("$path.part.etag").delete()
          // The folder, and the repository folder above it once it is empty too (never models/ itself).
          var parent = f.parentFile
          while (parent != null && parent.canonicalPath != modelsDir.canonicalPath && parent.list().isNullOrEmpty()) {
            parent.delete()
            parent = parent.parentFile
          }
        }
      }
    }
    dao.delete(id)
  }

  suspend fun rename(id: String, name: String) = dao.rename(id, name.trim())

  suspend fun touch(id: String) = dao.touch(id, clock())

  /** Copies a GGUF picked with the Storage Access Framework into app storage. */
  suspend fun importLocal(uri: Uri): ModelEntity =
    withContext(Dispatchers.IO) {
      val resolver = context.contentResolver
      var rawName: String? = null
      var size = -1L
      resolver.query(uri, null, null, null, null)?.use { c ->
        if (c.moveToFirst()) {
          c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { if (!c.isNull(it)) rawName = c.getString(it) }
          c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { if (!c.isNull(it)) size = c.getLong(it) }
        }
      }
      val name = sanitizeImportName(rawName)
      if (!name.endsWith(".gguf", ignoreCase = true)) throw IOException("Not a .gguf file: $name")
      val dir = File(modelsDir, "local").apply { mkdirs() }
      if (size > 0) {
        val free = dir.usableSpace
        val needed = size + DownloadWorker.STORAGE_MARGIN_BYTES
        if (needed > free) throw InsufficientStorageException(needed, free)
      }
      val stem = name.dropLast(5).ifEmpty { "model" }
      val ext = name.takeLast(5)
      var dest = File(dir, "$stem$ext")
      var n = 1
      while (dest.exists()) dest = File(dir, "$stem (${n++})$ext")
      if (dest.canonicalFile.parentFile != dir.canonicalFile) {
        throw IOException("Invalid file name: $name")
      }
      val tmp = File(dest.path + ".part")
      try {
        resolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 20) } }
          ?: throw IOException("Cannot open $uri")
        // Refused now, with a reason, rather than failing later when llama.cpp opens a broken file.
        GgufHeader.check(tmp)?.let { throw InvalidModelFileException(it) }
        if (!tmp.renameTo(dest)) throw IOException("Cannot move imported file into place")
      } catch (t: Throwable) {
        tmp.delete()
        throw t
      }
      val model =
        ModelEntity(
          id = UUID.randomUUID().toString(),
          source = ModelSource.LOCAL,
          displayName = GgufNames.displayName(name),
          filePath = dest.absolutePath,
          sizeBytes = if (size > 0) size else dest.length(),
          state = ModelState.READY,
          bytesDone = dest.length(),
          quant = GgufNames.quant(name),
          createdAt = clock(),
        )
      val withMeta = withMetadata(model, dest)
      dao.upsert(withMeta)
      withMeta
    }

  /** Registers a GGUF that is already inside app storage (used by tests and the importer). */
  suspend fun registerLocalFile(file: File, displayName: String = GgufNames.displayName(file.name)): ModelEntity =
    withContext(Dispatchers.IO) {
      val model =
        ModelEntity(
          id = UUID.randomUUID().toString(),
          source = ModelSource.LOCAL,
          displayName = displayName,
          filePath = file.absolutePath,
          sizeBytes = file.length(),
          state = ModelState.READY,
          bytesDone = file.length(),
          quant = GgufNames.quant(file.name),
          createdAt = clock(),
        )
      withMetadata(model, file).also { dao.upsert(it) }
    }

  /** Fills cached GGUF metadata; a broken header is reported but doesn't fail the import. */
  fun withMetadata(model: ModelEntity, file: File): ModelEntity {
    val meta = runCatching { gguf.read(file.absolutePath) }.getOrNull() ?: return model
    // A split model's tensors are spread over its parts: count them all.
    val parts = ModelFiles.weights(model).filter { it.absolutePath != file.absolutePath && it.exists() }
    val nParams = meta.nParams + parts.sumOf { runCatching { gguf.read(it.absolutePath)?.nParams }.getOrNull() ?: 0L }
    return model.copy(
      arch = meta.architecture,
      displayName = model.displayName,
      nParams = nParams.takeIf { it > 0 },
      nLayers = meta.nLayer,
      nCtxTrain = meta.nCtxTrain,
      nEmbd = meta.nEmbd,
      nHead = meta.nHead,
      nHeadKv = meta.nHeadKv,
      keyLength = meta.keyLength,
      valueLength = meta.valueLength,
      quant = meta.fileType?.let(::quantName) ?: model.quant,
      chatTemplate = meta.chatTemplate,
    )
  }

  suspend fun settings(modelId: String): ModelSettingsEntity? = dao.settings(modelId)

  fun observeSettings(modelId: String) = dao.observeSettings(modelId)

  suspend fun saveSettings(
    modelId: String,
    gen: GenerationSettings?,
    load: LoadSettings?,
    systemPrompt: String?,
  ) {
    dao.upsertSettings(
      ModelSettingsEntity(
        modelId = modelId,
        loadJson = SettingsJson.encodeLoad(load),
        genJson = SettingsJson.encodeGen(gen),
        systemPrompt = systemPrompt?.takeIf { it.isNotBlank() },
      )
    )
  }

  companion object {
    /** A file system takes 255 bytes per name; this leaves room for the `~N` of a sibling folder. */
    private const val MAX_FOLDER_NAME_BYTES = 240

    /**
     * One directory name for a repository [folder] of any depth. Escaping makes it longer than the
     * folder itself, so a name over the limit is cut and ends in a hash of the whole folder; `%~`
     * never occurs in an escaped name, so a cut name can't equal an uncut one.
     */
    internal fun folderDirName(folder: String): String {
      val escaped = "sub_" + folder.replace("%", "%25").replace("/", "%2F")
      if (escaped.toByteArray().size <= MAX_FOLDER_NAME_BYTES) return escaped
      val hash = MessageDigest.getInstance("SHA-256").digest(folder.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
      val suffix = "%~$hash"
      val kept = StringBuilder()
      var bytes = suffix.length
      var i = 0
      while (i < escaped.length) {
        // Whole code points only: half a surrogate pair is not a name.
        val next = String(Character.toChars(escaped.codePointAt(i)))
        bytes += next.toByteArray().size
        if (bytes > MAX_FOLDER_NAME_BYTES) break
        kept.append(next)
        i += next.length
      }
      return kept.toString() + suffix
    }

    fun shapeOf(m: ModelEntity) =
      ModelShape(
        fileSizeBytes = m.sizeBytes,
        nLayers = m.nLayers,
        nEmbd = m.nEmbd,
        nHead = m.nHead,
        nHeadKv = m.nHeadKv,
        keyLength = m.keyLength,
        valueLength = m.valueLength,
        projectorBytes = m.mmprojSize ?: 0,
      )

    /** llama.cpp `llama_ftype` → quant label. */
    fun quantName(fileType: Int): String? =
      mapOf(
          0 to "F32", 1 to "F16", 2 to "Q4_0", 3 to "Q4_1", 7 to "Q8_0", 8 to "Q5_0", 9 to "Q5_1",
          10 to "Q2_K", 11 to "Q3_K_S", 12 to "Q3_K_M", 13 to "Q3_K_L", 14 to "Q4_K_S",
          15 to "Q4_K_M", 16 to "Q5_K_S", 17 to "Q5_K_M", 18 to "Q6_K", 19 to "IQ2_XXS",
          20 to "IQ2_XS", 21 to "Q2_K_S", 22 to "IQ3_XS", 23 to "IQ3_XXS", 24 to "IQ1_S",
          25 to "IQ4_NL", 26 to "IQ3_S", 27 to "IQ3_M", 28 to "IQ2_S", 29 to "IQ2_M",
          30 to "IQ4_XS", 31 to "IQ1_M", 32 to "BF16", 36 to "TQ1_0", 37 to "TQ2_0", 38 to "MXFP4", 41 to "Q2_0",
        )[fileType]
    /**
     * Strips directory components, control chars and `..` from a SAF `DISPLAY_NAME` so imported
     * files can never escape `models/local/`. Falls back to `model.gguf` when no usable name is
     * left.
     */
    internal fun sanitizeImportName(raw: String?): String {
      if (raw.isNullOrBlank()) return "model.gguf"
      val noControl = buildString(raw.length) { for (ch in raw) if (ch >= ' ' && ch != '\u007F') append(ch) }
      val base = noControl.substringAfterLast('/').substringAfterLast('\\').trim()
      if (base.isEmpty() || base == "." || base == "..") return "model.gguf"
      var safe = base
      while (safe.contains("..")) safe = safe.replace("..", ".")
      safe = safe.trimStart('.').trim()
      if (safe.isEmpty() || safe.equals("gguf", ignoreCase = true)) return "model.gguf"
      return safe
    }
  }
}
