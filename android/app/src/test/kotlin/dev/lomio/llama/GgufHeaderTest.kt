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
    // The tensor data starts at the 32-aligned end of the header; the last tensor starts 128 bytes in.
    val headerEnd = valid.size - 256
    val firstAcceptable = headerEnd + 128 + 1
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
    val aligned = ByteArray(((headerLen + 63) / 64) * 64 + 4)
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
    bad(GgufProblem.TRUNCATED, tensor("t", listOf(4), 0, 1L shl 40)) // data starts past the end of the file
    bad(GgufProblem.TRUNCATED, tensor("t", listOf(4), 0, Long.MAX_VALUE))
  }

  @Test
  fun aZeroSizedDimensionIsNotAnOverflow() {
    assertNull(check(file(emptyList(), listOf(tensor("t", listOf(0, 1L shl 62, 1L shl 62), 0, 0)))))
  }

  @Test
  fun aHeaderLargerThanTheFileIsTruncatedNotAllocated() {
    // The stream is short but the declared size is enormous: the reader must hit EOF, not spin or allocate.
    val head = Out().raw("GGUF".toByteArray()).u32(3).u64(0).u64(1).str("k").u32(9).u32(0).u64(1L shl 40).bytes()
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
