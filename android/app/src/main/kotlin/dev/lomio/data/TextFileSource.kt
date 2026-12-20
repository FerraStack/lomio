package dev.lomio.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import dev.lomio.domain.FileRefusal
import dev.lomio.domain.TextFile
import dev.lomio.domain.TextFiles
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A picked file was read, or recognised, and turned down; [fileName] is safe to show. */
class FileRefused(val reason: FileRefusal, val fileName: String) : IOException("$fileName: $reason")

/** A picked file that could not be read at all. */
class FileUnreadable(val fileName: String, cause: Throwable? = null) : IOException("Couldn't read $fileName", cause)

/** The text of a picked file, before it is fitted to the model's context. */
data class SourceText(val name: String, val sizeBytes: Long, val text: String, val truncated: Boolean)

/**
 * [source] fitted into [room] tokens (all that is left for this message's files), as the file the
 * message will carry and what it costs in the prompt. [count] is the model's tokenizer, see
 * [TextFiles.fit].
 */
suspend fun fitToRoom(source: SourceText, room: Int, count: suspend (String) -> Int?): Pair<TextFile, Int> {
  val textRoom = room - TextFiles.WRAPPER_TOKENS
  val fitted = if (textRoom < TextFiles.MIN_TEXT_TOKENS) null else TextFiles.fit(source.text, textRoom, count)
  if (fitted == null) throw FileRefused(FileRefusal.NO_ROOM, source.name)
  val file = TextFile(source.name, source.sizeBytes, fitted.text, source.truncated || fitted.cut)
  return file to fitted.tokens + TextFiles.WRAPPER_TOKENS
}

/**
 * Reads a file the user picked with the system document picker. The file is someone else's and
 * untrusted: the type is checked, no more than [TextFiles.MAX_FILE_BYTES] are read (a stream of
 * unknown length included), only the front is kept in memory, and it must decode as text.
 * Nothing is written and nothing leaves the device.
 */
object TextFileSource {
  internal suspend fun displayName(resolver: ContentResolver, uri: Uri): String? =
    withContext(Dispatchers.IO) {
      if (uri.scheme != ContentResolver.SCHEME_CONTENT) return@withContext null
      runCatching {
          resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
          }
        }
        .getOrNull() ?: uri.lastPathSegment
    }

  suspend fun read(resolver: ContentResolver, uri: Uri): SourceText =
    withContext(Dispatchers.IO) {
      // The picker hands out content URIs only; a file path from anywhere else is not opened.
      if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw FileUnreadable("file")
      val name = TextFiles.cleanName(displayName(resolver, uri))
      val mime = runCatching { resolver.getType(uri) }.getOrNull()
      readFrom(name, mime) { resolver.openInputStream(uri) }
    }

  /** [read] for any source: [open] returns the stream to read (null when there is none). */
  suspend fun readFrom(name: String, mime: String?, open: () -> InputStream?): SourceText =
    withContext(Dispatchers.IO) {
      if (!TextFiles.isSupportedType(name, mime)) throw FileRefused(FileRefusal.UNSUPPORTED_TYPE, name)
      val head = ByteArrayOutputStream()
      var total = 0L
      try {
        val input = open() ?: throw FileUnreadable(name)
        input.use {
          val buffer = ByteArray(64 * 1024)
          while (true) {
            ensureActive()
            val n = it.read(buffer)
            if (n < 0) break
            total += n
            if (total > TextFiles.MAX_FILE_BYTES) throw FileRefused(FileRefusal.TOO_BIG, name)
            val room = TextFiles.MAX_HEAD_BYTES - head.size()
            if (room > 0) head.write(buffer, 0, minOf(n, room))
          }
        }
      } catch (e: FileRefused) {
        throw e
      } catch (e: FileUnreadable) {
        throw e
      } catch (e: IOException) {
        throw FileUnreadable(name, e)
      } catch (e: SecurityException) {
        throw FileUnreadable(name, e)
      }
      val whole = total == head.size().toLong()
      val decoded = TextFiles.decode(head.toByteArray(), complete = whole) ?: throw FileRefused(FileRefusal.NOT_TEXT, name)
      if (decoded.isBlank()) throw FileRefused(FileRefusal.EMPTY, name)
      val text = TextFiles.cutToBytes(decoded, TextFiles.MAX_TEXT_BYTES)
      SourceText(name, total, text, truncated = !whole || text.length < decoded.length)
    }
}
