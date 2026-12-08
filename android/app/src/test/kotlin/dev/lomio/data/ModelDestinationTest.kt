package dev.lomio.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.ModelEntity
import dev.lomio.data.db.ModelSource
import dev.lomio.data.db.ModelState
import dev.lomio.data.download.DownloadScheduler
import dev.lomio.data.hf.HfFile
import dev.lomio.ui.models.RecordingScheduler
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Where a Hugging Face download lands. A repository keeps the same file name in several folders
 * (one folder per quantisation is common), so the folder is part of the destination: two models
 * never share a file on disk, and downloading one can't replace the other's weights.
 */
@RunWith(AndroidJUnit4::class)
class ModelDestinationTest {
  private val ctx: Context = ApplicationProvider.getApplicationContext()
  private lateinit var db: LomioDatabase
  private lateinit var repo: ModelRepository

  @Before
  fun setUp() {
    db = LomioDatabase.inMemory(ctx)
    repo = ModelRepository(ctx, db, RecordingScheduler(ctx), GgufReader { null })
  }

  @After
  fun tearDown() {
    db.close()
    repo.modelsDir.deleteRecursively()
  }

  private fun hf(path: String, size: Long = 1_000) = HfFile("o/r", path, size, null, "0123456789abcdef0123456789abcdef01234567")

  @Test
  fun theSameFileNameInTwoFoldersIsTwoFilesOnDisk() = runTest {
    val a = repo.download(hf("Q4_K_M/model.gguf"))
    val b = repo.download(hf("Q8_0/model.gguf"))
    val c = repo.download(hf("model.gguf"))
    val paths = listOf(a, b, c).map { it.filePath!! }
    assertEquals("three distinct files", 3, paths.toSet().size)
    for (p in paths) assertEquals("model.gguf", File(p).name)
    // A file at the top of the repository keeps the simple layout.
    assertEquals(File(repo.modelsDir, "hf_o_r/model.gguf").absolutePath, c.filePath)
  }

  @Test
  fun splitModelsWithTheSamePartNamesInTwoFoldersDoNotShareParts() = runTest {
    fun split(folder: String) =
      (1..2).map { hf("$folder/big-0000$it-of-00002.gguf") }.let { parts ->
        parts.first().copy(parts = parts, sizeBytes = parts.sumOf { it.sizeBytes })
      }
    val q4 = repo.download(split("Q4_K_M"))
    val q8 = repo.download(split("Q8_0"))
    val q4Files = ModelFiles.weights(q4).map { it.absolutePath }
    val q8Files = ModelFiles.weights(q8).map { it.absolutePath }
    assertEquals(2, q4Files.size)
    assertTrue("no part is shared", q4Files.intersect(q8Files.toSet()).isEmpty())
    assertEquals("parts of one model stay together, as llama.cpp needs", 1, q4Files.map { File(it).parent }.toSet().size)
  }

  private fun nameBytes(f: File) = f.name.toByteArray().size

  @Test
  fun aDeepFolderStillGivesNamesTheFileSystemTakes() = runTest {
    // Escaped, this folder is "sub_" + 125 + "%2F" + 125 = 257 bytes: over the 255 a name may have.
    val deep = "x".repeat(125) + "/" + "y".repeat(125)
    val twin = "x".repeat(125) + "/" + "y".repeat(124) + "z"
    val cyrillic = "модель".repeat(40) // 480 bytes of two-byte letters
    val emoji = "😀".repeat(100) // surrogate pairs, four bytes each
    val files = listOf(deep, twin, cyrillic, emoji).map { repo.hfDestination("o/r", "$it/model.gguf") }
    assertEquals("each folder keeps its own directory", 4, files.map { it.parent }.toSet().size)
    for (f in files) {
      assertTrue("${nameBytes(f.parentFile!!)} bytes", nameBytes(f.parentFile!!) <= 240)
      assertEquals("whole characters only", f.parentFile!!.name, String(f.parentFile!!.name.toByteArray()))
      assertTrue(f.parentFile!!.mkdirs())
      f.writeText("x") // ENAMETOOLONG would throw here
    }
    assertEquals(files[0], repo.hfDestination("o/r", "$deep/model.gguf"))
  }

  @Test
  fun aFolderNameAtTheLimitIsKeptAndOneByteOverIsShortened() = runTest {
    val atLimit = "x".repeat(240 - "sub_".length)
    assertEquals("sub_$atLimit", repo.hfDestination("o/r", "$atLimit/m.gguf").parentFile!!.name)
    val over = repo.hfDestination("o/r", "${atLimit}x/m.gguf").parentFile!!.name
    assertEquals(240, over.length)
    assertTrue(over, over.contains("%~"))
  }

  @Test
  fun theSiblingOfAShortenedFolderIsStillAValidName() = runTest {
    val deep = "x".repeat(300)
    val taken = repo.hfDestination("o/r", "$deep/m.gguf")
    db.models().upsert(
      ModelEntity(
        id = "owner", source = ModelSource.LOCAL, displayName = "owner",
        filePath = taken.absolutePath, sizeBytes = 1, state = ModelState.READY, createdAt = 1,
      )
    )
    val fresh = File(repo.download(hf("$deep/m.gguf")).filePath!!)
    assertNotEquals(taken, fresh)
    assertTrue(nameBytes(fresh.parentFile!!) <= 255)
    assertTrue(fresh.parentFile!!.mkdirs())
  }

  @Test
  fun foldersThatLookAlikeAreNotMerged() = runTest {
    val a = repo.download(hf("a/b/x.gguf"))
    val b = repo.download(hf("a%2Fb/x.gguf"))
    val c = repo.download(hf("a_b/x.gguf"))
    assertEquals(3, listOf(a, b, c).map { it.filePath }.toSet().size)
  }

  @Test
  fun aModelThatAlreadyOwnsTheOldFlatPathIsNotOverwrittenByANewDownload() = runTest {
    // Downloaded before folders counted: its row points at the flat name for "Q4_K_M/x.gguf".
    val flat = File(repo.modelsDir, "hf_o_r/x.gguf").apply { parentFile!!.mkdirs(); writeText("old model") }
    db.models().upsert(
      ModelEntity(
        id = "legacy", source = ModelSource.HF, hfRepo = "o/r", hfFile = "Q4_K_M/x.gguf", displayName = "legacy",
        filePath = flat.absolutePath, sizeBytes = 9, state = ModelState.READY, createdAt = 1,
      )
    )
    val fresh = repo.download(hf("x.gguf"))
    assertNotEquals(flat.absolutePath, fresh.filePath)
    assertEquals("old model", flat.readText())
    // The legacy row keeps working when it is asked to download again: it reuses its own path.
    val again = repo.download(hf("Q4_K_M/x.gguf"))
    assertEquals(flat.absolutePath, again.filePath)
  }

  @Test
  fun deletingAModelRemovesItsFolderButNeverTheModelsDirectory() = runTest {
    val m = repo.download(hf("Q4_K_M/model.gguf"))
    File(m.filePath!!).parentFile!!.mkdirs()
    File(m.filePath!!).writeText("x")
    repo.delete(m.id)
    assertFalse(File(m.filePath!!).parentFile!!.exists())
    assertFalse(File(repo.modelsDir, "hf_o_r").exists())
    assertTrue(repo.modelsDir.exists())
  }
}
