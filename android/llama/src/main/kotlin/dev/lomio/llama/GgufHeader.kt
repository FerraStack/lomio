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
  WRONG_VALUE_TYPE("A setting in the file's header has the wrong value type."),
  BAD_ALIGNMENT("The header declares an invalid alignment."),
  BAD_TENSOR("A tensor entry is invalid."),
  METADATA_TOO_LARGE("The model's metadata is too large to read safely on this device."),
  BAD_SPLIT("The parts of this split model don't match each other."),
  CHANGED("A model file changed while it was being loaded."),
}

/**
 * Thrown where a file the user picked is refused because its header is corrupt. [projector]: the
 * refused file is the model's image (vision) file, not its weights.
 */
class InvalidModelFileException(val problem: GgufProblem, val projector: Boolean = false) : IOException(problem.message)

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

  /**
   * Most memory the native reader may need for a file's metadata (keys, values, arrays, tensor
   * table), as an estimate of its PEAK: ggml reads an array into a vector and then copies it into
   * the key/value table, so each value counts twice. Ordinary vocabularies (a quarter million
   * tokens and a million merges) estimate well under 100 MiB; a 512 MiB array of numbers would
   * need about 1 GiB, which is refused here, before any native code allocates it.
   */
  const val MAX_METADATA_BYTES = 256L shl 20

  /** Native bytes per key/value entry beyond its key and value (ggml's gguf_kv), peak. */
  private const val KV_OVERHEAD = 256L

  /** Native bytes per tensor entry (ggml's gguf_tensor_info holds a whole ggml_tensor), peak. */
  private const val TENSOR_OVERHEAD = 512L

  /** One std::string in a vector: the object, a heap block for long ones and allocator slack. */
  private const val STRING_OVERHEAD = 64L

  /**
   * Longest value of the strings the JNI layer copies out of the file. ggml's own copy is charged to
   * [MAX_METADATA_BYTES] like any string, but these are copied again (a C++ string, a Java byte
   * array, a Java string), so each is capped to keep those extra copies to a few MiB. Real
   * architecture names are under 32 bytes and real chat templates under 100 KiB.
   */
  const val MAX_ARCHITECTURE_BYTES = 256L
  const val MAX_NAME_BYTES = 64L shl 10
  const val MAX_CHAT_TEMPLATE_BYTES = 1L shl 20

  private val JNI_STRING_LIMITS =
    mapOf(
      "general.architecture" to MAX_ARCHITECTURE_BYTES,
      "general.name" to MAX_NAME_BYTES,
      "general.size_label" to MAX_NAME_BYTES,
      "tokenizer.chat_template" to MAX_CHAT_TEMPLATE_BYTES,
    )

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

  /**
   * The scalar keys of a vision projector that the pinned llama.cpp (tools/mtmd/mtmd-model.cpp) reads
   * with a `gguf_get_val_*` call for one type without looking at the stored type first. ggml asserts
   * on a mismatch, which ends the process, so a projector that stores one of them as anything else is
   * refused here. Array keys are not listed: mtmd-model.cpp checks their types itself and reports an
   * error. scripts/ci/audit-llama-gguf.py compares this table with the pinned source in CI.
   */
  private val PROJECTOR_KEY_TYPES: Map<String, Int> = buildMap {
    fun typed(type: Int, vararg keys: String) {
      for (key in keys) put(key, type)
    }
    typed(
      T_BOOL,
      "clip.has_vision_encoder", "clip.has_audio_encoder", "clip.has_gen_audio_encoder", "clip.use_gelu", "clip.use_silu",
    )
    typed(
      T_STRING,
      "general.name", "general.description", "clip.projector_type", "clip.vision.projector_type", "clip.audio.projector_type",
      "clip.gen.audio.projector_type", "clip.gen.audio.model_variant", "clip.gen.audio.default_voice",
      "clip.vision.mm_patch_merge_type", "clip.vision.image_resize_algo",
    )
    typed(T_INT32, "clip.minicpmv_version", "clip.gen.audio.sampling.top_k", "clip.gen.audio.sampling.penalty_last_n")
    typed(
      T_FLOAT32,
      "clip.vision.preproc_max_pixels_tolerance", "clip.vision.swiglu_clamp", "clip.gen.audio.sampling.temp",
      "clip.gen.audio.sampling.penalty_repeat",
    )
    typed(
      T_UINT32,
      "clip.minicpmv_query_num", "clip.vision.image_size", "clip.vision.image_min_pixels", "clip.vision.image_max_pixels",
      "clip.vision.preproc_min_tiles", "clip.vision.preproc_max_tiles", "clip.vision.preproc_image_size",
      "clip.vision.preproc_tile_size", "clip.vision.patch_size", "clip.vision.projector.scale_factor",
      "clip.vision.projector.query_side", "clip.vision.projector.window_side", "clip.vision.spatial_merge_size",
      "clip.vision.max_slice_nums", "clip.vision.n_wa_pattern", "clip.vision.window_size", "clip.vision.sam.head_count",
      "clip.vision.sam.block_count", "clip.vision.sam.embedding_length", "clip.vision.expert_used_count",
      "clip.audio.num_mel_bins", "clip.audio.projector.stack_factor", "clip.audio.chunk_size", "clip.audio.conv_kernel_size",
      "clip.audio.max_pos_emb", "clip.audio.projector.window_size", "clip.audio.projector.downsample_rate",
      "clip.audio.projector.head_count", "clip.audio.rvq.num_quantizers", "clip.audio.window_size",
      "clip.audio.local_block_count", "clip.audio.local_group_size", "clip.audio.subsampling_factor", "clip.audio.rope_dims",
      "clip.audio.spk.block_count", "clip.audio.spk.head_count",
    )
    for (modality in listOf("vision", "audio", "gen.audio")) {
      for (name in listOf("embedding_length", "feed_forward_length", "block_count", "projection_dim", "attention.head_count", "attention.head_count_kv", "attention.head_dim")) {
        put("clip.$modality.$name", T_UINT32)
      }
      put("clip.$modality.attention.layer_norm_epsilon", T_FLOAT32)
    }
  }

  /** What the check learned: the first [problem] (null if the header is sound) and how many files the model is split into. */
  class Inspection(val problem: GgufProblem?, val splitCount: Int = 1)

  /** Null if [file]'s header is sound, else the first problem found. */
  fun check(file: File): GgufProblem? = inspect(file).problem

  /** [check] on a stream of [totalSize] bytes (the whole file's length; the stream may be positioned at 0 only). */
  fun check(input: InputStream, totalSize: Long): GgufProblem? = inspect(input, totalSize).problem

  fun inspect(file: File, projector: Boolean = false): Inspection =
    try {
      file.inputStream().buffered(64 * 1024).use { inspect(it, file.length(), projector) }
    } catch (e: IOException) {
      Inspection(GgufProblem.UNREADABLE)
    }

  /**
   * [check] that also reports `split.count`, the number of files llama.cpp will open for this model
   * (it derives their names from the first file's name and this key, not from the folder). With
   * [projector] the file is also checked as one llama.cpp will open as a vision projector.
   */
  fun inspect(input: InputStream, totalSize: Long, projector: Boolean = false): Inspection =
    try {
      Inspection(null, validate(Reader(input, totalSize), projector))
    } catch (e: Invalid) {
      Inspection(e.problem)
    } catch (e: EOFException) {
      Inspection(GgufProblem.TRUNCATED)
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

    /** Estimated peak native bytes the metadata read so far needs; see [MAX_METADATA_BYTES]. */
    private var metadataBytes = 0L

    fun charge(bytes: Long) {
      if (bytes < 0 || bytes > MAX_METADATA_BYTES - metadataBytes) fail(GgufProblem.METADATA_TOO_LARGE)
      metadataBytes += bytes
    }

    fun u16(): Long = bytes(2).let { le(2) }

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

  /** Walks the whole header; returns the model's `split.count` (1 when absent or invalid). */
  private fun validate(r: Reader, projector: Boolean): Int {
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
    // The tensor table is materialized natively before anything else is read.
    r.charge(nTensors * TENSOR_OVERHEAD)

    var alignment = DEFAULT_ALIGNMENT
    var splitCount = 1
    for (i in 0 until nKv) {
      val keyLen = r.u64()
      if (keyLen < 1 || keyLen > MAX_KEY_BYTES || keyLen > r.remaining) fail(GgufProblem.BAD_LENGTH)
      val key = r.readSmall(keyLen.toInt())
      val type = r.u32()
      if (type !in 0..T_FLOAT64.toLong()) fail(GgufProblem.BAD_TYPE)
      r.charge(KV_OVERHEAD + 2 * keyLen)
      // ggml finds keys with strcmp, so a stored key is judged up to its first NUL byte (the pinned
      // ggml also refuses a key that holds one).
      val nul = key.indexOf(0)
      val name = String(key, 0, if (nul < 0) key.size else nul, Charsets.UTF_8)
      // llama.cpp reads the index of each further part of a split model with gguf_get_val_u16. The
      // pinned loader checks the type first; this refuses the file before it gets that far.
      if (name == SPLIT_NO_KEY && type.toInt() != T_UINT16) fail(GgufProblem.WRONG_VALUE_TYPE)
      if (projector) PROJECTOR_KEY_TYPES[name]?.let { if (type.toInt() != it) fail(GgufProblem.WRONG_VALUE_TYPE) }
      if (name == ALIGNMENT_KEY) {
        // ggml refuses any other type for this key; say so here instead of at the native reader.
        if (type.toInt() != T_UINT32) fail(GgufProblem.BAD_ALIGNMENT)
        alignment = r.u32()
        if (alignment < 1 || alignment > MAX_ALIGNMENT || alignment and (alignment - 1) != 0L) {
          fail(GgufProblem.BAD_ALIGNMENT)
        }
      } else if (type.toInt() == T_UINT16 && name == SPLIT_COUNT_KEY) {
        splitCount = r.u16().toInt().coerceAtLeast(1)
      } else {
        skipValue(r, type.toInt(), nesting = 0, maxString = JNI_STRING_LIMITS[name] ?: Long.MAX_VALUE)
      }
    }

    // Tensor entries. ggml lays tensors out back to back in the data section, each padded to the
    // alignment, so a tensor's offset is the sum of the padded sizes before it; its extent is
    // what its type and shape need.
    var expectedOffset = 0L
    var dataEnd = 0L // end of the last tensor's bytes, relative to the start of the data section
    for (i in 0 until nTensors) {
      val nameLen = r.u64()
      if (nameLen < 1 || nameLen > MAX_TENSOR_NAME_BYTES || nameLen > r.remaining) fail(GgufProblem.BAD_LENGTH)
      r.skip(nameLen)
      val nDims = r.u32()
      if (nDims < 1 || nDims > MAX_DIMS) fail(GgufProblem.BAD_TENSOR)
      val dims = LongArray(MAX_DIMS) { 1L }
      for (d in 0 until nDims.toInt()) {
        val dim = r.u64()
        if (dim < 0) fail(GgufProblem.BAD_TENSOR) // a value with the top bit set reads as negative
        dims[d] = dim
      }
      val ggmlType = r.u32()
      val offset = r.u64()
      val bytes = tensorBytes(dims, ggmlType) ?: fail(GgufProblem.BAD_TENSOR)
      if (offset != expectedOffset) fail(GgufProblem.BAD_TENSOR)
      if (bytes > Long.MAX_VALUE - (alignment - 1)) fail(GgufProblem.BAD_TENSOR)
      val padded = (bytes + alignment - 1) / alignment * alignment
      if (padded > Long.MAX_VALUE - expectedOffset) fail(GgufProblem.BAD_TENSOR)
      dataEnd = offset + bytes
      expectedOffset += padded
    }

    // The tensor data starts at the next multiple of the alignment after the header and the last
    // tensor must end inside the file: a download cut short fails here, not when llama.cpp maps it.
    val dataStart = (r.pos + alignment - 1) / alignment * alignment
    if (dataStart > r.size) fail(GgufProblem.TRUNCATED)
    if (nTensors > 0 && dataEnd > r.size - dataStart) fail(GgufProblem.TRUNCATED)
    return splitCount
  }

  /**
   * Bytes of a tensor of shape [dims] (unused dimensions are 1) and ggml type [ggmlType]: rows of
   * `ne0 / blockSize` blocks of `typeSize` bytes, times the other dimensions. Null for a type ggml
   * does not know, a row that is not a whole number of blocks, or a size that overflows.
   */
  internal fun tensorBytes(dims: LongArray, ggmlType: Long): Long? {
    if (ggmlType < 0 || ggmlType >= TYPE_SIZES.size) return null
    val blockSize = BLOCK_SIZES[ggmlType.toInt()].toLong()
    val typeSize = TYPE_SIZES[ggmlType.toInt()].toLong()
    if (blockSize == 0L || dims[0] % blockSize != 0L) return null
    return try {
      var n = Math.multiplyExact(dims[0] / blockSize, typeSize)
      for (d in 1 until dims.size) n = Math.multiplyExact(n, dims[d])
      n
    } catch (e: ArithmeticException) {
      null
    }
  }

  private fun skipValue(r: Reader, type: Int, nesting: Int, maxString: Long = Long.MAX_VALUE) {
    when (type) {
      T_STRING -> {
        val len = r.u64()
        if (len < 0 || len > r.remaining) fail(GgufProblem.BAD_LENGTH)
        if (len > maxString) fail(GgufProblem.METADATA_TOO_LARGE)
        r.charge(2 * (len + STRING_OVERHEAD))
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
          // Read into a vector, then copied into the table: twice the bytes at the peak.
          r.charge(2 * count * size)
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
  private const val ALIGNMENT_KEY = "general.alignment"
  private const val SPLIT_COUNT_KEY = "split.count"
  private const val SPLIT_NO_KEY = "split.no"

  // ggml_type ids 0..43 of the pinned llama.cpp (ggml/include/ggml.h, GGML_TYPE_COUNT = 44) and
  // their elements per block and bytes per block (ggml/src/ggml.c type_traits, ggml-common.h with
  // QK_K = 256). Block size 0 marks an id ggml no longer reads (removed types) or never had.
  //            F32 F16 Q4_0 Q4_1 -  -  Q5_0 Q5_1 Q8_0 Q8_1 Q2_K Q3_K Q4_K Q5_K Q6_K Q8_K
  //            IQ2_XXS IQ2_XS IQ3_XXS IQ1_S IQ4_NL IQ3_S IQ2_S IQ4_XS I8 I16 I32 I64 F64 IQ1_M BF16
  //            - - - TQ1_0 TQ2_0 - - - MXFP4 NVFP4 Q1_0 Q2_0 F8_E4M3
  private val BLOCK_SIZES =
    intArrayOf(
      1, 1, 32, 32, 0, 0, 32, 32, 32, 32, 256, 256, 256, 256, 256, 256,
      256, 256, 256, 256, 32, 256, 256, 256, 1, 1, 1, 1, 1, 256, 1,
      0, 0, 0, 256, 256, 0, 0, 0, 32, 64, 128, 64, 1,
    )
  private val TYPE_SIZES =
    intArrayOf(
      4, 2, 18, 20, 0, 0, 22, 24, 34, 36, 84, 110, 144, 176, 210, 292,
      66, 74, 98, 50, 18, 110, 82, 136, 1, 2, 4, 8, 8, 56, 2,
      0, 0, 0, 54, 66, 0, 0, 0, 17, 36, 18, 18, 1,
    )
}
