package dev.lomio.engine

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.data.GgufReader
import dev.lomio.data.ModelRepository
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.ModelEntity
import dev.lomio.data.db.ModelSource
import dev.lomio.data.db.ModelState
import dev.lomio.data.download.DownloadScheduler
import dev.lomio.domain.CrashGuard
import dev.lomio.llama.EngineState
import dev.lomio.llama.FlashAttention
import dev.lomio.llama.KvCacheType
import dev.lomio.llama.GgufBuilder
import dev.lomio.llama.GgufProblem
import dev.lomio.llama.InvalidModelFileException
import dev.lomio.llama.LlamaEngine
import dev.lomio.llama.LoadParams
import dev.lomio.llama.NativeModelApi
import java.io.File
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** A native loader that only counts: which paths it was asked to open, which handles are alive. */
private class CountingNative : NativeModelApi {
  val opened = mutableListOf<String>()
  val live = mutableSetOf<Long>()
  val freed = mutableListOf<Long>()
  private var next = 1L
  var beforeLoad: () -> Unit = {}
  var afterLoad: () -> Unit = {}
  var initialized = 0
  var lastParams: LoadParams? = null
  /** What the native side reports for the loaded model (see NativeBridge.nativeModelInfo). */
  var info: LongArray = LongArray(11)

  override fun ensureInitialized(nativeLibDir: String) {
    initialized++
    beforeLoad()
  }

  override fun load(path: String, params: LoadParams): Long {
    lastParams = params
    opened += path
    params.mmprojPath?.let { opened += it }
    val h = next++
    live += h
    afterLoad()
    return h
  }

  override fun modelInfo(handle: Long, longs: LongArray, strings: Array<ByteArray?>) {
    info.copyInto(longs)
    strings[0] = "fake".toByteArray()
  }

  override fun free(handle: Long) {
    check(live.remove(handle)) { "freed $handle twice or never loaded" }
    freed += handle
  }
}

/**
 * What the real [LlamaEngine] does around the native loader (checking every file llama.cpp will
 * open, releasing the old model when a new one is refused), with the loader replaced by a counter
 * and the real [ModelManager] on top, so the engine, the manager's active id and the native handles
 * can be compared.
 */
@RunWith(AndroidJUnit4::class)
class LlamaEngineLoadTest {
  @get:Rule val tmp = TemporaryFolder()

  private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
  private lateinit var db: LomioDatabase
  private val native = CountingNative()
  private val engine = LlamaEngine("/native-not-used", native = native)

  @Before
  fun setUp() {
    db = LomioDatabase.inMemory(ctx)
  }

  @After fun tearDown() = db.close()

  private fun write(name: String, bytes: ByteArray) = File(tmp.root, name).apply { writeBytes(bytes) }

  private suspend fun register(id: String, file: File): ModelEntity {
    val m =
      ModelEntity(
        id = id, source = ModelSource.LOCAL, displayName = id, filePath = file.absolutePath, sizeBytes = file.length(),
        state = ModelState.READY, createdAt = 1,
      )
    db.models().upsert(m)
    return m
  }

  private fun TestScope.manager(messages: EngineText = EngineText()): ModelManager {
    val settings =
      dev.lomio.data.settings.SettingsRepository(
        PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "s.preferences_pb") }
      )
    val models = ModelRepository(ctx, db, DownloadScheduler(ctx), GgufReader { null })
    val prefs = ctx.getSharedPreferences("guard-load-test", 0).also { it.edit().clear().commit() }
    return ModelManager(engine, models, settings, CrashGuard(prefs), FakeMemory(available = 64L shl 30, total = 64L shl 30), messages)
  }

  private suspend fun assertRefused(problem: GgufProblem, path: File, params: LoadParams = LoadParams()) {
    try {
      engine.load(path.absolutePath, params)
      fail("loaded ${path.name}")
    } catch (e: InvalidModelFileException) {
      assertEquals(problem, e.problem)
    }
  }

  // --- flash attention and the context cache type ---

  @Test
  fun theEngineNeverAsksForAQuantizedCacheWithFlashAttentionOff() = runTest {
    val good = write("good.gguf", GgufBuilder.file())
    for (fa in FlashAttention.entries) {
      for (kv in KvCacheType.entries) {
        engine.load(good.absolutePath, LoadParams(flashAttention = fa, kvCacheType = kv))
        assertEquals("$fa $kv", fa, native.lastParams!!.flashAttention)
        val expected = if (fa == FlashAttention.OFF) KvCacheType.F16 else kv
        assertEquals("$fa $kv", expected, native.lastParams!!.kvCacheType)
      }
    }
  }

  @Test
  fun theModelInfoSaysWhatTheContextWasCreatedWith() = runTest {
    val good = write("good.gguf", GgufBuilder.file())
    native.info = longArrayOf(1, 2, 3, 4, 5, 0, 0, FlashAttention.ON.ordinal.toLong(), KvCacheType.Q8_0.ordinal.toLong(), 700, 900)
    val info = engine.load(good.absolutePath, LoadParams())
    assertEquals(FlashAttention.ON, info.flashAttention)
    assertEquals(KvCacheType.Q8_0, info.kvCacheType)
    assertEquals(700L, info.kvCacheBytes)
    assertEquals(900L, info.computeBytes)
  }

  // --- a refused second model must not strand the first ---

  @Test
  fun loadingACorruptModelAfterAValidOneLeavesNothingLoadedAndNothingStranded() = runTest {
    val mm = manager()
    register("good", write("good.gguf", GgufBuilder.file()))
    register("bad", write("bad.gguf", GgufBuilder.file().copyOf(10)))

    assertTrue(mm.load("good") is LoadOutcome.Loaded)
    assertEquals("good", mm.activeModelId.value)
    assertEquals(setOf(1L), native.live)

    val outcome = mm.load("bad")
    assertTrue(outcome is LoadOutcome.Failed)
    // The three views agree: no active model, an engine that says why, and no native handle left to leak.
    assertNull(mm.activeModelId.value)
    val state = engine.state.value
    assertTrue("state was $state", state is EngineState.Failed && state.message == GgufProblem.TOO_SMALL.message)
    assertEquals("the first model's handle was released", emptySet<Long>(), native.live)
    assertEquals(listOf(1L), native.freed)
    assertEquals("native code never saw the corrupt file", 1, native.opened.size)

    // And the engine still works: the valid model loads again.
    assertTrue(mm.load("good") is LoadOutcome.Loaded)
    assertEquals(setOf(2L), native.live)
  }

  @Test
  fun aRefusedHeaderReachesTheUserThroughTheAppsOwnWords() = runTest {
    val mm = manager(EngineText(invalidModel = { problem, projector -> "translated ${problem.name} projector=$projector" }))
    register("bad", write("bad.gguf", GgufBuilder.file().copyOf(10)))
    val outcome = mm.load("bad")
    assertEquals("translated TOO_SMALL projector=false", (outcome as LoadOutcome.Failed).message)
    // The chat screen's banner reads the engine state, so the problem travels with it.
    assertEquals(GgufProblem.TOO_SMALL, (engine.state.value as EngineState.Failed).problem)
    assertFalse((engine.state.value as EngineState.Failed).projector)
  }

  @Test
  fun aRefusedProjectorIsReportedAsTheImageFileToTheManagerAndTheChat() = runTest {
    val mm = manager(EngineText(invalidModel = { problem, projector -> "translated ${problem.name} projector=$projector" }))
    val m = register("vision", write("v.gguf", GgufBuilder.file()))
    db.models().upsert(m.copy(mmprojPath = write("proj.gguf", GgufBuilder.withU32("clip.has_vision_encoder")).absolutePath))
    val outcome = mm.load("vision")
    assertEquals("translated WRONG_VALUE_TYPE projector=true", (outcome as LoadOutcome.Failed).message)
    assertTrue((engine.state.value as EngineState.Failed).projector)
  }

  // --- every file llama.cpp will open is checked ---

  @Test
  fun aCorruptLaterPartOfASplitModelIsRefusedBeforeNativeCodeOpensAnything() = runTest {
    val first = write(GgufBuilder.partName("m", 1, 3), GgufBuilder.file(3, 0))
    write(GgufBuilder.partName("m", 2, 3), GgufBuilder.file(3, 1))
    write(GgufBuilder.partName("m", 3, 3), GgufBuilder.file(3, 2).copyOf(70)) // cut short inside its last key/value
    assertRefused(GgufProblem.TRUNCATED, first)
    assertEquals(emptyList<String>(), native.opened)
    assertEquals(emptySet<Long>(), native.live)
  }

  @Test
  fun aMissingPartAPartOfAnotherModelAndAWronglyNamedFirstPartAreRefused() = runTest {
    val first = write(GgufBuilder.partName("m", 1, 2), GgufBuilder.file(2, 0))
    assertRefused(GgufProblem.UNREADABLE, first) // part 2 is not there
    write(GgufBuilder.partName("m", 2, 2), GgufBuilder.file(3, 1)) // claims to belong to 3 parts
    assertRefused(GgufProblem.BAD_SPLIT, first)
    val misnamed = write("model.gguf", GgufBuilder.file(2, 0)) // llama.cpp could not find part 2 by name
    assertRefused(GgufProblem.BAD_SPLIT, misnamed)
    assertEquals(emptyList<String>(), native.opened)
  }

  @Test
  fun aCompleteSplitModelAndItsProjectorLoad() = runTest {
    val first = write(GgufBuilder.partName("m", 1, 2), GgufBuilder.file(2, 0))
    write(GgufBuilder.partName("m", 2, 2), GgufBuilder.file(2, 1))
    val proj = write("proj.gguf", GgufBuilder.file())
    engine.load(first.absolutePath, LoadParams(mmprojPath = proj.absolutePath))
    assertEquals(listOf(first.absolutePath, proj.absolutePath), native.opened)
    assertTrue(engine.state.value is EngineState.Loaded)
  }

  @Test
  fun aCorruptProjectorIsRefusedBeforeNativeCodeOpensTheModel() = runTest {
    val good = write("good.gguf", GgufBuilder.file())
    val proj = write("proj.gguf", GgufBuilder.file().copyOf(12))
    assertRefused(GgufProblem.TOO_SMALL, good, LoadParams(mmprojPath = proj.absolutePath))
    assertEquals(emptyList<String>(), native.opened)
  }

  @Test
  fun aProjectorOrSplitPartWithAWrongValueTypeIsRefusedBeforeNativeCode() = runTest {
    val good = write("good.gguf", GgufBuilder.file())
    val proj = write("proj.gguf", GgufBuilder.withU32("clip.has_vision_encoder"))
    assertRefused(GgufProblem.WRONG_VALUE_TYPE, good, LoadParams(mmprojPath = proj.absolutePath))
    val first = write(GgufBuilder.partName("m", 1, 2), GgufBuilder.file(2, 0))
    write(GgufBuilder.partName("m", 2, 2), GgufBuilder.withU32("split.no"))
    assertRefused(GgufProblem.WRONG_VALUE_TYPE, first)
    assertEquals(emptyList<String>(), native.opened)
    val state = engine.state.value
    assertTrue("state was $state", state is EngineState.Failed && state.message == GgufProblem.WRONG_VALUE_TYPE.message)
  }

  // --- a projector the model was set up with must be there ---

  @Test
  fun aMissingRegisteredProjectorIsAnErrorNotATextOnlyLoad() = runTest {
    val mm = manager()
    val m = register("vision", write("v.gguf", GgufBuilder.file()))
    db.models().upsert(m.copy(mmprojPath = File(tmp.root, "gone.gguf").absolutePath))
    val outcome = mm.load("vision")
    assertTrue("outcome was $outcome", outcome is LoadOutcome.Failed && outcome.message.contains("vision) file is missing"))
    assertNull(mm.activeModelId.value)
    assertEquals(emptyList<String>(), native.opened)
  }

  @Test
  fun aProjectorThatVanishesAfterTheManagersCheckIsReportedAsMissing() = runTest {
    val mm = manager()
    val m = register("vision", write("v.gguf", GgufBuilder.file()))
    val proj = write("proj.gguf", GgufBuilder.file())
    db.models().upsert(m.copy(mmprojPath = proj.absolutePath))
    native.beforeLoad = { check(proj.delete()) }
    val outcome = mm.load("vision")
    assertTrue("outcome was $outcome", outcome is LoadOutcome.Failed && outcome.message.contains("vision) file is missing"))
    assertEquals(emptyList<String>(), native.opened)
    assertEquals(emptySet<Long>(), native.live)
  }

  // --- the files checked are the files used ---

  @Test
  fun aNativeFailureAfterAFileVanishedIsReportedAsAChangedFile() = runTest {
    val model = write("m.gguf", GgufBuilder.file())
    val proj = write("proj.gguf", GgufBuilder.file())
    // Native code opens the projector by name, finds nothing and throws its own error.
    native.afterLoad = {
      check(proj.delete())
      error("failed to load the vision projector")
    }
    assertRefused(GgufProblem.CHANGED, model, LoadParams(mmprojPath = proj.absolutePath))
    assertTrue(engine.state.value is EngineState.Failed)
  }

  @Test
  fun aNativeFailureWithUnchangedFilesKeepsItsOwnError() = runTest {
    val model = write("m.gguf", GgufBuilder.file())
    native.afterLoad = { error("out of memory") }
    try {
      engine.load(model.absolutePath, LoadParams())
      fail("loaded")
    } catch (e: IllegalStateException) {
      assertEquals("out of memory", e.message)
    }
  }

  @Test
  fun aFileReplacedAfterTheCheckButBeforeNativeCodeOpensItIsRefused() = runTest {
    val model = write("m.gguf", GgufBuilder.file())
    native.beforeLoad = {
      // A download moving a new file into place: same name, a different (here corrupt) file.
      val other = File(tmp.root, "m.gguf.part").apply { writeBytes(ByteArray(64) { 7 }) }
      check(other.renameTo(model))
    }
    assertRefused(GgufProblem.CHANGED, model)
    assertEquals("native code never opened the replacement", emptyList<String>(), native.opened)
    assertEquals(emptySet<Long>(), native.live)
    assertTrue(engine.state.value is EngineState.Failed)
  }

  @Test
  fun aFileReplacedWhileNativeCodeLoadsIsRefusedAndItsHandleReleased() = runTest {
    val model = write("m.gguf", GgufBuilder.file())
    native.afterLoad = {
      val other = File(tmp.root, "m.gguf.part").apply { writeBytes(GgufBuilder.file()) }
      check(other.renameTo(model))
    }
    assertRefused(GgufProblem.CHANGED, model)
    assertEquals(emptySet<Long>(), native.live)
    assertEquals(listOf(1L), native.freed)
    assertTrue(engine.state.value is EngineState.Failed)
  }

  @Test
  fun aLaterPartReplacedAfterTheCheckIsRefusedToo() = runTest {
    val first = write(GgufBuilder.partName("m", 1, 2), GgufBuilder.file(2, 0))
    val second = write(GgufBuilder.partName("m", 2, 2), GgufBuilder.file(2, 1))
    native.beforeLoad = {
      val other = File(tmp.root, "x.part").apply { writeBytes(ByteArray(80) { 9 }) }
      check(other.renameTo(second))
    }
    assertRefused(GgufProblem.CHANGED, first)
    assertEquals(emptyList<String>(), native.opened)
  }

  @Test
  fun anUnchangedModelLoadsWithTheFilesThatWereChecked() = runTest {
    val model = write("m.gguf", GgufBuilder.file())
    engine.load(model.absolutePath, LoadParams())
    assertEquals(listOf(model.absolutePath), native.opened)
    assertEquals(setOf(1L), native.live)
  }
}
