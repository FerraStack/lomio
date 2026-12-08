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
import dev.lomio.data.settings.SettingsRepository
import dev.lomio.domain.CrashGuard
import dev.lomio.domain.Fit
import dev.lomio.domain.LoadSettings
import dev.lomio.llama.FlashAttention
import dev.lomio.llama.GgufMetadata
import dev.lomio.llama.KvCacheType
import java.io.File
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** The memory check [ModelManager] makes before a load, with the cache settings the load will use. */
@RunWith(AndroidJUnit4::class)
class ContextCacheManagerTest {
  @get:Rule val tmp = TemporaryFolder()

  private val gib = 1024L * 1024 * 1024
  private lateinit var db: LomioDatabase
  private val engine = FakeEngine()

  // Room for a 16k context with a q8_0 cache, tight with f16.
  private val memory = FakeMemory(available = 4600L * 1024 * 1024, total = 12 * gib)
  private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
  private val prefs = ctx.getSharedPreferences("guard-cache-test", 0)

  @Before
  fun setUp() {
    db = LomioDatabase.inMemory(ctx)
    prefs.edit().clear().commit()
  }

  @After fun tearDown() = db.close()

  private suspend fun model(): ModelEntity {
    val f = tmp.newFile("a.gguf")
    val m =
      ModelEntity(
        id = "a", source = ModelSource.LOCAL, displayName = "a", filePath = f.absolutePath, sizeBytes = 2 * gib,
        state = ModelState.READY, nLayers = 28, nEmbd = 3072, nHead = 24, nHeadKv = 8, createdAt = 1,
      )
    db.models().upsert(m)
    return m
  }

  /** What the header reader answers, and how often it was asked. */
  private var header: () -> GgufMetadata? = { null }
  private var headerReads = 0

  private fun TestScope.manager(): Pair<ModelManager, SettingsRepository> {
    val settings =
      SettingsRepository(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "s.preferences_pb") })
    val models =
      ModelRepository(
        ctx, db, DownloadScheduler(ctx),
        GgufReader {
          headerReads++
          header()
        },
      )
    return ModelManager(engine, models, settings, CrashGuard(prefs), memory) to settings
  }

  @Test
  fun aQ8CacheTurnsATightLoadIntoOneThatFits() = runTest {
    val (mm, settings) = manager()
    val m = model()
    settings.update { it.copy(load = it.load.copy(nCtx = 16_384)) }
    assertTrue(mm.load("a") is LoadOutcome.NeedsConfirmation)
    assertTrue(engine.loads.isEmpty())
    val f16 = mm.fit(m).second

    // The global setting, stored and read back through the real settings store.
    settings.update { it.copy(load = it.load.copy(kvCacheType = KvCacheType.Q8_0.id)) }
    assertEquals(KvCacheType.Q8_0.id, settings.current().load.kvCacheType)
    val q8 = mm.fit(m).second
    assertTrue(q8.kvCacheBytes < f16.kvCacheBytes * 0.55)
    assertTrue(mm.load("a") is LoadOutcome.Loaded)
    assertEquals(KvCacheType.Q8_0, engine.lastLoadParams!!.kvCacheType)
    assertEquals(FlashAttention.AUTO, engine.lastLoadParams!!.flashAttention)
  }

  @Test
  fun flashAttentionOffNeedsMoreAndKeepsF16() = runTest {
    val (mm, _) = manager()
    val m = model()
    val load = LoadSettings(nCtx = 16_384, kvCacheType = "q8_0")
    val on = mm.fit(m, load)
    val off = mm.fit(m, load.copy(flashAttention = "off"))
    assertEquals(Fit.FITS, on.first)
    assertEquals(0L, on.second.attentionBytes)
    assertEquals(16_384L * 512 * 98, off.second.attentionBytes)
    assertTrue(off.second.kvCacheBytes > on.second.kvCacheBytes)
    assertEquals(Fit.WONT_FIT, off.first)
  }

  @Test
  fun withFlashAttentionOffTheVocabularyIsReadFromTheHeader() = runTest {
    val (mm, _) = manager()
    val m = model()
    val off = LoadSettings(nCtx = 16_384, flashAttention = "off")
    header = {
      GgufMetadata(
        architecture = "llama", name = null, sizeLabel = null, fileType = null, nCtxTrain = null, nLayer = 28,
        nEmbd = 3072, nHead = 24, nHeadKv = 8, keyLength = null, valueLength = null, chatTemplate = null,
        nTensors = 0, nParams = 0, nVocab = 128_256,
      )
    }
    mm.fit(m, LoadSettings(nCtx = 16_384))
    assertEquals("auto needs no header", 0, headerReads)
    assertEquals(16_384L * 512 * 2 + (805_306_368L - 262_668_288L), mm.fit(m, off).second.attentionBytes)
    mm.fit(m, off)
    assertEquals("the last answer is kept", 1, headerReads)
  }

  @Test
  fun anUnreadableHeaderCountsTheWholeScoreMatrix() = runTest {
    val (mm, _) = manager()
    val m = model()
    header = { throw java.io.IOException("gone") }
    assertEquals(16_384L * 512 * 98, mm.fit(m, LoadSettings(nCtx = 16_384, flashAttention = "off")).second.attentionBytes)
    assertEquals(1, headerReads)
  }

  @Test
  fun reloadingWithASettingThatNoLongerFitsAsksFirstAndKeepsTheLoadedModel() = runTest {
    val (mm, settings) = manager()
    model()
    settings.update { it.copy(load = it.load.copy(nCtx = 16_384, kvCacheType = "q8_0")) }
    assertTrue(mm.load("a") is LoadOutcome.Loaded)
    memory.available = 1000L * 1024 * 1024 // what is left next to the loaded model

    settings.update { it.copy(load = it.load.copy(flashAttention = "off")) }
    assertTrue(mm.load("a") is LoadOutcome.NeedsConfirmation)
    assertEquals(1, engine.loads.size)
    assertEquals("a", mm.activeModelId.value)
    assertNull(mm.activeLoadSettings!!.flashAttention)

    // A choice that fits in the memory the loaded model gives back reloads without asking.
    settings.update { it.copy(load = it.load.copy(flashAttention = "on")) }
    assertTrue(mm.load("a") is LoadOutcome.Loaded)
    assertEquals(FlashAttention.ON, engine.lastLoadParams!!.flashAttention)
    assertEquals("on", mm.activeLoadSettings!!.flashAttention)
  }

  @Test
  fun withGpuOnTheCacheIsPlannedAsF16() = runTest {
    val (mm, settings) = manager()
    val m = model()
    settings.update { it.copy(load = it.load.copy(nCtx = 16_384, kvCacheType = "q8_0")) }
    val cpu = mm.fit(m)
    settings.update { it.copy(gpuEnabled = true) }
    val gpu = mm.fit(m)
    assertEquals(Fit.FITS, cpu.first)
    assertEquals(Fit.TIGHT, gpu.first)
    assertEquals(28L * 16_384 * 4096, gpu.second.kvCacheBytes)
  }
}
