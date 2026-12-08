package dev.lomio.llama

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The GGUF header check that runs before the native parser. Each hostile case is a real byte
 * sequence a crafted or damaged file could hold; the fuzz loops use fixed seeds, so a failure
 * reproduces with the same seed.
 */
class GgufHeaderTest {
  @get:Rule val tmp = TemporaryFolder()

  private companion object {
    // Value type ids of gguf.md.
    const val T_UINT16 = 2
    const val T_UINT32 = 4
    const val T_INT32 = 5
    const val T_FLOAT32 = 6
    const val T_BOOL = 7
    const val T_STRING = 8
    const val T_UINT64 = 10
  }

  // --- a tiny GGUF writer (little endian), just enough to build valid and broken headers ---

  private class Out {
    private val b = ByteArrayOutputStream()

    fun u32(v: Long): Out = apply { for (i in 0 until 4) b.write(((v shr (8 * i)) and 0xff).toInt()) }

    fun u64(v: Long): Out = apply { for (i in 0 until 8) b.write(((v shr (8 * i)) and 0xff).toInt()) }

    fun str(s: String): Out = apply { str(s.toByteArray()) }

    fun str(x: ByteArray): Out = apply { u64(x.size.toLong()); b.write(x) }

    fun raw(x: ByteArray): Out = apply { b.write(x) }

    fun bytes(): ByteArray = b.toByteArray()
  }

  private fun kvString(key: String, v: String) = Out().str(key).u32(8).str(v).bytes()

  private fun kvU32(key: String, v: Long) = Out().str(key).u32(4).u32(v).bytes()

  private fun kvArray(key: String, elemType: Long, count: Long, payload: ByteArray) =
    Out().str(key).u32(9).u32(elemType).u64(count).raw(payload).bytes()

  private fun tensor(name: String, dims: List<Long>, type: Long, offset: Long, nDims: Long = dims.size.toLong()) =
    Out().str(name).u32(nDims).also { o -> dims.forEach { o.u64(it) } }.u32(type).u64(offset).bytes()

  /** header + padding to 32 + [data] bytes of tensor data. */
  private fun file(
    kvs: List<ByteArray>,
    tensors: List<ByteArray>,
    data: Int = 256,
    magic: String = "GGUF",
    version: Long = 3,
    nKv: Long = kvs.size.toLong(),
    nTensors: Long = tensors.size.toLong(),
  ): ByteArray {
    val o = Out().raw(magic.toByteArray()).u32(version).u64(nTensors).u64(nKv)
    kvs.forEach { o.raw(it) }
    tensors.forEach { o.raw(it) }
    val header = o.bytes()
    val dataStart = (header.size + 31) / 32 * 32
    return header + ByteArray(dataStart - header.size + data)
  }

  private val stringsPayload = Out().str("a").str("bb").str("ccc").bytes()
  private val floatsPayload = ByteArray(12)

  private val validKvs =
    listOf(
      kvString("general.architecture", "llama"),
      kvU32("general.file_type", 15),
      kvU32("llama.block_count", 4),
      kvArray("tokenizer.ggml.tokens", 8, 3, stringsPayload),
      kvArray("tokenizer.ggml.scores", 6, 3, floatsPayload),
    )
  private val validTensors =
    listOf(tensor("tok_embd.weight", listOf(8, 4), 0, 0), tensor("output.weight", listOf(16), 0, 128))

  /** A well-formed file: 5 key/values, 2 tensors, 256 bytes of data. */
  private val valid = file(validKvs, validTensors)

  private fun check(bytes: ByteArray) = GgufHeader.check(ByteArrayInputStream(bytes), bytes.size.toLong())

  private fun assertRejected(expected: GgufProblem, bytes: ByteArray) = assertEquals(expected, check(bytes))

  // --- the happy path, so the checks below are known to be about the corruption, not the builder ---

  @Test
  fun aWellFormedHeaderPasses() {
    assertNull(check(valid))
  }

  @Test
  fun aFileWithoutTensorsOrKeysPasses() {
    assertNull(check(file(emptyList(), emptyList(), data = 0)))
  }

  @Test
  fun aLargeVocabularyIsWalkedWithoutAllocatingForIt() {
    val n = 200_000
    val payload = Out().also { o -> repeat(n) { o.str("tok$it") } }.bytes()
    val big = file(listOf(kvString("general.architecture", "llama"), kvArray("tokenizer.ggml.tokens", 8, n.toLong(), payload)), validTensors)
    assertNull(check(big))
  }

  // --- truncation: every prefix of a valid file ---

  @Test
  fun everyTruncationInsideTheHeaderOrBeforeTheLastTensorIsRejected() {
    // The tensor data starts at the 32-aligned end of the header; the last tensor (16 F32 = 64 bytes)
    // starts 128 bytes in and ends at 192: a prefix that stops short of that end is a cut-off file.
    val headerEnd = valid.size - 256
    val firstAcceptable = headerEnd + 128 + 64
    for (len in 0 until firstAcceptable) {
      val cut = valid.copyOf(len)
      assertNotNull("a $len-byte prefix of $firstAcceptable was accepted", check(cut))
    }
    for (len in firstAcceptable..valid.size) assertNull("prefix $len should pass", check(valid.copyOf(len)))
  }

  // --- hostile values, one field at a time ---

  @Test
  fun badMagicAndVersions() {
    assertRejected(GgufProblem.TOO_SMALL, ByteArray(0))
    assertRejected(GgufProblem.TOO_SMALL, ByteArray(23))
    assertRejected(GgufProblem.BAD_MAGIC, file(validKvs, validTensors, magic = "GGUX"))
    assertRejected(GgufProblem.BAD_MAGIC, ByteArray(64))
    assertRejected(GgufProblem.BAD_MAGIC, "<html><body>Not found</body></html>".toByteArray().copyOf(64))
    for (v in listOf(0L, 1L, 4L, 0xFFFFFFFFL)) assertRejected(GgufProblem.BAD_VERSION, file(validKvs, validTensors, version = v))
  }

  @Test
  fun impossibleCounts() {
    for (n in listOf(-1L, Long.MIN_VALUE, Long.MAX_VALUE, 1L shl 40, 1_000_000L)) {
      assertRejected(GgufProblem.BAD_COUNT, file(validKvs, validTensors, nKv = n))
      assertRejected(GgufProblem.BAD_COUNT, file(validKvs, validTensors, nTensors = n))
    }
  }

  @Test
  fun aCountLargerThanTheFileHoldsIsRejectedEvenWhenSmall() {
    // 5 keys declared as 6: the sixth is read from the tensor section and fails.
    assertNotNull(check(file(validKvs, validTensors, nKv = 6)))
    assertNotNull(check(file(validKvs, validTensors, nTensors = 3)))
  }

  @Test
  fun keyLengths() {
    for (len in listOf(0L, -1L, 1025L, 1L shl 40, Long.MAX_VALUE)) {
      val kv = Out().u64(len).raw("general.architecture".toByteArray()).u32(8).str("llama").bytes()
      assertRejected(GgufProblem.BAD_LENGTH, file(listOf(kv), emptyList()))
    }
  }

  @Test
  fun valueTypes() {
    for (t in listOf(13L, 255L, 0xFFFFFFFFL)) {
      val kv = Out().str("k").u32(t).u32(0).bytes()
      assertRejected(GgufProblem.BAD_TYPE, file(listOf(kv), emptyList()))
    }
  }

  @Test
  fun stringValueLengths() {
    for (len in listOf(-1L, Long.MAX_VALUE, 1L shl 40, 100_000L)) {
      val kv = Out().str("k").u32(8).u64(len).raw(ByteArray(8)).bytes()
      assertRejected(GgufProblem.BAD_LENGTH, file(listOf(kv), emptyList(), data = 0))
    }
  }

  @Test
  fun arrayCountsAreBoundedByWhatTheFileHolds() {
    // count * element size would overflow or exceed the file for every fixed-size element type.
    for (elem in listOf(0L, 1L, 2L, 3L, 4L, 5L, 6L, 7L, 10L, 11L, 12L)) {
      for (count in listOf(1L shl 61, Long.MAX_VALUE, 1L shl 40, 1_000_000L)) {
        assertRejected(GgufProblem.TRUNCATED, file(listOf(kvArray("a", elem, count, ByteArray(16))), emptyList(), data = 0))
      }
      assertRejected(GgufProblem.BAD_COUNT, file(listOf(kvArray("a", elem, -1, ByteArray(16))), emptyList(), data = 0))
    }
    // Strings: each needs at least 8 bytes of length.
    for (count in listOf(1L shl 40, Long.MAX_VALUE, 1_000_000L)) {
      assertRejected(GgufProblem.BAD_COUNT, file(listOf(kvArray("a", 8, count, ByteArray(16))), emptyList(), data = 0))
    }
    assertRejected(GgufProblem.BAD_COUNT, file(listOf(kvArray("a", 8, -1, ByteArray(16))), emptyList(), data = 0))
  }

  @Test
  fun anArrayElementThatClaimsMoreThanTheFileHolds() {
    val payload = Out().str("ok").u64(Long.MAX_VALUE).bytes()
    assertRejected(GgufProblem.BAD_LENGTH, file(listOf(kvArray("a", 8, 2, payload)), emptyList(), data = 0))
  }

  @Test
  fun arrayElementTypes() {
    // An array of arrays is not something llama.cpp reads; unknown element types are not types.
    for (elem in listOf(9L, 13L, 99L, 0xFFFFFFFFL)) {
      assertRejected(GgufProblem.BAD_TYPE, file(listOf(kvArray("a", elem, 1, ByteArray(16))), emptyList(), data = 0))
    }
  }

  @Test
  fun alignment() {
    for (a in listOf(0L, 3L, 12L, 1L shl 21, 0x80000000L, 0xFFFFFFFFL)) {
      assertRejected(GgufProblem.BAD_ALIGNMENT, file(listOf(kvU32("general.alignment", a)), emptyList()))
    }
    // A good alignment is honoured: 64 puts the data at the next multiple of 64.
    val header = file(listOf(kvU32("general.alignment", 64)), listOf(tensor("t", listOf(4), 0, 0)), data = 0)
    val headerLen = (header.size / 32 * 32)
    val aligned = ByteArray(((headerLen + 63) / 64) * 64 + 16)
    header.copyInto(aligned, 0, 0, minOf(header.size, aligned.size))
    assertNull(check(aligned))
  }

  @Test
  fun tensorEntries() {
    fun bad(expected: GgufProblem, t: ByteArray) = assertRejected(expected, file(emptyList(), listOf(t)))
    bad(GgufProblem.BAD_LENGTH, Out().u64(0).u32(1).u64(4).u32(0).u64(0).bytes()) // empty name
    bad(GgufProblem.BAD_LENGTH, Out().u64(Long.MAX_VALUE).raw(ByteArray(8)).bytes()) // name longer than the file
    bad(GgufProblem.BAD_LENGTH, Out().u64(5000).raw(ByteArray(64)).bytes()) // name beyond the cap
    for (n in listOf(0L, 5L, 255L, 0xFFFFFFFFL)) bad(GgufProblem.BAD_TENSOR, tensor("t", listOf(4), 0, 0, nDims = n))
    bad(GgufProblem.BAD_TENSOR, tensor("t", listOf(1L shl 40, 1L shl 40), 0, 0)) // 2^80 elements overflow
    bad(GgufProblem.BAD_TENSOR, tensor("t", listOf(Long.MAX_VALUE, Long.MAX_VALUE, 3), 0, 0))
    bad(GgufProblem.BAD_TENSOR, tensor("t", listOf(-1L), 0, 0)) // top bit set
    bad(GgufProblem.BAD_TENSOR, tensor("t", listOf(4), 256, 0)) // unknown element type
    bad(GgufProblem.BAD_TENSOR, tensor("t", listOf(4), 0xFFFFFFFFL, 0))
    bad(GgufProblem.BAD_TENSOR, tensor("t", listOf(4), 0, -1)) // offset with the top bit set
    // ggml lays tensors out back to back: an offset that is not the end of the previous tensor is refused.
    bad(GgufProblem.BAD_TENSOR, tensor("t", listOf(4), 0, 1L shl 40))
    bad(GgufProblem.BAD_TENSOR, tensor("t", listOf(4), 0, Long.MAX_VALUE))
    bad(GgufProblem.BAD_TENSOR, tensor("t", listOf(4), 0, 32)) // the first tensor starts at 0
  }

  // --- the whole byte extent of every tensor, by the pinned ggml type table ---

  /** (ggml type id, elements per block, bytes per block): the pinned table, spelled out for the test. */
  private val knownTypes =
    listOf(
      Triple(0L, 1L, 4L), Triple(1L, 1L, 2L), Triple(2L, 32L, 18L), Triple(3L, 32L, 20L), Triple(6L, 32L, 22L),
      Triple(7L, 32L, 24L), Triple(8L, 32L, 34L), Triple(9L, 32L, 36L), Triple(10L, 256L, 84L), Triple(11L, 256L, 110L),
      Triple(12L, 256L, 144L), Triple(13L, 256L, 176L), Triple(14L, 256L, 210L), Triple(15L, 256L, 292L),
      Triple(16L, 256L, 66L), Triple(17L, 256L, 74L), Triple(18L, 256L, 98L), Triple(19L, 256L, 50L),
      Triple(20L, 32L, 18L), Triple(21L, 256L, 110L), Triple(22L, 256L, 82L), Triple(23L, 256L, 136L),
      Triple(24L, 1L, 1L), Triple(25L, 1L, 2L), Triple(26L, 1L, 4L), Triple(27L, 1L, 8L), Triple(28L, 1L, 8L),
      Triple(29L, 256L, 56L), Triple(30L, 1L, 2L), Triple(34L, 256L, 54L), Triple(35L, 256L, 66L),
      Triple(39L, 32L, 17L), Triple(40L, 64L, 36L), Triple(41L, 128L, 18L), Triple(42L, 64L, 18L), Triple(43L, 1L, 1L),
    )

  /** One tensor of [type] and [dims] at offset 0 followed by exactly [dataBytes] bytes of data. */
  private fun oneTensor(type: Long, dims: List<Long>, dataBytes: Int) =
    file(emptyList(), listOf(tensor("t", dims, type, 0)), data = dataBytes)

  @Test
  fun aTensorWhoseLastBytesAreMissingIsRejectedForEveryKnownType() {
    for ((type, block, size) in knownTypes) {
      // Two rows of two blocks, so the extent depends on the block size, the row and the second dimension.
      val bytes = (2 * 2 * size).toInt()
      val dims = listOf(2 * block, 2)
      assertNull("type $type exact", check(oneTensor(type, dims, bytes)))
      assertRejected(GgufProblem.TRUNCATED, oneTensor(type, dims, bytes - 1))
      assertRejected(GgufProblem.TRUNCATED, oneTensor(type, dims, bytes / 2)) // only the first row
      assertRejected(GgufProblem.TRUNCATED, oneTensor(type, dims, 0))
      // A row that is not a whole number of blocks is not a tensor ggml can read.
      if (block > 1) assertRejected(GgufProblem.BAD_TENSOR, oneTensor(type, listOf(2 * block + 1, 2), bytes + 64))
    }
  }

  @Test
  fun theShortFinalTensorOfSeveralIsRejected() {
    // The first tensor is complete, the last one has only four of its sixteen bytes.
    val t = listOf(tensor("a", listOf(8), 0, 0), tensor("b", listOf(4), 0, 32))
    assertNull(check(file(emptyList(), t, data = 48)))
    assertRejected(GgufProblem.TRUNCATED, file(emptyList(), t, data = 36))
  }

  @Test
  fun aTensorTypeThatIsRemovedOrNotYetDefinedIsRejected() {
    for (type in listOf(4L, 5L, 31L, 32L, 33L, 36L, 37L, 38L, 44L, 45L, 255L, 256L, 0xFFFFFFFFL)) {
      assertRejected(GgufProblem.BAD_TENSOR, oneTensor(type, listOf(32), 4096))
    }
  }

  @Test
  fun aTensorTooBigToCountIsRejectedNotWrapped() {
    assertRejected(GgufProblem.BAD_TENSOR, oneTensor(0, listOf(Long.MAX_VALUE / 2), 64))
    assertRejected(GgufProblem.BAD_TENSOR, oneTensor(8, listOf(1L shl 62, 2), 64))
  }

  @Test
  fun everyTensorOffsetFollowsThePaddedSizeOfThePreviousOne() {
    // 4 F32 = 16 bytes, padded to the 32-byte alignment: the next one starts at 32, not 16.
    val ok = listOf(tensor("a", listOf(4), 0, 0), tensor("b", listOf(4), 0, 32))
    assertNull(check(file(emptyList(), ok, data = 64)))
    val tight = listOf(tensor("a", listOf(4), 0, 0), tensor("b", listOf(4), 0, 16))
    assertRejected(GgufProblem.BAD_TENSOR, file(emptyList(), tight, data = 64))
  }

  @Test
  fun anAlignmentKeyOfAnotherTypeIsRefusedHere() {
    val asString = kvString("general.alignment", "32")
    assertRejected(GgufProblem.BAD_ALIGNMENT, file(listOf(asString), emptyList()))
    val asArray = kvArray("general.alignment", 4, 1, ByteArray(4))
    assertRejected(GgufProblem.BAD_ALIGNMENT, file(listOf(asArray), emptyList()))
  }

  // --- keys llama.cpp reads with a typed accessor: another stored type would end the process ---

  /** A key/value of scalar [type] (gguf.md's ids) with a well-formed value of that type. */
  private fun kvOfType(key: String, type: Int): ByteArray {
    val o = Out().str(key).u32(type.toLong())
    return when (type) {
      T_STRING -> o.str("x").bytes()
      T_BOOL -> o.raw(byteArrayOf(1)).bytes()
      T_UINT16 -> o.raw(byteArrayOf(1, 0)).bytes()
      T_UINT64 -> o.u64(1).bytes()
      else -> o.u32(1).bytes()
    }
  }

  private fun inspect(bytes: ByteArray, projector: Boolean) =
    GgufHeader.inspect(ByteArrayInputStream(bytes), bytes.size.toLong(), projector).problem

  @Test
  fun aSplitIndexStoredAsAnythingButU16IsRefused() {
    assertNull(check(file(listOf(kvOfType("split.no", T_UINT16)), emptyList())))
    for (type in listOf(T_UINT32, T_INT32, T_UINT64, T_BOOL, T_STRING, T_FLOAT32)) {
      assertRejected(GgufProblem.WRONG_VALUE_TYPE, file(listOf(kvOfType("split.no", type)), emptyList()))
    }
    val asArray = kvArray("split.no", T_UINT16.toLong(), 1, byteArrayOf(0, 0))
    assertRejected(GgufProblem.WRONG_VALUE_TYPE, file(listOf(asArray), emptyList()))
    // ggml compares keys up to the first NUL, so a key holding one is judged as `split.no` too.
    assertRejected(GgufProblem.WRONG_VALUE_TYPE, file(listOf(kvOfType("split.no\u0000tail", T_UINT32)), emptyList()))
  }

  @Test
  fun aProjectorKeyStoredAsAnotherTypeIsRefusedForAProjector() {
    val keys =
      mapOf(
        "clip.has_vision_encoder" to T_BOOL,
        "clip.has_audio_encoder" to T_BOOL,
        "clip.use_gelu" to T_BOOL,
        "general.name" to T_STRING,
        "general.description" to T_STRING,
        "clip.projector_type" to T_STRING,
        "clip.vision.projector_type" to T_STRING,
        "clip.gen.audio.default_voice" to T_STRING,
        "clip.minicpmv_version" to T_INT32,
        "clip.vision.image_size" to T_UINT32,
        "clip.vision.patch_size" to T_UINT32,
        "clip.vision.embedding_length" to T_UINT32,
        "clip.vision.attention.head_count" to T_UINT32,
        "clip.audio.block_count" to T_UINT32,
        "clip.vision.projector.scale_factor" to T_UINT32,
        "clip.vision.attention.layer_norm_epsilon" to T_FLOAT32,
        "clip.vision.swiglu_clamp" to T_FLOAT32,
      )
    for ((key, right) in keys) {
      assertNull(key, inspect(file(listOf(kvOfType(key, right)), emptyList()), projector = true))
      for (wrong in listOf(T_UINT32, T_INT32, T_FLOAT32, T_BOOL, T_STRING, T_UINT64).filter { it != right }) {
        val bytes = file(listOf(kvOfType(key, wrong)), emptyList())
        assertEquals("$key as $wrong", GgufProblem.WRONG_VALUE_TYPE, inspect(bytes, projector = true))
        // A language model's keys are read through checked accessors: the same file is not refused as one.
        assertNull("$key as $wrong", inspect(bytes, projector = false))
      }
    }
  }

  // --- the strings the JNI layer copies out again are capped on their own ---

  /** A header with one string [key] of [length] zero bytes, produced on demand. */
  private fun bigStringFile(key: String, length: Long): Synthetic {
    val head = Out().raw("GGUF".toByteArray()).u32(3).u64(0).u64(1).str(key).u32(T_STRING.toLong()).u64(length).bytes()
    return Synthetic(head, length + 32)
  }

  private fun checkString(key: String, length: Long) = bigStringFile(key, length).let { GgufHeader.check(it, it.size) }

  @Test
  fun eachStringTheJniLayerCopiesPassesAtItsLimitAndIsRefusedOneByteOver() {
    val limits =
      mapOf(
        "general.architecture" to GgufHeader.MAX_ARCHITECTURE_BYTES,
        "general.name" to GgufHeader.MAX_NAME_BYTES,
        "general.size_label" to GgufHeader.MAX_NAME_BYTES,
        "tokenizer.chat_template" to GgufHeader.MAX_CHAT_TEMPLATE_BYTES,
      )
    for ((key, limit) in limits) {
      assertNull(key, checkString(key, limit))
      assertEquals(key, GgufProblem.METADATA_TOO_LARGE, checkString(key, limit + 1))
    }
  }

  @Test
  fun anArchitectureThatFitsTheBudgetTwiceButNotItsFurtherCopiesIsRefused() {
    // 100 MiB: two copies are inside the 256 MiB budget, so only the field's own limit refuses it.
    assertNull(checkString("general.license.text", 100L shl 20))
    assertEquals(GgufProblem.METADATA_TOO_LARGE, checkString("general.architecture", 100L shl 20))
  }

  // --- the memory the native metadata reader would need, bounded before it runs ---

  /** [head] followed by [zeros] zero bytes, produced on demand: a 600 MB "file" that costs nothing to hold. */
  private class Synthetic(private val head: ByteArray, private val zeros: Long) : InputStream() {
    private var pos = 0L
    val size: Long
      get() = head.size + zeros

    override fun read(): Int = if (pos >= size) -1 else (if (pos < head.size) head[pos.toInt()].toInt() and 0xff else 0).also { pos++ }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
      if (pos >= size) return -1
      val n = minOf(len.toLong(), size - pos).toInt()
      for (i in 0 until n) b[off + i] = if (pos + i < head.size) head[(pos + i).toInt()] else 0
      pos += n
      return n
    }

    override fun skip(n: Long): Long {
      val s = minOf(n, size - pos)
      pos += s
      return s
    }
  }

  /** A header with one array key/value of [count] elements of [elemSize] bytes each, then that many zero bytes. */
  private fun bigArrayFile(elemType: Long, count: Long, elemSize: Long): Synthetic {
    val head = Out().raw("GGUF".toByteArray()).u32(3).u64(0).u64(1).str("tokenizer.ggml.tokens").u32(9).u32(elemType).u64(count).bytes()
    return Synthetic(head, count * elemSize + 32) // 32 bytes of padding up to the (empty) data section
  }

  @Test
  fun aHugeArrayThatTheFileReallyHoldsIsRefusedBeforeNativeCodeCopiesIt() {
    // 512 MiB of u8: the file holds every byte, but the native reader needs about 1 GiB for it.
    val s = bigArrayFile(elemType = 0, count = 512L shl 20, elemSize = 1)
    assertEquals(GgufProblem.METADATA_TOO_LARGE, GgufHeader.check(s, s.size))
    // The same for wider elements and for floats.
    val f = bigArrayFile(elemType = 6, count = 128L shl 20, elemSize = 4)
    assertEquals(GgufProblem.METADATA_TOO_LARGE, GgufHeader.check(f, f.size))
  }

  @Test
  fun anArrayWithinTheBudgetStillPasses() {
    val s = bigArrayFile(elemType = 0, count = 100L shl 20, elemSize = 1) // about 200 MiB at the peak
    assertNull(GgufHeader.check(s, s.size))
  }

  @Test
  fun manyTinyStringsAddUpAndAreRefused() {
    // Eight bytes in the file, a std::string and its allocator slack in memory: 3M empty strings.
    val count = 3_000_000L
    val s = bigArrayFile(elemType = 8, count = count, elemSize = 8)
    assertEquals(GgufProblem.METADATA_TOO_LARGE, GgufHeader.check(s, s.size))
  }

  @Test
  fun aBigRealisticVocabularyAndMergeListStillPass() {
    // A quarter million tokens and a million merges of about a dozen bytes each.
    val tokens = Out().also { o -> repeat(250_000) { o.str("▁token$it") } }.bytes()
    val merges = Out().also { o -> repeat(1_000_000) { o.str("ab cd$it") } }.bytes()
    val big =
      file(
        listOf(
          kvString("general.architecture", "llama"),
          kvArray("tokenizer.ggml.tokens", 8, 250_000, tokens),
          kvArray("tokenizer.ggml.merges", 8, 1_000_000, merges),
        ),
        validTensors,
      )
    assertNull(check(big))
  }

  @Test
  fun aTensorTableTooBigForTheBudgetIsRefused() {
    // 600,000 tensor entries of 33 bytes each are 20 MB of file and 300 MB in memory.
    val head = Out().raw("GGUF".toByteArray()).u32(3).u64(600_000).u64(0).bytes()
    val s = Synthetic(head, 600_000L * 40)
    assertEquals(GgufProblem.METADATA_TOO_LARGE, GgufHeader.check(s, s.size))
  }

  @Test
  fun aZeroSizedDimensionIsNotAnOverflow() {
    assertNull(check(file(emptyList(), listOf(tensor("t", listOf(0, 1L shl 62, 1L shl 62), 0, 0)))))
  }

  @Test
  fun aHeaderLargerThanTheFileIsTruncatedNotAllocated() {
    // The stream is short but the declared size is enormous: the reader must hit EOF, not spin or allocate.
    // 100 MiB of bytes declared (inside the metadata budget), a stream that ends after the header.
    val head = Out().raw("GGUF".toByteArray()).u32(3).u64(0).u64(1).str("k").u32(9).u32(0).u64(100L shl 20).bytes()
    assertEquals(GgufProblem.TRUNCATED, GgufHeader.check(ByteArrayInputStream(head), 1L shl 50))
  }

  @Test
  fun aStreamThatSkipsZeroBytesStillTerminates() {
    val bytes = valid
    val stingy =
      object : InputStream() {
        private val inner = ByteArrayInputStream(bytes)

        override fun read(): Int = inner.read()

        override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, minOf(len, 3))

        override fun skip(n: Long): Long = 0
      }
    assertNull(GgufHeader.check(stingy, bytes.size.toLong()))
  }

  // --- fuzzing with fixed seeds: nothing may throw, hang or run out of memory ---

  @Test(timeout = 60_000)
  fun flippedBytesNeverEscapeAsAnExceptionAndSomeAreCaught() {
    var rejected = 0
    var accepted = 0
    for (seed in 0 until 4_000) {
      val rnd = Random(seed)
      val m = valid.copyOf()
      repeat(1 + rnd.nextInt(6)) { m[rnd.nextInt(m.size)] = rnd.nextInt(256).toByte() }
      if (check(m) == null) accepted++ else rejected++
    }
    // Flips in the tensor data are harmless and flips in the header are not: both happen.
    assertTrue("rejected $rejected", rejected > 500)
    assertTrue("accepted $accepted", accepted > 100)
  }

  @Test(timeout = 60_000)
  fun randomBytesAndRandomPrefixesNeverEscape() {
    for (seed in 0 until 2_000) {
      val rnd = Random(10_000L + seed)
      val random = ByteArray(rnd.nextInt(0, 400)).also { rnd.nextBytes(it) }
      check(random)
      // Valid magic and version in front of noise: the deeper parser sees random counts and lengths.
      val framed = "GGUF".toByteArray() + byteArrayOf(3, 0, 0, 0) + random
      check(framed)
      check(valid.copyOf(rnd.nextInt(valid.size + 1)))
    }
  }

  @Test(timeout = 60_000)
  fun mutatedHeaderFieldsBeyondTheFirstFewBytesAreCoveredToo() {
    // Overwrite aligned 8-byte words with extreme values: every length and count field is one.
    val extremes = longArrayOf(0, 1, -1, Long.MAX_VALUE, Long.MIN_VALUE, 1L shl 32, 1L shl 40, 0x7FFFFFFF)
    val headerEnd = valid.size - 256
    for (seed in 0 until 3_000) {
      val rnd = Random(20_000L + seed)
      val m = valid.copyOf()
      val at = rnd.nextInt(0, headerEnd - 7)
      val v = extremes[rnd.nextInt(extremes.size)]
      for (i in 0 until 8) m[at + i] = ((v shr (8 * i)) and 0xff).toByte()
      check(m)
    }
  }

  // --- files on disk, and the places the check is wired in ---

  private fun write(name: String, bytes: ByteArray) = tmp.newFile(name).apply { writeBytes(bytes) }

  @Test
  fun aFileOnDiskIsCheckedAndAMissingOneIsUnreadable() {
    assertNull(GgufHeader.check(write("ok.gguf", valid)))
    assertEquals(GgufProblem.BAD_MAGIC, GgufHeader.check(write("junk.gguf", ByteArray(100) { 7 })))
    assertEquals(GgufProblem.UNREADABLE, GgufHeader.check(File(tmp.root, "missing.gguf")))
    assertEquals(GgufProblem.UNREADABLE, GgufHeader.check(tmp.newFolder("a-directory")))
  }

  @Test
  fun readingMetadataOfACorruptFileAnswersNullWithoutTouchingNativeCode() {
    // If the check were skipped this would try to load liblomio_jni and fail with UnsatisfiedLinkError.
    assertNull(Gguf.read(write("bad.gguf", valid.copyOf(40)).absolutePath))
    assertNull(Gguf.read(File(tmp.root, "nope.gguf").absolutePath))
  }

  @Test
  fun loadingACorruptModelOrProjectorFailsWithTheReasonBeforeNativeCode() = runTest {
    val engine = LlamaEngine("/nonexistent-native-dir")
    val good = write("good.gguf", valid)
    val broken = write("broken.gguf", valid.copyOf(valid.size - 250))
    try {
      engine.load(broken.absolutePath, LoadParams())
      fail("loaded a truncated model")
    } catch (e: InvalidModelFileException) {
      assertEquals(GgufProblem.TRUNCATED, e.problem)
    }
    val state = engine.state.value
    assertTrue("state was $state", state is EngineState.Failed && state.message == GgufProblem.TRUNCATED.message)

    try {
      engine.load(good.absolutePath, LoadParams(mmprojPath = broken.absolutePath))
      fail("loaded with a truncated projector")
    } catch (e: InvalidModelFileException) {
      assertEquals(GgufProblem.TRUNCATED, e.problem)
    }
  }
}
