package dev.lomio.llama

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Why a file is not a usable GGUF. The message is shown to the user, so it says what is wrong in plain words. */
enum class GgufProblem(val message: String) {
  UNREADABLE("The file can't be read."),
  TOO_SMALL("The file is too small to be a GGUF model."),
  BAD_MAGIC("This isn't a GGUF file (wrong signature)."),
  BAD_VERSION("This GGUF version isn't supported."),
  TRUNCATED("The file is cut short: its header describes more data than the file holds."),
  BAD_COUNT("The header declares an impossible number of entries."),
  BAD_LENGTH("The header declares an impossible length."),
  BAD_TYPE("The header uses an unknown value type."),
  BAD_ALIGNMENT("The header declares an invalid alignment."),
  BAD_TENSOR("A tensor entry is invalid."),
}

/** Thrown where a file the user picked is refused because its header is corrupt. */
class InvalidModelFileException(val problem: GgufProblem) : IOException(problem.message)

/**
 * Checks a GGUF header (magic, version, counts, every key/value and tensor entry) in plain Kotlin
 * before the native reader or llama.cpp sees the file. Every length and count read from the file
 * is bounded by what the file can actually hold, so a corrupt, truncated or hostile header ends in
 * a [GgufProblem] instead of a crash, a hang or a huge allocation. Nothing is allocated from a
 * file-supplied size: strings are skipped, not read, apart from the single key that is compared.
 *
 * Format: https://github.com/ggml-org/ggml/blob/master/docs/gguf.md (versions 2 and 3, little endian).
 */
object GgufHeader {
  /** Longest key; real keys are well under 100 bytes. */
  const val MAX_KEY_BYTES = 1024L

  /** Tensor names are at most 64 bytes in ggml; allow some headroom. */
  const val MAX_TENSOR_NAME_BYTES = 1024L

  /** ggml's GGML_MAX_DIMS. */
  const val MAX_DIMS = 4

  /** Highest ggml_type id accepted; ggml defines about 40 today. */
  const val MAX_TENSOR_TYPE = 255

  /** Array of arrays is not something ggml reads; a value of nesting this deep is hostile. */
  private const val MAX_ARRAY_NESTING = 1

  private const val DEFAULT_ALIGNMENT = 32L
  private const val MAGIC = 0x46554747L // "GGUF" read as a little-endian u32

  // Value types of gguf.md.
  private const val T_UINT8 = 0
  private const val T_INT8 = 1
  private const val T_UINT16 = 2
  private const val T_INT16 = 3
  private const val T_UINT32 = 4
  private const val T_INT32 = 5
  private const val T_FLOAT32 = 6
  private const val T_BOOL = 7
  private const val T_STRING = 8
  private const val T_ARRAY = 9
  private const val T_UINT64 = 10
  private const val T_INT64 = 11
  private const val T_FLOAT64 = 12

  /** Null if [file]'s header is sound, else the first problem found. */
  fun check(file: File): GgufProblem? =
    try {
      file.inputStream().buffered(64 * 1024).use { check(it, file.length()) }
    } catch (e: IOException) {
      GgufProblem.UNREADABLE
    }

  /** [check] on a stream of [totalSize] bytes (the whole file's length; the stream may be positioned at 0 only). */
  fun check(input: InputStream, totalSize: Long): GgufProblem? =
    try {
      validate(Reader(input, totalSize))
      null
    } catch (e: Invalid) {
      e.problem
    } catch (e: EOFException) {
      GgufProblem.TRUNCATED
    }

  private class Invalid(val problem: GgufProblem) : RuntimeException(problem.message, null, false, false)

  private fun fail(problem: GgufProblem): Nothing = throw Invalid(problem)

  /** A reader that knows its position and the file size, and never trusts a size it is told. */
  private class Reader(private val input: InputStream, val size: Long) {
    var pos = 0L
      private set

    val remaining: Long
      get() = size - pos

    private val scratch = ByteArray(8)

    fun u32(): Long = bytes(4).let { le(4) }

    fun u64(): Long = bytes(8).let { le(8) }

    private fun bytes(n: Int) {
      if (remaining < n) fail(GgufProblem.TRUNCATED)
      var off = 0
      while (off < n) {
        val r = input.read(scratch, off, n - off)
        if (r < 0) throw EOFException()
        off += r
      }
      pos += n
    }

    private fun le(n: Int): Long {
      var v = 0L
      for (i in n - 1 downTo 0) v = (v shl 8) or (scratch[i].toLong() and 0xff)
      return v
    }

    /** Skips [n] bytes that must lie inside the file. */
    fun skip(n: Long) {
      if (n < 0 || n > remaining) fail(GgufProblem.TRUNCATED)
      var left = n
      while (left > 0) {
        val s = input.skip(left)
        if (s > 0) {
          left -= s
        } else {
          // skip() may return 0 at some streams; reading one byte tells EOF from "try again".
          if (input.read() < 0) throw EOFException()
          left--
        }
      }
      pos += n
    }

    /** Reads [n] bytes; only for lengths already checked to be small. */
    fun readSmall(n: Int): ByteArray {
      val out = ByteArray(n)
      var off = 0
      while (off < n) {
        val r = input.read(out, off, n - off)
        if (r < 0) throw EOFException()
        off += r
      }
      pos += n
      return out
    }
  }

  /** Bytes of one array element of a fixed-size type, or -1 for string/array/unknown. */
  private fun fixedSize(type: Int): Int =
    when (type) {
      T_UINT8, T_INT8, T_BOOL -> 1
      T_UINT16, T_INT16 -> 2
      T_UINT32, T_INT32, T_FLOAT32 -> 4
      T_UINT64, T_INT64, T_FLOAT64 -> 8
      else -> -1
    }

  private fun validate(r: Reader) {
    if (r.size < 24) fail(GgufProblem.TOO_SMALL)
    if (r.u32() != MAGIC) fail(GgufProblem.BAD_MAGIC)
    val version = r.u32()
    if (version != 2L && version != 3L) fail(GgufProblem.BAD_VERSION)
    val nTensors = r.u64()
    val nKv = r.u64()
    // The smallest key/value is a length (8) + key (>= 1) + type (4) + a 1-byte value; the smallest
    // tensor is a name length (8) + name (>= 1) + n_dims (4) + 1 dim (8) + type (4) + offset (8).
    if (nTensors < 0 || nKv < 0) fail(GgufProblem.BAD_COUNT)
    if (nKv > r.remaining / MIN_KV_BYTES) fail(GgufProblem.BAD_COUNT)
    if (nTensors > r.remaining / MIN_TENSOR_BYTES) fail(GgufProblem.BAD_COUNT)

    var alignment = DEFAULT_ALIGNMENT
    for (i in 0 until nKv) {
      val keyLen = r.u64()
      if (keyLen < 1 || keyLen > MAX_KEY_BYTES || keyLen > r.remaining) fail(GgufProblem.BAD_LENGTH)
      val key = r.readSmall(keyLen.toInt())
      val type = r.u32()
      if (type !in 0..T_FLOAT64.toLong()) fail(GgufProblem.BAD_TYPE)
      if (type.toInt() == T_UINT32 && key.contentEquals(ALIGNMENT_KEY)) {
        alignment = r.u32()
        if (alignment < 1 || alignment > MAX_ALIGNMENT || alignment and (alignment - 1) != 0L) {
          fail(GgufProblem.BAD_ALIGNMENT)
        }
      } else {
        skipValue(r, type.toInt(), nesting = 0)
      }
    }

    var maxOffset = 0L
    for (i in 0 until nTensors) {
      val nameLen = r.u64()
      if (nameLen < 1 || nameLen > MAX_TENSOR_NAME_BYTES || nameLen > r.remaining) fail(GgufProblem.BAD_LENGTH)
      r.skip(nameLen)
      val nDims = r.u32()
      if (nDims < 1 || nDims > MAX_DIMS) fail(GgufProblem.BAD_TENSOR)
      var elements = 1L
      for (d in 0 until nDims) {
        val dim = r.u64()
        if (dim < 0) fail(GgufProblem.BAD_TENSOR) // a value with the top bit set reads as negative
        if (dim != 0L && elements > Long.MAX_VALUE / dim) fail(GgufProblem.BAD_TENSOR)
        elements *= dim
      }
      val ggmlType = r.u32()
      if (ggmlType > MAX_TENSOR_TYPE) fail(GgufProblem.BAD_TENSOR)
      val offset = r.u64()
      if (offset < 0) fail(GgufProblem.BAD_TENSOR)
      if (offset > maxOffset) maxOffset = offset
    }

    // The tensor data starts at the next multiple of the alignment after the header, and every
    // tensor starts inside it: a download cut short fails here, not when llama.cpp maps it.
    val dataStart = (r.pos + alignment - 1) / alignment * alignment
    if (dataStart > r.size) fail(GgufProblem.TRUNCATED)
    if (nTensors > 0 && maxOffset >= r.size - dataStart) fail(GgufProblem.TRUNCATED)
  }

  private fun skipValue(r: Reader, type: Int, nesting: Int) {
    when (type) {
      T_STRING -> {
        val len = r.u64()
        if (len < 0 || len > r.remaining) fail(GgufProblem.BAD_LENGTH)
        r.skip(len)
      }
      T_ARRAY -> {
        if (nesting >= MAX_ARRAY_NESTING) fail(GgufProblem.BAD_TYPE)
        val elemType = r.u32()
        if (elemType !in 0..T_FLOAT64.toLong() || elemType.toInt() == T_ARRAY) fail(GgufProblem.BAD_TYPE)
        val count = r.u64()
        if (count < 0) fail(GgufProblem.BAD_COUNT)
        val size = fixedSize(elemType.toInt())
        if (size > 0) {
          // count * size without overflow, compared with what is left in the file.
          if (count > r.remaining / size) fail(GgufProblem.TRUNCATED)
          r.skip(count * size)
        } else {
          // Strings: each has at least its 8-byte length.
          if (count > r.remaining / 8) fail(GgufProblem.BAD_COUNT)
          for (i in 0 until count) skipValue(r, T_STRING, nesting + 1)
        }
      }
      else -> {
        val size = fixedSize(type)
        if (size < 0) fail(GgufProblem.BAD_TYPE)
        r.skip(size.toLong())
      }
    }
  }

  private const val MIN_KV_BYTES = 8L + 1 + 4 + 1
  private const val MIN_TENSOR_BYTES = 8L + 1 + 4 + 8 + 4 + 8

  /** `general.alignment`; ggml accepts any power of two, real files use 32. A cap stops absurd values. */
  private const val MAX_ALIGNMENT = 1L shl 20
  private val ALIGNMENT_KEY = "general.alignment".toByteArray(Charsets.US_ASCII)
}
