package dev.lomio.data.transfer

import dev.lomio.data.ModelFiles
import dev.lomio.data.Shard
import dev.lomio.data.db.ModelEntity
import dev.lomio.data.db.ModelSource
import dev.lomio.data.db.ModelState
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GgufExportTest {
  @get:Rule val dir = TemporaryFolder()

  private fun model(file: File) = ModelEntity(
    id = "1", displayName = "Tiny", source = ModelSource.LOCAL, filePath = file.absolutePath,
    sizeBytes = file.length(), state = ModelState.READY, createdAt = 0,
  )

  @Test fun roundTripIncludesAllBytesAndChecksTheHash() = runTest {
    val root = dir.newFolder("models")
    val payload = ByteArray(1_245_123) { (it % 239).toByte() }
    val file = File(root, "tiny.gguf").apply { writeBytes(payload) }
    val hash = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it.toInt() and 255) }
    val part = exportParts(root, model(file).copy(sha256 = hash)).single()
    val output = ByteArrayOutputStream()
    val progress = mutableListOf<Long>()
    part.writeTo(output) { progress += it }
    assertTrue(progress.size >= 3)
    assertEquals(payload.size.toLong(), progress.last())
    assertArrayEquals(payload, output.toByteArray())
    assertTrue(runCatching { part.copy(sha256 = "0".repeat(64)).writeTo(ByteArrayOutputStream()) {} }.isFailure)
    file.writeBytes(payload.take(64).toByteArray())
    assertTrue(runCatching { part.writeTo(ByteArrayOutputStream()) {} }.isFailure)
  }

  @Test fun refusesUnreadyPrivateOrPartialFiles() {
    val root = dir.newFolder("models")
    val outside = File(dir.newFolder("models-other"), "hidden.gguf").apply { writeText("GGUF") }
    val file = File(root, "test.gguf").apply { writeText("GGUF") }
    val privateFile = File(root, "state.json").apply { writeText("{}") }
    val row = model(file)
    listOf(
      model(outside), model(privateFile), row.copy(state = ModelState.DOWNLOADING),
      row.copy(filePath = null), row.copy(sizeBytes = file.length() + 1), row.copy(shards = "bad"),
      row.copy(mmprojPath = outside.absolutePath),
    ).forEach { assertTrue(runCatching { exportParts(root, it) }.isFailure) }
  }

  @Test fun shardNamesAndProjectorAreKeptAndCopiedOneAtATime() = runTest {
    val root = dir.newFolder("models")
    val files = listOf("tiny-00001-of-00002.gguf", "tiny-00002-of-00002.gguf", "mmproj.gguf")
      .map { File(root, it).apply { writeText(it) } }
    val row = model(files[0]).copy(
      sizeBytes = files[0].length() + files[1].length(),
      shards = ModelFiles.encodeShards(files.take(2).map { Shard("sub/${it.name}", it.length()) }),
      mmprojPath = files[2].absolutePath,
    )
    val parts = exportParts(root, row)
    assertEquals(files.map { it.name }, parts.map { it.name })
    assertEquals(listOf(false, false, true), parts.map { it.projector })
    for (part in parts) {
      val out = ByteArrayOutputStream()
      part.writeTo(out) {}
      assertEquals(part.name, out.toString("UTF-8"))
    }
  }

  @Test fun cancellationStopsAfterAChunkAndPreservesTheOriginal() = runTest {
    val file = dir.newFile("model.gguf").apply { writeBytes(ByteArray(1_500_000)) }
    val part = exportParts(dir.root, model(file)).single()
    val out = ByteArrayOutputStream()
    val copy = launch { part.writeTo(out) { cancel() } }
    copy.join()
    assertTrue(copy.isCancelled)
    assertTrue(out.size() in 1 until 1_500_000)
    assertEquals(1_500_000L, file.length())
  }
}
