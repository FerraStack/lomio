package dev.lomio

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lomio.data.db.ModelState
import dev.lomio.llama.Gguf
import dev.lomio.llama.GgufHeader
import dev.lomio.llama.GgufProblem
import dev.lomio.llama.InvalidModelFileException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real native GGUF reader (liblomio_jni, ggml's gguf.cpp) on files whose metadata has the wrong
 * type for what the reader wants. Before the reader checked types, ggml's accessors GGML_ASSERT on
 * such a value and that is abort(): the whole instrumentation process dies, so these tests passing
 * at all is the proof. They run on the emulator in CI (see scripts/ci/emulator-e2e.sh).
 */
@RunWith(AndroidJUnit4::class)
class NativeGgufHardeningTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val dir = File(context.cacheDir, "native-gguf-hardening").apply { deleteRecursively(); mkdirs() }
  private val app
    get() = context.applicationContext as LomioApp

  @After fun cleanUp() {
    dir.deleteRecursively()
  }

  // --- a tiny GGUF writer: only key/values, no tensors ---

  private class Out {
    val b = ByteArrayOutputStream()

    fun u32(v: Long) = apply { for (i in 0 until 4) b.write(((v shr (8 * i)) and 0xff).toInt()) }

    fun u64(v: Long) = apply { for (i in 0 until 8) b.write(((v shr (8 * i)) and 0xff).toInt()) }

    fun str(s: String) = apply { val x = s.toByteArray(); u64(x.size.toLong()); b.write(x) }

    fun raw(x: ByteArray) = apply { b.write(x) }
  }

  private fun kvStr(key: String, v: String) = Out().str(key).u32(8).str(v).b.toByteArray()

  private fun kvU32(key: String, v: Long) = Out().str(key).u32(4).u32(v).b.toByteArray()

  private fun kvF32(key: String) = Out().str(key).u32(6).u32(0x3f800000).b.toByteArray()

  private fun kvBool(key: String) = Out().str(key).u32(7).raw(byteArrayOf(1)).b.toByteArray()

  private fun kvArr(key: String, elemType: Long, count: Long, payload: ByteArray) =
    Out().str(key).u32(9).u32(elemType).u64(count).raw(payload).b.toByteArray()

  private fun strings(vararg s: String) = Out().also { o -> s.forEach { o.str(it) } }.b.toByteArray()

  private fun gguf(vararg kvs: ByteArray, name: String = "m.gguf"): File {
    val o = Out().raw("GGUF".toByteArray()).u32(3).u64(0).u64(kvs.size.toLong())
    kvs.forEach { o.raw(it) }
    val header = o.b.toByteArray()
    return File(dir, name).apply { writeBytes(header + ByteArray((32 - header.size % 32) % 32 + 32)) }
  }

  private val arch = kvStr("general.architecture", "llama")

  @Test
  fun aWellTypedFileIsReadInFull() {
    val f =
      gguf(
        arch, kvU32("general.file_type", 15), kvU32("llama.context_length", 2048), kvU32("llama.block_count", 4),
        kvArr("llama.attention.head_count_kv", 5, 3, ByteArray(12).also { it[0] = 2; it[4] = 8; it[8] = 4 }),
        kvStr("general.name", "tiny"),
      )
    val m = Gguf.read(f.absolutePath)!!
    assertEquals("llama", m.architecture)
    assertEquals(15, m.fileType)
    assertEquals(2048, m.nCtxTrain)
    assertEquals(4, m.nLayer)
    assertEquals("per-layer values report the maximum", 8, m.nHeadKv)
    assertEquals("tiny", m.name)
  }

  @Test
  fun aStringWhereANumberIsExpectedIsIgnoredNotAborted() {
    val f =
      gguf(
        arch,
        kvStr("general.file_type", "Q4_K_M"),
        kvStr("llama.context_length", "4096"),
        kvStr("llama.block_count", "32"),
        kvStr("llama.embedding_length", ""),
        kvStr("llama.attention.head_count", "x".repeat(100)),
      )
    val m = Gguf.read(f.absolutePath)
    assertNotNull("the file is still readable", m)
    assertEquals("llama", m!!.architecture)
    assertNull(m.fileType)
    assertNull(m.nCtxTrain)
    assertNull(m.nLayer)
    assertNull(m.nEmbd)
    assertNull(m.nHead)
  }

  @Test
  fun anArrayOfStringsWhereANumberIsExpectedIsIgnoredNotAborted() {
    val f =
      gguf(
        arch,
        kvArr("llama.block_count", 8, 3, strings("a", "bb", "ccc")),
        kvArr("llama.attention.head_count_kv", 8, 0, ByteArray(0)), // an empty array of strings
        kvArr("llama.attention.head_count", 8, 1, strings("only")),
        kvArr("llama.embedding_length", 6, 2, ByteArray(8)), // floats have no integer reading
        kvArr("llama.context_length", 7, 2, byteArrayOf(1, 0)), // neither do bools
      )
    val m = Gguf.read(f.absolutePath)
    assertNotNull(m)
    assertNull(m!!.nLayer)
    assertNull(m.nHeadKv)
    assertNull(m.nHead)
    assertNull(m.nEmbd)
    assertNull(m.nCtxTrain)
  }

  @Test
  fun floatsAndBoolsWhereNumbersAreExpectedAreIgnored() {
    val f = gguf(arch, kvF32("llama.block_count"), kvBool("llama.context_length"), kvF32("general.file_type"))
    val m = Gguf.read(f.absolutePath)
    assertNotNull(m)
    assertNull(m!!.nLayer)
    assertNull(m.nCtxTrain)
    assertNull(m.fileType)
  }

  @Test
  fun aNumberWhereAStringIsExpectedIsIgnored() {
    val f = gguf(arch, kvU32("general.name", 7), kvArr("general.size_label", 8, 1, strings("1B")), kvU32("tokenizer.chat_template", 1))
    val m = Gguf.read(f.absolutePath)
    assertNotNull(m)
    assertNull(m!!.name)
    assertNull(m.sizeLabel)
    assertNull(m.chatTemplate)
  }

  @Test
  fun aNonStringArchitectureLeavesTheArchitectureKeysUnread() {
    val f = gguf(kvU32("general.architecture", 5), kvU32("llama.block_count", 4))
    val m = Gguf.read(f.absolutePath)
    assertNotNull(m)
    assertNull(m!!.architecture)
    assertNull(m.nLayer)
  }

  // --- a normal vocabulary still loads; an enormous array is refused without a kill ---

  @Test
  fun anOrdinaryBigVocabularyIsStillReadNatively() {
    val n = 200_000
    val tokens = Out().also { o -> repeat(n) { o.str("tok$it") } }.b.toByteArray()
    val f = gguf(arch, kvU32("llama.block_count", 12), kvArr("tokenizer.ggml.tokens", 8, n.toLong(), tokens))
    val m = Gguf.read(f.absolutePath)
    assertNotNull(m)
    assertEquals(12, m!!.nLayer)
  }

  @Test
  fun anArrayThatNeedsAGigabyteIsRefusedAndTheProcessLives() {
    // A sparse 600 MB file holding a real 512 MiB array of bytes: the file really has every byte.
    val head = Out().raw("GGUF".toByteArray()).u32(3).u64(0).u64(1).str("tokenizer.ggml.token_type").u32(9).u32(0).u64(512L shl 20).b.toByteArray()
    val f = File(dir, "huge.gguf")
    RandomAccessFile(f, "rw").use { it.write(head); it.setLength(head.size + (512L shl 20)) }
    assertEquals(GgufProblem.METADATA_TOO_LARGE, GgufHeader.check(f))
    assertNull(Gguf.read(f.absolutePath))
  }

  @Test
  fun metadataNearTheBudgetWithEveryCopiedStringAtItsLimitIsReadAndTheProcessLives() {
    // The most the check lets through: each string the JNI layer copies at its limit, and an array
    // that ggml holds twice while reading (2 x 120 MiB of the 256 MiB budget).
    val architecture = "a".repeat(GgufHeader.MAX_ARCHITECTURE_BYTES.toInt())
    val name = "n".repeat(GgufHeader.MAX_NAME_BYTES.toInt())
    val template = "t".repeat(GgufHeader.MAX_CHAT_TEMPLATE_BYTES.toInt())
    val array = 120L shl 20
    val head =
      Out()
        .raw("GGUF".toByteArray()).u32(3).u64(0).u64(5)
        .raw(kvStr("general.architecture", architecture))
        .raw(kvStr("general.name", name))
        .raw(kvStr("general.size_label", name))
        .raw(kvStr("tokenizer.chat_template", template))
        .str("tokenizer.ggml.token_type").u32(9).u32(0).u64(array)
        .b.toByteArray()
    val f = File(dir, "near-budget.gguf")
    // The array's zeros, then padding up to the (empty) data section.
    RandomAccessFile(f, "rw").use { it.write(head); it.setLength((head.size + array + 31) / 32 * 32) }
    assertNull(GgufHeader.check(f))
    val m = Gguf.read(f.absolutePath)!!
    assertEquals(architecture, m.architecture)
    assertEquals(name, m.name)
    assertEquals(name, m.sizeLabel)
    assertEquals(template, m.chatTemplate)
  }

  @Test
  fun anArchitectureOverItsLimitNeverReachesTheNativeReader() {
    val f = gguf(kvStr("general.architecture", "a".repeat(GgufHeader.MAX_ARCHITECTURE_BYTES.toInt() + 1)))
    assertEquals(GgufProblem.METADATA_TOO_LARGE, GgufHeader.check(f))
    assertNull(Gguf.read(f.absolutePath))
  }

  @Test
  fun anImportOverTheMetadataBudgetIsRefusedWithAReasonAndNothingIsKept() {
    // Three million empty strings: 24 MB of file, several hundred MB for the native reader.
    val head = Out().raw("GGUF".toByteArray()).u32(3).u64(0).u64(1).str("tokenizer.ggml.tokens").u32(9).u32(8).u64(3_000_000).b.toByteArray()
    val f = File(dir, "many-strings.gguf")
    RandomAccessFile(f, "rw").use { it.write(head); it.setLength(head.size + 3_000_000L * 8) }
    val before = runBlocking { app.container.models.all() }.size
    try {
      runBlocking { app.container.models.importLocal(Uri.fromFile(f)) }
      fail("imported a file the native reader can't safely read")
    } catch (e: InvalidModelFileException) {
      assertEquals(GgufProblem.METADATA_TOO_LARGE, e.problem)
    }
    assertEquals(before, runBlocking { app.container.models.all() }.size)
    val local = File(app.container.models.modelsDir, "local")
    assertTrue("no copy or .part left", local.listFiles().orEmpty().none { it.name.startsWith("many-strings") })
  }

  @Test
  fun aTruncatedTensorIsNotImportedAsReady() {
    // One F32 tensor of four elements (16 bytes) with only 4 bytes of data after the header.
    val o = Out().raw("GGUF".toByteArray()).u32(3).u64(1).u64(0)
    o.str("w").u32(1).u64(4).u32(0).u64(0)
    val header = o.b.toByteArray()
    val padded = header + ByteArray((32 - header.size % 32) % 32)
    val f = File(dir, "cut.gguf").apply { writeBytes(padded + ByteArray(4)) }
    val before = runBlocking { app.container.models.all() }
    try {
      runBlocking { app.container.models.importLocal(Uri.fromFile(f)) }
      fail("imported a model whose tensor is cut short")
    } catch (e: InvalidModelFileException) {
      assertEquals(GgufProblem.TRUNCATED, e.problem)
    }
    val after = runBlocking { app.container.models.all() }
    assertEquals("no row, in particular no READY one", before.map { it.id }, after.map { it.id })
    assertTrue(after.none { it.state == ModelState.READY && it.filePath?.contains("/local/") == true && File(it.filePath!!).length() == f.length() })
  }
}
