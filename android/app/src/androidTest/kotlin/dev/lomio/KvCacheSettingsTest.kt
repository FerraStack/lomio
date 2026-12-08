package dev.lomio

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lomio.domain.ContextConfig
import dev.lomio.domain.MemoryFit
import dev.lomio.domain.ModelShape
import dev.lomio.llama.ChatMessage
import dev.lomio.llama.FlashAttention
import dev.lomio.llama.GenerationEvent
import dev.lomio.llama.GenerationStats
import dev.lomio.llama.KvCacheType
import dev.lomio.llama.LlamaEngine
import dev.lomio.llama.LoadParams
import dev.lomio.llama.SamplingParams
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Flash attention and the context cache type on the real llama.cpp: every supported combination
 * loads and generates, the cache llama.cpp allocates is exactly what [MemoryFit] estimates, what
 * it refuses is never asked for, and a saved prompt cache isn't restored into another layout.
 *
 * SmolVLM-256M's text model (head size 64) can have a q8_0 cache; stories15M (head size 48) can't.
 */
@RunWith(AndroidJUnit4::class)
class KvCacheSettingsTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val app
    get() = instrumentation.targetContext.applicationContext as LomioApp

  private fun copyFromShell(src: String, dest: File) {
    dest.parentFile!!.mkdirs()
    ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cat $src")).use { input ->
      FileOutputStream(dest).use { input.copyTo(it) }
    }
  }

  /** Library records this test added: removed again (with their files) after each test. */
  private val added = mutableListOf<String>()

  @Before
  fun setUp() = runBlocking { app.container.modelManager.unload() }

  @After
  fun tearDown() = runBlocking {
    (app.container.engine as LlamaEngine).unload()
    added.forEach { app.container.models.delete(it) }
  }

  private suspend fun register(src: String, name: String): Pair<File, ModelShape> {
    val dest = File(app.filesDir, "models/local/$name.gguf")
    copyFromShell(src, dest)
    assertTrue("model was not pushed", dest.length() > 1_000_000)
    val model = app.container.models.registerLocalFile(dest, displayName = name)
    added += model.id
    // As the memory check sees it, with the vocabulary size read from the real header.
    return dest to app.container.models.shapeFor(model, ContextConfig(flashAttention = FlashAttention.OFF))
  }

  private fun params(flash: FlashAttention, kv: KvCacheType, nCtx: Int = CTX) =
    LoadParams(nCtx = nCtx, nThreads = 2, nBatch = 512, flashAttention = flash, kvCacheType = kv)

  private suspend fun generate(engine: LlamaEngine, prompt: String, key: String? = null): GenerationStats {
    var done: GenerationEvent.Done? = null
    withTimeout(600_000) {
      engine.chat(listOf(ChatMessage("user", prompt)), SamplingParams(maxTokens = 4, seed = 7, temperature = 0f), cacheKey = key)
        .collect { if (it is GenerationEvent.Done) done = it }
    }
    return done!!.stats
  }

  @Test
  fun everySupportedCombinationLoadsAndAllocatesWhatTheEstimateSays() = runBlocking {
    val engine = app.container.engine as LlamaEngine
    val (file, shape) = register(VisionChatTest.MODEL_ON_DEVICE, "e2e-ctx")
    assertEquals(true, MemoryFit.supportsQuantizedKv(shape))
    assertTrue("no vocabulary size in the header: ${shape.nVocab}", (shape.nVocab ?: 0) > 1000)
    val supported =
      FlashAttention.entries.flatMap { f -> KvCacheType.entries.map { f to it } } -
        (FlashAttention.OFF to KvCacheType.Q8_0)
    for ((flash, kv) in supported) {
      val info = engine.load(file.absolutePath, params(flash, kv))
      val estimate = MemoryFit.kvCacheBytes(shape, CTX, kv)
      Log.i(TAG, "RESULT $flash $kv: llama.cpp cache=${info.kvCacheBytes} estimate=$estimate compute=${info.computeBytes}")
      assertEquals("$flash $kv", flash, info.flashAttention)
      assertEquals("$flash $kv", kv, info.kvCacheType)
      assertEquals("$flash $kv: cache bytes", estimate, info.kvCacheBytes)
      assertTrue("$flash $kv: nothing generated", generate(engine, "Name one colour.").generatedTokens > 0)
    }
    // Flash attention off: the compute buffers grow by what the estimate adds, both while the score
    // matrix still fits in the space of the output logits and once it has outgrown it.
    for (nCtx in listOf(CTX, 4 * CTX)) {
      val auto = engine.load(file.absolutePath, params(FlashAttention.AUTO, KvCacheType.F16, nCtx))
      val off = engine.load(file.absolutePath, params(FlashAttention.OFF, KvCacheType.F16, nCtx))
      val grew = off.computeBytes - auto.computeBytes
      val planned = MemoryFit.attentionBytes(shape, nCtx, ContextConfig(flashAttention = FlashAttention.OFF))
      Log.i(
        TAG,
        "RESULT flash off n_ctx=$nCtx vocab=${shape.nVocab}: compute ${auto.computeBytes} -> ${off.computeBytes}, " +
          "grew $grew, estimate adds $planned",
      )
      assertTrue("n_ctx=$nCtx: compute grew by $grew, estimate adds $planned", abs(grew - planned) <= 16L shl 20)
      assertTrue("nothing generated", generate(engine, "Name one colour.").generatedTokens > 0)
    }

    // What llama.cpp refuses is never asked for.
    val refused = engine.load(file.absolutePath, params(FlashAttention.OFF, KvCacheType.Q8_0))
    assertEquals(KvCacheType.F16, refused.kvCacheType)
    assertEquals(FlashAttention.OFF, refused.flashAttention)

    // No GPU here: the load falls back to the CPU, which gets the user's settings.
    val fallback =
      engine.load(file.absolutePath, params(FlashAttention.ON, KvCacheType.Q8_0).copy(nGpuLayers = 99))
    assertEquals("CPU", fallback.backend)
    assertEquals(KvCacheType.Q8_0, fallback.kvCacheType)
    assertEquals(FlashAttention.ON, fallback.flashAttention)
  }

  @Test
  fun aModelThatCannotHaveQ8LoadsWithF16() = runBlocking {
    val engine = app.container.engine as LlamaEngine
    val (file, shape) = register(EndToEndChatTest.MODEL_ON_DEVICE, "e2e-ctx-48")
    assertEquals(false, MemoryFit.supportsQuantizedKv(shape))
    for (flash in listOf(FlashAttention.AUTO, FlashAttention.ON)) {
      val info = engine.load(file.absolutePath, params(flash, KvCacheType.Q8_0, nCtx = 256))
      assertEquals(KvCacheType.F16, info.kvCacheType)
      assertEquals(MemoryFit.kvCacheBytes(shape, 256, KvCacheType.Q8_0), info.kvCacheBytes)
      assertTrue(generate(engine, "Once upon a time").generatedTokens > 0)
    }
  }

  @Test
  fun aSavedPromptCacheIsOnlyRestoredIntoTheSameLayout() = runBlocking {
    val engine = app.container.engine as LlamaEngine
    val (file, _) = register(VisionChatTest.MODEL_ON_DEVICE, "e2e-ctx-prompt")
    val key = "e2e-ctx-chat"
    val prompt = (1..30).joinToString(" ") { "Note $it: the garden had $it red tulips." }
    suspend fun restoredAfterLoading(flash: FlashAttention, kv: KvCacheType): Int {
      // Unloading saves the chat's cache with the layout it had.
      engine.unload()
      engine.load(file.absolutePath, params(flash, kv, nCtx = 2048))
      return generate(engine, prompt, key).cachedTokens.also { Log.i(TAG, "prompt cache after $flash $kv: $it tokens") }
    }
    try {
      engine.forgetCache(key)
      assertEquals(0, restoredAfterLoading(FlashAttention.AUTO, KvCacheType.Q8_0))
      assertTrue("q8_0 cache not restored", restoredAfterLoading(FlashAttention.AUTO, KvCacheType.Q8_0) > 0)
      assertEquals("q8_0 cells restored into f16", 0, restoredAfterLoading(FlashAttention.AUTO, KvCacheType.F16))
      // Auto and on keep the same layout; off stores V transposed.
      assertTrue(restoredAfterLoading(FlashAttention.ON, KvCacheType.F16) > 0)
      assertEquals(0, restoredAfterLoading(FlashAttention.OFF, KvCacheType.F16))
      assertTrue(restoredAfterLoading(FlashAttention.OFF, KvCacheType.F16) > 0)
    } finally {
      engine.forgetCache(key)
    }
  }

  companion object {
    const val TAG = "lomio-e2e-ctx"
    const val CTX = 4096
  }
}
