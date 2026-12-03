package dev.lomio.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import dev.lomio.domain.SettingsJson
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Message attachments are stored as a JSON array of file names (see [AttachmentStore]). */
object Attachments {
  fun encode(names: List<String>): String? = names.takeIf { it.isNotEmpty() }?.let { SettingsJson.json.encodeToString(it) }

  fun decode(json: String?): List<String> =
    json?.let { runCatching { SettingsJson.json.decodeFromString<List<String>>(it) }.getOrNull() }.orEmpty()
}

/** Why an image another app offered was refused (as opposed to being unreadable). */
sealed class ImageRejected(message: String) : IOException(message) {
  /** More than [limit] bytes of encoded data. */
  class TooBig(val limit: Long) : ImageRejected("Image is over $limit bytes")

  /** Header dimensions beyond what is decoded. */
  class TooLarge(val width: Int, val height: Int) : ImageRejected("Image is ${width}x$height pixels")
}

/** What an imported image may cost before it is refused: encoded bytes, and header dimensions. */
data class ImportLimits(
  val maxBytes: Long = AttachmentStore.MAX_INPUT_BYTES,
  val maxSidePx: Int = AttachmentStore.MAX_SOURCE_SIDE_PX,
  val maxPixels: Long = AttachmentStore.MAX_SOURCE_PIXELS,
)

/**
 * Images attached to chat messages. A picked image is decoded once (EXIF rotation applied,
 * HEIC/WebP/PNG converted), scaled down to [MAX_SIDE_PX] and saved as JPEG, plus a small
 * thumbnail for the chat list. The model reads the JPEG through libmtmd (stb_image), which
 * handles JPEG and PNG but not HEIC, so the conversion is required, not only a size saving.
 *
 * Files live in `filesDir/attachments` (app-private; the Photo Picker grants read access only
 * temporarily, so we keep our own copy).
 */
class AttachmentStore(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
  private val thumbs: File
    get() = File(dir, "thumbs")

  fun file(name: String): File = File(dir, name)

  fun thumbnail(name: String): File = File(thumbs, name)

  /**
   * Copies the image at [uri] into the store and returns its file name. The source is another
   * app's file and untrusted: at most [ImportLimits.maxBytes] are read (a stream of unknown length
   * included), and the image header is checked against [ImportLimits] before any pixel is decoded.
   * A source that is too big, too large or unreadable throws and leaves nothing behind: no stored
   * image, no thumbnail, no partial copy.
   */
  suspend fun import(resolver: ContentResolver, uri: Uri, limits: ImportLimits = ImportLimits()): String =
    importFrom({ resolver.openInputStream(uri) }, limits)

  /**
   * [import] for any source: [open] returns the stream to read (null when there is none), and
   * [decode] turns the checked file into the bitmap to store (the platform decoder by default).
   */
  suspend fun importFrom(
    open: () -> InputStream?,
    limits: ImportLimits = ImportLimits(),
    decode: (File) -> Bitmap = { decodeScaled(it) },
  ): String =
    withContext(Dispatchers.IO) {
      dir.mkdirs()
      // A named file (swept like any orphan if the process dies here): the decoder needs to seek.
      val source = File(dir, "import-${UUID.randomUUID()}.tmp")
      try {
        val input = open() ?: throw IOException("Couldn't read the image")
        input.use { copyBounded(it, source, limits.maxBytes) }
        checkHeader(source, limits)
        val bitmap =
          try {
            decode(source)
          } catch (e: Exception) {
            throw IOException("Couldn't read the image (${e.message})", e)
          }
        save(bitmap)
      } finally {
        source.delete()
      }
    }

  /** Reads only the header of [file]: unreadable or over the dimension limits throws, no pixel is decoded. */
  private fun checkHeader(file: File, limits: ImportLimits) {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    val (w, h) = bounds.outWidth to bounds.outHeight
    if (w <= 0 || h <= 0) throw IOException("Couldn't read the image (not a supported image)")
    if (w > limits.maxSidePx || h > limits.maxSidePx || w.toLong() * h > limits.maxPixels) throw ImageRejected.TooLarge(w, h)
  }

  /** Reads [input] into [to], giving up (and deleting it) as soon as more than [max] bytes arrive. */
  private fun copyBounded(input: InputStream, to: File, max: Long) {
    try {
      to.outputStream().use { out ->
        val buffer = ByteArray(COPY_BUFFER)
        var total = 0L
        while (true) {
          val n = input.read(buffer)
          if (n < 0) break
          total += n
          if (total > max) throw ImageRejected.TooBig(max)
          out.write(buffer, 0, n)
        }
      }
    } catch (e: Exception) {
      to.delete()
      throw e
    }
  }

  /** Saves [bitmap] (already decoded) as a new attachment; used by import and tests. */
  fun save(bitmap: Bitmap): String {
    dir.mkdirs()
    thumbs.mkdirs()
    val name = "${UUID.randomUUID()}.jpg"
    try {
      val scaled = scaleDown(bitmap, MAX_SIDE_PX)
      file(name).outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 90, it) }
      val thumb = scaleDown(scaled, THUMB_SIDE_PX)
      thumbnail(name).outputStream().use { thumb.compress(Bitmap.CompressFormat.JPEG, 85, it) }
    } catch (e: Exception) {
      // No half an attachment: the file without its thumbnail (or the reverse) is never kept.
      delete(name)
      throw e
    }
    return name
  }

  /** Removes the image [name] and its thumbnail (an import that nobody is waiting for any more). */
  fun delete(name: String) {
    file(name).delete()
    thumbnail(name).delete()
  }

  /**
   * Deletes image files that no message references. Files newer than [graceMs] are kept: they
   * may belong to a message that is still being composed.
   */
  suspend fun sweep(referenced: Set<String>, graceMs: Long = 24L * 3600 * 1000): Int =
    withContext(Dispatchers.IO) {
      val cutoff = clock() - graceMs
      var removed = 0
      dir.listFiles()?.forEach { f ->
        if (f.isFile && f.name !in referenced && f.lastModified() < cutoff) {
          f.delete()
          thumbnail(f.name).delete()
          removed++
        }
      }
      removed
    }

  companion object {
    /** Longest side of a stored image; vision encoders work at 224–1024 px anyway. */
    const val MAX_SIDE_PX = 1024
    const val THUMB_SIDE_PX = 512

    /** The most encoded bytes read from a source: a big camera JPEG or HEIC is a few MB. */
    const val MAX_INPUT_BYTES = 25L * 1024 * 1024

    /** The largest header dimensions decoded (a 200 MP sensor's 16,320 px side fits). */
    const val MAX_SOURCE_SIDE_PX = 16_384
    const val MAX_SOURCE_PIXELS = 210_000_000L
    private const val COPY_BUFFER = 64 * 1024

    /** Decodes [file] with the platform decoder (EXIF rotation applied, HEIC/WebP/PNG converted), at most [MAX_SIDE_PX] a side. */
    private fun decodeScaled(file: File): Bitmap =
      ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val (w, h) = fitInside(info.size.width, info.size.height, MAX_SIDE_PX)
        decoder.setTargetSize(w, h)
      }

    fun fitInside(w: Int, h: Int, max: Int): Pair<Int, Int> {
      if (w <= max && h <= max) return w to h
      val scale = max.toDouble() / maxOf(w, h)
      return maxOf(1, (w * scale).roundToInt()) to maxOf(1, (h * scale).roundToInt())
    }

    private fun scaleDown(b: Bitmap, max: Int): Bitmap {
      val (w, h) = fitInside(b.width, b.height, max)
      return if (w == b.width && h == b.height) b else Bitmap.createScaledBitmap(b, w, h, true)
    }

    /** Decodes [file] for display, at most [maxPx] on the longest side (or null). */
    fun decodeForDisplay(file: File, maxPx: Int): Bitmap? {
      if (!file.exists()) return null
      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeFile(file.path, bounds)
      var sample = 1
      while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
      return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }
  }
}
