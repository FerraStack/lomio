package dev.lomio.data

import android.content.Context
import android.content.res.Resources
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.R
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.ModelState
import dev.lomio.data.download.DownloadDeps
import dev.lomio.data.download.DownloadGate
import dev.lomio.data.download.DownloadOutcome
import dev.lomio.data.download.DownloadRunner
import dev.lomio.data.download.ResumableDownloader
import dev.lomio.data.hf.HfClient
import dev.lomio.data.hf.HfFile
import dev.lomio.data.settings.SettingsRepository
import dev.lomio.llama.GgufBuilder
import dev.lomio.llama.GgufProblem
import dev.lomio.ui.components.Format
import dev.lomio.ui.models.RecordingScheduler
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * One real download attempt (the runner, the downloader, the repository and an in-memory database)
 * against a local server standing in for the Hub: what ends up READY, what ends up an error with a
 * reason, and that a refusal leaves no retry behind and no partial file.
 */
@RunWith(AndroidJUnit4::class)
class DownloadRunnerTest {
  @get:Rule val tmp = TemporaryFolder()

  private val ctx: Context = ApplicationProvider.getApplicationContext()
  private val server = MockWebServer()
  private lateinit var db: LomioDatabase
  private lateinit var models: ModelRepository
  private val served = mutableMapOf<String, ByteArray>()
  private val paths = CopyOnWriteArrayList<String>()
  private val rev = "0123456789abcdef0123456789abcdef01234567"

  @Before
  fun setUp() {
    db = LomioDatabase.inMemory(ctx)
    models = ModelRepository(ctx, db, RecordingScheduler(ctx), GgufReader { null })
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
          val path = request.url.encodedPath
          paths += path
          val body = served[path] ?: return MockResponse.Builder().code(404).build()
          return MockResponse.Builder().body(Buffer().write(body)).build()
        }
      }
    server.start()
  }

  @After
  fun tearDown() {
    server.close()
    db.close()
    models.modelsDir.deleteRecursively()
  }

  private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

  private fun TestScope.deps(): DownloadDeps {
    val http = OkHttpClient()
    val settingsRepo = SettingsRepository(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "s.preferences_pb") })
    return object : DownloadDeps {
      override val db = this@DownloadRunnerTest.db
      override val models = this@DownloadRunnerTest.models
      override val hfClient = HfClient(http, server.url("/").toString().removeSuffix("/"))
      override val settings = settingsRepo
      override val downloader = ResumableDownloader(http, maxRetries = 2, retryDelayMs = 0)
      override val downloadGate = DownloadGate()
      override val text: Resources = ctx.resources
    }
  }

  /** Serves [bytes] as `o/r/<name>` and returns its listing entry (size and hash taken from the bytes). */
  private fun serve(name: String, bytes: ByteArray, listedSize: Long = bytes.size.toLong()): HfFile {
    served["/o/r/resolve/$rev/$name"] = bytes
    return HfFile("o/r", name, listedSize, sha(bytes), rev)
  }

  private fun fileRequests() = paths.filter { it.contains("/resolve/") }

  private suspend fun runDownload(deps: DownloadDeps, file: HfFile, mmproj: HfFile? = null): Pair<DownloadOutcome, dev.lomio.data.db.ModelEntity> {
    val id = models.download(file, mmproj).id
    val outcome = DownloadRunner(deps).run(id, attempt = 0) { _, _, _ -> }
    return outcome to db.models().get(id)!!
  }

  private fun leftovers() = models.modelsDir.walkTopDown().filter { it.isFile }.map { it.name }.toList()

  @Test
  fun aSoundModelDownloadsAndBecomesReady() = runTest {
    val file = serve("good.gguf", GgufBuilder.file())
    val (outcome, m) = runDownload(deps(), file)
    assertEquals(DownloadOutcome.DONE, outcome)
    assertEquals(ModelState.READY, m.state)
    assertTrue(File(m.filePath!!).exists())
    assertEquals(listOf("good.gguf"), leftovers())
  }

  @Test
  fun aCorruptHeaderIsRefusedWithItsReasonRemovedAndNotRetried() = runTest {
    val file = serve("bad.gguf", GgufBuilder.file().copyOf(12))
    val (outcome, m) = runDownload(deps(), file)
    assertEquals("refused for good: no retry is scheduled", DownloadOutcome.FAILED, outcome)
    assertEquals(ModelState.ERROR, m.state)
    assertEquals(GgufProblem.TOO_SMALL.message, m.errorMessage)
    assertEquals(emptyList<String>(), leftovers())
    assertEquals("downloaded once, not retried", 1, fileRequests().size)
  }

  @Test
  fun aTruncatedTensorIsNeverMarkedReady() = runTest {
    val file = serve("cut.gguf", GgufBuilder.withShortTensor())
    val (outcome, m) = runDownload(deps(), file)
    assertEquals(DownloadOutcome.FAILED, outcome)
    assertEquals(ModelState.ERROR, m.state)
    assertEquals(GgufProblem.TRUNCATED.message, m.errorMessage)
    assertEquals(emptyList<String>(), leftovers())
  }

  @Test
  fun metadataThatWouldNeedTooMuchNativeMemoryIsRefusedWithoutTheReaderEverRunning() = runTest {
    // The metadata reader stands for the native one: it must never be asked about an over-budget file.
    val readerCalls = java.util.concurrent.atomic.AtomicInteger()
    models = ModelRepository(ctx, db, RecordingScheduler(ctx), GgufReader { readerCalls.incrementAndGet(); null })
    val file = serve("many.gguf", GgufBuilder.withEmptyStrings(3_000_000))
    val (outcome, m) = runDownload(deps(), file)
    assertEquals(DownloadOutcome.FAILED, outcome)
    assertEquals(ModelState.ERROR, m.state)
    assertEquals(GgufProblem.METADATA_TOO_LARGE.message, m.errorMessage)
    assertEquals("the native reader never saw it", 0, readerCalls.get())
    assertEquals(emptyList<String>(), leftovers())
  }

  @Test
  fun aProjectorWithACorruptHeaderRefusesTheWholeDownload() = runTest {
    val weights = serve("w.gguf", GgufBuilder.file())
    val proj = serve("mmproj-F16.gguf", GgufBuilder.file().copyOf(16))
    val (outcome, m) = runDownload(deps(), weights, proj)
    assertEquals(DownloadOutcome.FAILED, outcome)
    assertEquals(ModelState.ERROR, m.state)
    assertEquals(ctx.getString(R.string.gguf_projector, GgufProblem.TOO_SMALL.message), m.errorMessage)
    assertFalse(File(m.mmprojPath!!).exists())
  }

  @Test
  fun aProjectorWithAWrongValueTypeIsRefusedAtDownloadNotAtLoad() = runTest {
    // Sound as a GGUF, but a flag the projector loader reads as a bool is stored as a number.
    val weights = serve("w.gguf", GgufBuilder.file())
    val proj = serve("mmproj-F16.gguf", GgufBuilder.withU32("clip.has_vision_encoder"))
    val (outcome, m) = runDownload(deps(), weights, proj)
    assertEquals(DownloadOutcome.FAILED, outcome)
    assertEquals(ModelState.ERROR, m.state)
    assertEquals(
      "The model's image (vision) file can't be used. A setting in the file's header has the wrong value type.",
      m.errorMessage,
    )
    assertFalse(File(m.mmprojPath!!).exists())
    assertTrue("the sound weights are kept for the retry", File(m.filePath!!).exists())
    assertEquals("not retried", 2, fileRequests().size)
  }

  @Test
  fun theProjectorRulesAreNotAppliedToTheWeights() = runTest {
    val weights = serve("w.gguf", GgufBuilder.withU32("clip.has_vision_encoder"))
    val proj = serve("mmproj-F16.gguf", GgufBuilder.file())
    val (outcome, m) = runDownload(deps(), weights, proj)
    assertEquals(DownloadOutcome.DONE, outcome)
    assertEquals(ModelState.READY, m.state)
  }

  @Test @Config(qualifiers = "uk")
  fun aRefusedHeaderIsExplainedInTheAppsLanguage() = runTest {
    val (_, m) = runDownload(deps(), serve("bad.gguf", GgufBuilder.file().copyOf(12)))
    assertEquals(ctx.getString(R.string.gguf_too_small), m.errorMessage)
    assertNotEquals(GgufProblem.TOO_SMALL.message, m.errorMessage)
  }

  @Test @Config(qualifiers = "ru")
  fun aRefusedProjectorIsNamedAsTheImageFileInRussian() = runTest {
    val proj = serve("mmproj-F16.gguf", GgufBuilder.withU32("clip.has_vision_encoder"))
    val (_, m) = runDownload(deps(), serve("w.gguf", GgufBuilder.file()), proj)
    assertEquals(ctx.getString(R.string.gguf_projector, ctx.getString(R.string.gguf_wrong_value_type)), m.errorMessage)
    assertTrue(m.errorMessage!!, m.errorMessage!!.startsWith("Файл модели для работы с изображениями"))
  }

  // --- network failures are said in the app's language ---

  @Test @Config(qualifiers = "uk")
  fun aServerErrorWaitsAndThenFailsWithTheReasonInUkrainian() = runTest {
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest) = MockResponse.Builder().code(503).build()
      }
    val d = deps()
    val id = models.download(HfFile("o/r", "w.gguf", 100, null, rev)).id
    assertEquals(DownloadOutcome.RETRY, DownloadRunner(d).run(id, attempt = 0) { _, _, _ -> })
    assertEquals("Чекаємо на мережу… (Сервер відповів кодом HTTP 503)", db.models().get(id)!!.errorMessage)
    assertEquals(DownloadOutcome.FAILED, DownloadRunner(d).run(id, attempt = DownloadRunner.MAX_ATTEMPTS) { _, _, _ -> })
    assertEquals("Сервер відповів кодом HTTP 503", db.models().get(id)!!.errorMessage)
  }

  // --- sizes: the overrun guard needs the true one ---

  @Test
  fun aFileListedWithoutASizeIsRefusedBeforeAnyRequestAndLeavesNoPartFiles() = runTest {
    val body = GgufBuilder.file()
    val d = deps() // one DataStore per file: the dependencies are made once
    for (size in listOf(0L, -1L)) {
      val file = serve("nosize.gguf", body, listedSize = size)
      val before = paths.size
      val (outcome, m) = runDownload(d, file.copy(sha256 = null))
      assertEquals("size $size", DownloadOutcome.FAILED, outcome)
      assertEquals(ModelState.ERROR, m.state)
      assertTrue(m.errorMessage!!.contains("nosize.gguf"))
      assertEquals("no request was made for it", before, paths.size)
      assertEquals(emptyList<String>(), leftovers()) // no .part, no .part.etag, no file
      models.delete(m.id)
    }
  }

  @Test
  fun anUnpinnedRowWithoutASizeNeverTouchesTheNetwork() = runTest {
    val body = GgufBuilder.file()
    val d = deps()
    for (revision in listOf(null, "main")) {
      val file = serve("nosize.gguf", body, listedSize = 0).copy(revision = revision, sha256 = null)
      val (outcome, m) = runDownload(d, file)
      assertEquals("revision $revision", DownloadOutcome.FAILED, outcome)
      assertEquals(ModelState.ERROR, m.state)
      assertTrue(m.errorMessage!!.contains("nosize.gguf"))
      assertEquals("not even the commit was looked up", emptyList<String>(), paths.toList())
      models.delete(m.id)
    }
  }

  @Test
  fun anUnpinnedRowWithASizeIsPinnedAndDownloaded() = runTest {
    served["/api/models/o/r/revision/main"] = """{"sha":"$rev"}""".toByteArray()
    val file = serve("good.gguf", GgufBuilder.file()).copy(revision = null)
    val (outcome, m) = runDownload(deps(), file)
    assertEquals(DownloadOutcome.DONE, outcome)
    assertEquals(rev, m.hfRevision)
    assertEquals("/api/models/o/r/revision/main", paths.first())
  }

  @Test
  fun aSizeThatTheServerOverrunsIsRefusedOnceWithNoRetryAndNoPartFiles() = runTest {
    val body = GgufBuilder.file() + ByteArray(4096) // the server sends more than the listing announced
    val listed = serve("big.gguf", body, listedSize = GgufBuilder.file().size.toLong())
    val (outcome, m) = runDownload(deps(), listed.copy(sha256 = null))
    assertEquals(DownloadOutcome.FAILED, outcome)
    assertEquals(ModelState.ERROR, m.state)
    assertEquals(1, fileRequests().size)
    assertEquals(emptyList<String>(), leftovers())
    // Said in sizes a person reads, not in byte counts.
    assertEquals(ctx.getString(R.string.dl_size_over, Format.bytes(listed.sizeBytes)), m.errorMessage)
    assertFalse(m.errorMessage!!, m.errorMessage!!.contains("bytes"))
  }

  @Test
  fun aListingToDownloadPathNeverGivesTheDownloaderAnUnknownSize() = runTest {
    // The Hub's own tree reply: one file with no size, one with a real one. Only the second is offered.
    served["/api/models/o/r/revision/main"] = """{"sha":"$rev"}""".toByteArray()
    val good = GgufBuilder.file()
    served["/api/models/o/r/tree/$rev"] =
      """[{"type":"file","path":"nosize.gguf"},{"type":"file","path":"ok.gguf","size":${good.size},"lfs":{"oid":"${sha(good)}","size":${good.size}}}]""".toByteArray()
    served["/o/r/resolve/$rev/ok.gguf"] = good
    val d = deps()
    val listed = d.hfClient.ggufFiles("o/r")
    assertEquals(listOf("ok.gguf"), listed.map { it.path })
    val (outcome, m) = runDownload(d, listed.single())
    assertEquals(DownloadOutcome.DONE, outcome)
    assertNotNull(m.filePath)
  }
}
