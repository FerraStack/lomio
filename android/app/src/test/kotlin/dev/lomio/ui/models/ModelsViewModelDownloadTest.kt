package dev.lomio.ui.models

import android.content.Context
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.data.GgufReader
import dev.lomio.data.ModelRepository
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.ModelState
import dev.lomio.data.db.downloadBytes
import dev.lomio.data.hf.HfClient
import dev.lomio.data.hf.HfFile
import dev.lomio.engine.DeviceMemory
import dev.lomio.engine.DeviceMemoryProvider
import dev.lomio.engine.LoadOutcome
import dev.lomio.llama.EngineState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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
 * The Download actions of the Models screen, called the way the UI calls them (`downloadRecommended`
 * on a starter card, `openRepo` then `download` on a repository row), against the real Bonsai
 * repository listing (names, sizes and hashes as the Hub returns them) and a real [ModelRepository]
 * on an in-memory database. The actions derive the projector themselves: a test that hands one in
 * cannot exist, and dropping it on either path fails the tests below.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ModelsViewModelDownloadTest {
  @get:Rule val tmp = TemporaryFolder()

  private val server = MockWebServer()
  private val ctx = ApplicationProvider.getApplicationContext<Context>()
  private lateinit var db: LomioDatabase
  private lateinit var scheduler: RecordingScheduler
  private lateinit var vm: ModelsViewModel

  private class Deps(
    override val models: ModelRepository,
    override val hfClient: HfClient,
    override val recommended: List<RecommendedModel>,
    override val text: Resources,
  ) : ModelsDeps {
    override val memory = DeviceMemoryProvider { DeviceMemory(availableBytes = 8L shl 30, totalBytes = 8L shl 30) }
    override val activeModelId: StateFlow<String?> = MutableStateFlow(null)
    override val engineState: StateFlow<EngineState> = MutableStateFlow(EngineState.Idle)

    override suspend fun load(modelId: String): LoadOutcome = LoadOutcome.Failed("not used here")

    override suspend fun unload() = Unit
  }

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
    server.start()
    db = LomioDatabase.inMemory(ctx)
    scheduler = RecordingScheduler(ctx)
    vm = ModelsViewModel(newDeps(GgufReader { null }))
  }

  @After
  fun tearDown() {
    db.close()
    server.close()
    Dispatchers.resetMain()
  }

  private fun newDeps(reader: GgufReader) =
    Deps(
      models = ModelRepository(ctx, db, scheduler, reader),
      hfClient = HfClient(OkHttpClient(), server.url("/").toString().removeSuffix("/")),
      recommended = RECOMMENDED,
      text = ctx.resources,
    )

  private fun entry(path: String, size: Long, oid: String) =
    """{"type":"file","path":"$path","size":134,"lfs":{"oid":"$oid","size":$size,"pointerSize":134}}"""

  /** prism-ml/Ternary-Bonsai-2-2B-gguf at its pinned commit: three weights, two projectors. */
  private fun serveBonsaiRepository() {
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
  }

  /** `openRepo` as the screen calls it, then waits for the listing the way the screen does: until the repo has stopped loading. */
  private fun openRepo() {
    vm.browser.openRepo(REPO)
    runBlocking { withTimeout(10_000) { vm.browser.state.first { it.repo == REPO && !it.filesLoading } } }
  }

  private fun projectorFile(name: String, size: Long, sha: String) = HfFile(REPO, name, size, sha, REVISION)

  private fun stored(repo: String = REPO, file: String = Q2) = runBlocking { db.models().findByHf(repo, file) }

  private fun records() = runBlocking { db.models().observeAll().first() }

  @Test
  fun aStarterCardQueuesTheWeightsAndThePinnedProjector() {
    val bonsai = RECOMMENDED.first { it.quant == "Q2_0" }
    assertEquals(REPO, bonsai.repo)
    assertEquals(Q2, bonsai.file)
    assertEquals(PROJ_Q8, bonsai.projector?.file)

    runBlocking { vm.downloadRecommended(bonsai).join() }

    val record = stored(bonsai.repo, bonsai.file)!!
    assertEquals(bonsai.revision, record.hfRevision)
    assertEquals(bonsai.sha256, record.sha256)
    assertEquals(PROJ_Q8, record.mmprojFile)
    assertEquals(bonsai.projector!!.sizeBytes, record.mmprojSize)
    assertEquals(bonsai.projector!!.sha256, record.mmprojSha256)
    assertEquals(bonsai.totalBytes, record.downloadBytes)
    assertEquals(ModelState.QUEUED, record.state)
    assertEquals("Q2_0", record.quant)
    assertEquals(listOf(record.id to record.downloadBytes), scheduler.queued)
  }

  @Test
  fun everyStarterQueuesItsOwnProjectorOrNone() {
    // The repository refuses a download that does not fit the free disk, so the biggest starters stay out.
    val starters = RECOMMENDED.filter { it.totalBytes < 4_000_000_000L }
    assertTrue(starters.any { it.projector != null } && starters.any { it.projector == null })
    starters.forEach { starter ->
      runBlocking { vm.downloadRecommended(starter).join() }
      val record = stored(starter.repo, starter.file)!!
      assertEquals(starter.title, starter.projector?.file, record.mmprojFile)
      assertEquals(starter.title, starter.projector?.sizeBytes, record.mmprojSize)
    }
  }

  @Test
  fun aFilePickedFromTheRepositoryQueuesTheWeightsAndTheQ8Projector() {
    serveBonsaiRepository()
    openRepo()

    // Weights are the only rows: neither projector (`mmproj` sits in the middle of both names).
    val shown = vm.browser.state.value
    assertEquals(listOf(PTQ1, PQ2, Q2), shown.files.map { it.file.path })
    assertTrue(shown.files.none { it.file.isProjector })
    assertTrue(shown.files.all { it.vision })
    assertEquals(PROJ_Q8, shown.projector?.path)

    val q2 = shown.files.single { it.file.quant == "Q2_0" }.file
    runBlocking { vm.download(q2).join() }

    val record = stored()!!
    assertEquals(546_689_504L, record.sizeBytes)
    assertEquals(Q2_SHA, record.sha256)
    assertEquals(PROJ_Q8, record.mmprojFile)
    assertEquals(364_664_352L, record.mmprojSize)
    assertEquals(Q8_SHA, record.mmprojSha256)
    assertEquals(ModelState.QUEUED, record.state)
    assertEquals("Q2_0", record.quant)
    assertEquals(546_689_504L + 364_664_352L, record.downloadBytes)
    assertEquals(listOf(record.id to record.downloadBytes), scheduler.queued)
    // The projectors did not become models of their own, and the row now reads as added.
    assertEquals(1, records().size)
    assertTrue(vm.browser.state.value.files.single { it.file == q2 }.alreadyAdded)
  }

  @Test
  fun theRepositoryRouteAndTheStarterCardQueueTheSamePair() {
    serveBonsaiRepository()
    openRepo()
    runBlocking { vm.download(vm.browser.state.value.files.single { it.file.quant == "Q2_0" }.file).join() }
    val viaRepository = stored()!!
    runBlocking { vm.downloadRecommended(RECOMMENDED.first { it.quant == "Q2_0" }).join() }

    // Same record (the starter reuses it), still one weights file and one projector.
    assertEquals(1, records().size)
    val viaStarter = stored()!!
    assertEquals(viaRepository.id, viaStarter.id)
    assertEquals(viaRepository.mmprojFile, viaStarter.mmprojFile)
    assertEquals(viaRepository.mmprojSize, viaStarter.mmprojSize)
    assertEquals(viaRepository.mmprojSha256, viaStarter.mmprojSha256)
  }

  @Test
  fun aProjectorIsNeverQueuedAsAModel() {
    serveBonsaiRepository()
    openRepo()
    listOf(projectorFile(PROJ_Q8, 364_664_352, Q8_SHA), projectorFile(PROJ_BF16, 671_372_832, "b4")).forEach { projector ->
      runBlocking { vm.download(projector).join() }
    }
    assertTrue(records().isEmpty())
    assertTrue(scheduler.queued.isEmpty())
  }

  @Test
  fun aProjectorFromAnotherRepositoryIsNotAttached() {
    serveBonsaiRepository()
    openRepo()
    val elsewhere = HfFile("other/repo", "other-Q4_0.gguf", 1_000, null)
    runBlocking { vm.download(elsewhere).join() }
    assertNull(stored("other/repo", "other-Q4_0.gguf")!!.mmprojFile)
  }

  @Test
  fun leavingTheRepositoryDropsItsProjector() {
    serveBonsaiRepository()
    openRepo()
    val q2 = vm.browser.state.value.files.single { it.file.quant == "Q2_0" }.file
    assertTrue(vm.browser.back())
    runBlocking { vm.download(q2).join() }
    assertNull(stored()!!.mmprojFile)
  }

  @Test
  fun theQ2LabelStaysFromQueuedThroughReady() {
    serveBonsaiRepository()
    openRepo()
    runBlocking { vm.download(vm.browser.state.value.files.single { it.file.quant == "Q2_0" }.file).join() }
    val queued = stored()!!
    assertEquals("Q2_0", queued.quant)

    // Ready: the download runner applies the GGUF header (llama_ftype 41 = Q2_0) to the record.
    val file = tmp.newFile(Q2)
    val ready = queued.copy(state = ModelState.READY, bytesDone = queued.downloadBytes, filePath = file.absolutePath)
    fun repository(reader: GgufReader) = ModelRepository(ctx, db, scheduler, reader)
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
