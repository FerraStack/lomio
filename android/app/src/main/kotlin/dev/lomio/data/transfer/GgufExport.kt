package dev.lomio.data.transfer

import dev.lomio.data.ModelFiles
import dev.lomio.data.db.ModelEntity
import dev.lomio.data.db.ModelState
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A snapshot taken when the user opens the list. Paths come only from the installed model. */
internal data class ExportPart(
  val file: File,
  val bytes: Long,
  val sha256: String?,
  val projector: Boolean,
) {
  val name get() = file.name
}

/** Called on the IO dispatcher. No paths supplied by the document picker are used as inputs. */
internal fun exportParts(root: File, m: ModelEntity): List<ExportPart> {
  require(m.state == ModelState.READY && m.filePath != null)
  val shards = ModelFiles.decodeShards(m.shards)
  require(m.shards == null || shards.size > 1)
  val models = root.canonicalFile
  val parts = ModelFiles.owned(m).mapIndexed { i, source ->
    val canonical = source.canonicalFile
    require(canonical.startsWith(models) && canonical != models && canonical.name == source.name)
    require(canonical.isFile && canonical.name.endsWith(".gguf", ignoreCase = true))
    require(canonical.name.none { it.isISOControl() || it == '\\' })
    val projector = i >= shards.size.coerceAtLeast(1)
    val size = canonical.length()
    val expected = if (projector) m.mmprojSize else shards.getOrNull(i)?.size ?: m.sizeBytes
    require(size > 0 && (expected == null || expected <= 0 || size == expected))
    val hash = when {
      projector -> m.mmprojSha256
      shards.isEmpty() -> m.sha256
      else -> shards[i].sha256
    }
    ExportPart(canonical, size, hash, projector)
  }
  require(parts.isNotEmpty() && parts.map { it.file }.distinct().size == parts.size)
  return parts
}

/** Bounded memory for multi-GB files. The caller owns the destination and handles close errors. */
internal suspend fun ExportPart.writeTo(output: OutputStream, progress: (Long) -> Unit) {
  val digest = sha256?.let { MessageDigest.getInstance("SHA-256") }
  var done = 0L
  val context = currentCoroutineContext()
  val buffer = ByteArray(512 * 1024)
  file.inputStream().use { input ->
    while (true) {
      context.ensureActive()
      val n = input.read(buffer)
      if (n == -1) break
      check(n <= bytes - done)
      output.write(buffer, 0, n)
      digest?.update(buffer, 0, n)
      done += n
      progress(done)
    }
  }
  context.ensureActive()
  check(done == bytes)
  if (digest != null) {
    val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    check(actual.equals(sha256, ignoreCase = true))
  }
  output.flush()
}
