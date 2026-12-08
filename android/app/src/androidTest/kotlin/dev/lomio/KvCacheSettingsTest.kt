package dev.lomio

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lomio.domain.ContextConfig
import dev.lomio.domain.MemoryFit
import dev.lomio.domain.ModelShape
import dev.lomio.llama.ChatMessage
import dev.lomio.llama.EngineState
import dev.lomio.llama.FlashAttention
import dev.lomio.llama.GenerationEvent
import dev.lomio.llama.GenerationStats
import dev.lomio.llama.KvCacheType
import dev.lomio.llama.LlamaEngine
import dev.lomio.llama.LoadParams
import dev.lomio.llama.SamplingParams
import dev.lomio.llama.StopReason
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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

  private suspend fun turn(
    engine: LlamaEngine,
    messages: List<ChatMessage>,
    maxTokens: Int,
  ): GenerationEvent.Done {
    var done: GenerationEvent.Done? = null
    withTimeout(600_000) {
      engine.chat(messages, SamplingParams(maxTokens = maxTokens, seed = 7, temperature = 0f))
        .collect { if (it is GenerationEvent.Done) done = it }
    }
    return done!!
  }

  /** One user message whose rendered prompt takes [target] tokens, give or take a few. */
  private suspend fun promptOfTokens(engine: LlamaEngine, target: Int): String {
    var words = target / 2
    repeat(6) {
      val text = "Repeat after me:" + " the".repeat(words)
      val tokens = turn(engine, listOf(ChatMessage("user", text)), maxTokens = 1).stats.promptTokens
      if (tokens in (target - 3)..(target + 3)) return text
      words = (words + target - tokens).coerceAtLeast(0)
    }
    error("no prompt of $target tokens found")
  }

  /**
   * Lomio never shifts the cache (no llama_memory_seq_add). A reply stops when the context is full;
   * the next turn removes the tail that no longer matches (llama_memory_seq_rm, which only frees
   * cells whatever their type: llama-kv-cache.cpp:437-492) and, when the history no longer fits,
   * drops the oldest messages first.
   */
  @Test
  fun aFullContextStopsAndTheNextTurnsStillWork() = runBlocking {
    val engine = app.container.engine as LlamaEngine
    val (file, _) = register(VisionChatTest.MODEL_ON_DEVICE, "e2e-ctx-full")
    val nCtx = 512
    for ((flash, kv) in listOf(
      FlashAttention.AUTO to KvCacheType.F16,
      FlashAttention.AUTO to KvCacheType.Q8_0,
      FlashAttention.OFF to KvCacheType.F16,
    )) {
      val name = "$flash $kv"
      engine.load(file.absolutePath, params(flash, kv, nCtx).copy(nBatch = 64))
      val long = promptOfTokens(engine, nCtx - 12)

      // 1. The reply fills the context to the last cell and stops there.
      val full = turn(engine, listOf(ChatMessage("user", long)), maxTokens = -1)
      Log.i(TAG, "$name full: ${full.stats}")
      assertEquals(name, StopReason.CONTEXT_FULL, full.stats.stopReason)
      assertEquals(name, nCtx, full.stats.promptTokens + full.stats.generatedTokens)

      // 2. The same prompt again: the generated cells are removed, the prompt's are reused, and the
      // reply starts exactly as it did.
      val again = turn(engine, listOf(ChatMessage("user", long)), maxTokens = 4)
      Log.i(TAG, "$name again: ${again.stats}")
      assertEquals(name, again.stats.promptTokens - 1, again.stats.cachedTokens)
      assertTrue(name, again.stats.generatedTokens > 0)
      assertTrue("$name: '${again.content}' vs '${full.content}'", full.content.startsWith(again.content))

      // 3. The chat goes on past the limit: the oldest turn is dropped.
      val next =
        turn(
          engine,
          listOf(ChatMessage("user", long), ChatMessage("assistant", full.content), ChatMessage("user", "Name one colour.")),
          maxTokens = 4,
        )
      Log.i(TAG, "$name next: ${next.stats}")
      assertTrue("$name: ${next.stats}", next.stats.promptTokens < nCtx / 2)
      assertTrue(name, next.stats.generatedTokens > 0)

      // 4. A message that can't fit at all is refused, and the one after it works.
      val tooLong = turn(engine, listOf(ChatMessage("user", "the ".repeat(2 * nCtx))), maxTokens = 4)
      assertEquals(name, StopReason.CONTEXT_FULL, tooLong.stats.stopReason)
      assertEquals(name, 0, tooLong.stats.generatedTokens)
      assertTrue(name, turn(engine, listOf(ChatMessage("user", "Name one colour.")), maxTokens = 4).stats.generatedTokens > 0)
    }
  }

  /**
   * Starts a reply and runs [change] while it is being generated; returns how the reply ended. Every
   * native call runs on the engine's one thread, so [change] can't free a context in use.
   */
  private suspend fun duringGeneration(engine: LlamaEngine, maxTokens: Int, change: suspend () -> Unit): GenerationStats =
    coroutineScope {
      val running = CompletableDeferred<Unit>()
      var done: GenerationEvent.Done? = null
      val prompt = (1..30).joinToString(" ") { "Note $it: the garden had $it red tulips." }
      val chat =
        launch(Dispatchers.Default) {
          engine
            .chat(
              listOf(ChatMessage("user", "$prompt Summarise.")),
              SamplingParams(maxTokens = maxTokens, seed = 7, temperature = 0f),
              cacheKey = RELOAD_KEY,
            )
            .collect {
              running.complete(Unit)
              if (it is GenerationEvent.Done) done = it
            }
        }
      withTimeout(600_000) {
        running.await()
        assertTrue("generation already over", engine.state.value is EngineState.Generating)
        change()
        chat.join()
      }
      done!!.stats
    }

  @Test
  fun changingSettingsWhileAReplyIsGeneratedIsSafe() = runBlocking {
    val engine = app.container.engine as LlamaEngine
    val (file, _) = register(VisionChatTest.MODEL_ON_DEVICE, "e2e-ctx-reload")
    suspend fun load(flash: FlashAttention, kv: KvCacheType) {
      val info = engine.load(file.absolutePath, params(flash, kv, nCtx = 2048))
      assertEquals(kv, info.kvCacheType)
      assertEquals(flash, info.flashAttention)
    }
    val layouts =
      listOf(
        FlashAttention.AUTO to KvCacheType.Q8_0,
        FlashAttention.OFF to KvCacheType.F16,
        FlashAttention.ON to KvCacheType.Q8_0,
        FlashAttention.AUTO to KvCacheType.F16,
      )
    try {
      load(FlashAttention.AUTO, KvCacheType.F16)
      // A load that doesn't stop the reply first waits for it, then replaces the context.
      for ((flash, kv) in layouts) {
        val stats = duringGeneration(engine, maxTokens = 48) { load(flash, kv) }
        assertNotEquals(StopReason.CANCELLED, stats.stopReason)
        assertNotEquals(StopReason.ERROR, stats.stopReason)
      }
      // What the Reload button does: stop, then load.
      repeat(2) {
        for ((flash, kv) in layouts) {
          val stats =
            duringGeneration(engine, maxTokens = -1) {
              engine.stop()
              load(flash, kv)
            }
          assertEquals(StopReason.CANCELLED, stats.stopReason)
        }
      }
      // Unloading mid-reply, then loading again.
      val stats = duringGeneration(engine, maxTokens = -1) { engine.unload() }
      assertEquals(StopReason.CANCELLED, stats.stopReason)
      assertTrue(engine.state.value is EngineState.Idle)
      load(FlashAttention.AUTO, KvCacheType.Q8_0)
      assertTrue(generate(engine, "Name one colour.").generatedTokens > 0)
    } finally {
      engine.forgetCache(RELOAD_KEY)
    }
  }

  companion object {
    const val RELOAD_KEY = "e2e-ctx-reload-chat"
    const val TAG = "lomio-e2e-ctx"
    const val CTX = 4096
  }
}
