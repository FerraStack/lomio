package dev.lomio.data

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.download.DownloadScheduler
import dev.lomio.domain.JsonDepth
import dev.lomio.llama.GgufProblem
import dev.lomio.llama.InvalidModelFileException
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** A `.gguf` picked from another app is copied in only if its header holds together. */
@RunWith(AndroidJUnit4::class)
class ModelImportHardeningTest {
  private val ctx: Context = ApplicationProvider.getApplicationContext()
  private lateinit var db: LomioDatabase
  private lateinit var repo: ModelRepository

  @Before
  fun setUp() {
    db = LomioDatabase.inMemory(ctx)
    repo = ModelRepository(ctx, db, DownloadScheduler(ctx), GgufReader { null })
  }

  @After
  fun tearDown() {
    db.close()
    File(repo.modelsDir, "local").deleteRecursively()
  }

  private fun pick(name: String, bytes: ByteArray): Uri =
    Uri.parse("content://lomio.test/$name").also { shadowOf(ctx.contentResolver).registerInputStream(it, ByteArrayInputStream(bytes)) }

  private fun localFiles() = File(repo.modelsDir, "local").listFiles().orEmpty().toList()

  /** "GGUF", version 3, no tensors, no key/values, padded to the 32-byte alignment. */
  private val emptyButValid =
    "GGUF".toByteArray() + byteArrayOf(3, 0, 0, 0) + ByteArray(16) + ByteArray(8)

  @Test
  fun aFileThatIsNotGgufIsRefusedWithAReasonAndNothingIsKept() = runTest {
    try {
      repo.importLocal(pick("notes.gguf", "this is a text file, not a model".toByteArray()))
      fail("imported a text file")
    } catch (e: InvalidModelFileException) {
      assertEquals(GgufProblem.BAD_MAGIC, e.problem)
      assertTrue(e.message!!.isNotBlank())
    }
    assertTrue(repo.all().isEmpty())
    assertEquals("neither the copy nor its .part file is left", emptyList<File>(), localFiles())
  }

  @Test
  fun aTruncatedHeaderIsRefused() = runTest {
    val cut = emptyButValid.copyOf(10)
    try {
      repo.importLocal(pick("cut.gguf", cut))
      fail()
    } catch (e: InvalidModelFileException) {
      assertEquals(GgufProblem.TOO_SMALL, e.problem)
    }
    assertTrue(localFiles().isEmpty())
  }

  @Test
  fun aHostileCountIsRefusedBeforeAnyoneAllocatesForIt() = runTest {
    val hostile = "GGUF".toByteArray() + byteArrayOf(3, 0, 0, 0) + ByteArray(8) { 0 } + ByteArray(7) { 0xFF.toByte() } + byteArrayOf(0x7F) + ByteArray(8)
    try {
      repo.importLocal(pick("big.gguf", hostile))
      fail()
    } catch (e: InvalidModelFileException) {
      assertEquals(GgufProblem.BAD_COUNT, e.problem)
    }
    assertTrue(repo.all().isEmpty())
  }

  @Test
  fun aWellFormedHeaderIsImported() = runTest {
    val m = repo.importLocal(pick("ok.gguf", emptyButValid))
    assertEquals(1, repo.all().size)
    assertTrue(File(m.filePath!!).exists())
    assertFalse(File(m.filePath!! + ".part").exists())
  }

  @Test
  fun jsonDepthCountsNestingNotBracketsInStrings() {
    assertFalse(JsonDepth.exceeds("""{"a":[{"b":[1,2,{"c":[]}]}]}"""))
    assertFalse(JsonDepth.exceeds("""{"a":"[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[["}"""))
    assertFalse(JsonDepth.exceeds("""{"a":"\"[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[["}"""))
    assertTrue(JsonDepth.exceeds("[".repeat(33)))
    assertFalse(JsonDepth.exceeds("[".repeat(32) + "]".repeat(32)))
    assertTrue(JsonDepth.exceeds("{\"a\":".repeat(40)))
    assertFalse(JsonDepth.exceeds(""))
  }
}
