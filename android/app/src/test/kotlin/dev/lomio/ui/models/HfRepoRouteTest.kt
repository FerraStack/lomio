package dev.lomio.ui.models

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.data.GgufReader
import dev.lomio.data.ModelRepository
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.ModelState
import dev.lomio.data.db.downloadBytes
import dev.lomio.data.hf.HfClient
import dev.lomio.data.hf.HfFile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * The repository route of the Models screen against the real Bonsai repo listing (names, sizes and
 * LFS hashes as the Hub returns them) and a real [ModelRepository] on an in-memory database.
 */
@RunWith(AndroidJUnit4::class)
class HfRepoRouteTest {
  @get:Rule val tmp = TemporaryFolder()

  private val server = MockWebServer()
  private val ctx = ApplicationProvider.getApplicationContext<Context>()
  private lateinit var db: LomioDatabase
  private val scheduler = RecordingScheduler(ctx)
  private val queued
    get() = scheduler.queued

  @Before
  fun setUp() {
    server.start()
    db = LomioDatabase.inMemory(ctx)
  }

  @After
  fun tearDown() {
    db.close()
    server.close()
  }

  private fun repository(reader: GgufReader = GgufReader { null }) = ModelRepository(ctx, db, scheduler, reader)

  private fun entry(path: String, size: Long, oid: String) =
    """{"type":"file","path":"$path","size":134,"lfs":{"oid":"$oid","size":$size,"pointerSize":134}}"""

  /** prism-ml/Ternary-Bonsai-2-2B-gguf at its pinned commit: three weights, two projectors. */
  private suspend fun bonsaiFiles(): List<HfFile> {
    server.enqueue(MockResponse.Builder().body("""{"sha":"$REVISION"}""").build())
    val tree =
      listOf(
        """{"type":"file","path":"README.md","size":8755}""",
        entry(PQ2, 517_312_992, "d5f01a4ecaf49239653308ee732ad1a0c5f802c0ddb997549fc7b694c8b45928"),
        entry(PTQ1, 429_183_456, "36061ad406df8a4903a6db005be350c50fabfaf717f9ef0acf4b76adcd9929fa"),
        entry(Q2, 546_689_504, Q2_SHA),
        entry(PROJ_BF16, 671_372_832, "b48586d703bb776ad6f2e82e018d571e4e7aa12f3c1a9098d93db15f87008f5b"),
        entry(PROJ_Q8, 364_664_352, Q8_SHA),
      )
    server.enqueue(MockResponse.Builder().body(tree.joinToString(",", "[", "]")).build())
    return HfClient(OkHttpClient(), server.url("/").toString().removeSuffix("/")).ggufFiles(REPO)
  }

  @Test
  fun pickingQ2FromTheRepoQueuesTheWeightsAndTheQ8Projector() = runTest {
    val route = HfRepoRoute(repository())
    val listing = route.listing(bonsaiFiles())

    // Weights are the only rows: neither projector (`mmproj` sits in the middle of both names).
    assertEquals(listOf(PTQ1, PQ2, Q2), listing.weights.map { it.path })
    assertTrue(listing.weights.none { it.isProjector })
    assertEquals(PROJ_Q8, listing.projector?.path)

    val q2 = listing.weights.single { it.quant == "Q2_0" }
    val record = route.download(q2, starterProjector = null, repoProjector = listing.projector)

    val stored = db.models().findByHf(REPO, Q2)!!
    assertEquals(record.id, stored.id)
    assertEquals(546_689_504L, stored.sizeBytes)
    assertEquals(Q2_SHA, stored.sha256)
    assertEquals(PROJ_Q8, stored.mmprojFile)
    assertEquals(364_664_352L, stored.mmprojSize)
    assertEquals(Q8_SHA, stored.mmprojSha256)
    assertEquals(ModelState.QUEUED, stored.state)
    assertEquals("Q2_0", stored.quant)
    assertEquals(546_689_504L + 364_664_352L, stored.downloadBytes)
    assertEquals(listOf(stored.id to stored.downloadBytes), queued)
    // The projectors did not become models of their own.
    assertEquals(1, db.models().observeAll().first().size)
  }

  @Test
  fun aProjectorIsNeverQueuedAsAModel() = runTest {
    val route = HfRepoRoute(repository())
    val files = bonsaiFiles()
    val listing = route.listing(files)
    val projectors = files.filter { it.isProjector }
    assertEquals(listOf(PROJ_Q8, PROJ_BF16).sorted(), projectors.map { it.path }.sorted())
    projectors.forEach { projector ->
      val failure = runCatching { route.download(projector, starterProjector = null, repoProjector = listing.projector) }.exceptionOrNull()
      assertTrue("${projector.path}: $failure", failure is IllegalArgumentException)
    }
    assertTrue(db.models().observeAll().first().isEmpty())
    assertTrue(queued.isEmpty())
  }

  @Test
  fun theStarterCardQueuesTheSamePairAsTheRepoRoute() = runTest {
    val route = HfRepoRoute(repository())
    val bonsai = RECOMMENDED.first { it.quant == "Q2_0" }
    assertEquals(REPO, bonsai.repo)
    assertEquals(Q2, bonsai.file)
    assertEquals(PROJ_Q8, bonsai.projector?.file)

    route.download(bonsai.toHfFile(), starterProjector = bonsai.toProjectorFile(), repoProjector = null)

    val stored = db.models().findByHf(bonsai.repo, bonsai.file)!!
    assertEquals(bonsai.revision, stored.hfRevision)
    assertEquals(bonsai.sha256, stored.sha256)
    assertEquals(PROJ_Q8, stored.mmprojFile)
    assertEquals(bonsai.projector!!.sizeBytes, stored.mmprojSize)
    assertEquals(bonsai.projector!!.sha256, stored.mmprojSha256)
    assertEquals(bonsai.totalBytes, stored.downloadBytes)
  }

  @Test
  fun aProjectorFromAnotherRepoIsNotAttached() = runTest {
    val route = HfRepoRoute(repository())
    val listing = route.listing(bonsaiFiles())
    val foreign = HfFile("other/repo", "other-mmproj-Q8_0.gguf", 1_000, null)
    route.download(listing.weights.single { it.quant == "Q2_0" }, starterProjector = null, repoProjector = foreign)
    assertNull(db.models().findByHf(REPO, Q2)!!.mmprojFile)
  }

  @Test
  fun theQ2LabelStaysFromQueuedThroughReady() = runTest {
    val route = HfRepoRoute(repository())
    val listing = route.listing(bonsaiFiles())
    val q2 = listing.weights.single { it.quant == "Q2_0" }
    val queuedRecord = route.download(q2, starterProjector = null, repoProjector = listing.projector)
    assertEquals("Q2_0", db.models().get(queuedRecord.id)!!.quant)

    // Ready: the download runner applies the GGUF header (llama_ftype 41 = Q2_0) to the record.
    val file = tmp.newFile(Q2)
    val ready = queuedRecord.copy(state = ModelState.READY, bytesDone = queuedRecord.downloadBytes, filePath = file.absolutePath)
    assertEquals("Q2_0", repository(GgufReader { ggufHeader(41) }).withMetadata(ready, file).quant)
    // An unreadable header, or one without a file type, keeps the label the record was queued with.
    assertEquals("Q2_0", repository(GgufReader { null }).withMetadata(ready, file).quant)
    assertEquals("Q2_0", repository(GgufReader { ggufHeader(null) }).withMetadata(ready, file).quant)
    // And the header alone is enough: a record without a label gets it from file type 41.
    assertEquals("Q2_0", repository(GgufReader { ggufHeader(41) }).withMetadata(ready.copy(quant = null), file).quant)
  }

  private companion object {
    const val REPO = "prism-ml/Ternary-Bonsai-2-2B-gguf"
    const val REVISION = "a6032a5089ac27e96be3a80c7b42d1ad0bd89887"
    const val Q2 = "Ternary-Bonsai-2-2B-Q2_0.gguf"
    const val PQ2 = "Ternary-Bonsai-2-2B-PQ2_0.gguf"
    const val PTQ1 = "Ternary-Bonsai-2-2B-PTQ1_0.gguf"
    const val PROJ_Q8 = "Ternary-Bonsai-2-2B-mmproj-Q8_0.gguf"
    const val PROJ_BF16 = "Ternary-Bonsai-2-2B-mmproj-BF16.gguf"
    const val Q2_SHA = "c2893fa6f951daee8b7263d5f49b455e57989ef56417a22125b03566dc560650"
    const val Q8_SHA = "ac9934e8d7966d0d62442c202ec8fdad99a045dea79366c1a4a246a46f5c0533"
  }
}
