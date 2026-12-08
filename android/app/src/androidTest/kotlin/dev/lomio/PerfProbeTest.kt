package dev.lomio

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lomio.domain.SettingsJson
import dev.lomio.llama.ChatMessage
import dev.lomio.llama.GenerationEvent
import dev.lomio.llama.LlamaEngine
import dev.lomio.llama.SamplingParams
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * One measurement in a fresh process, for the base and the head build alike: this test APK drives
 * either app APK, so it only uses what both have. The load settings go in as the stored JSON, which
 * the base build reads while ignoring the two keys it doesn't know.
 */
@RunWith(AndroidJUnit4::class)
class PerfProbeTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()

  private fun status(key: String): Long =
    File("/proc/self/status").readLines().first { it.startsWith("$key:") }.split(Regex("\\s+"))[1].toLong()

  @Test
  fun measure() = runBlocking {
    val args = InstrumentationRegistry.getArguments()
    fun arg(name: String) = args.getString(name)!!
    val app = instrumentation.targetContext.applicationContext as LomioApp
    val file = File(app.filesDir, "perf/model.gguf")
    if (file.length() < 1_000_000) {
      file.parentFile!!.mkdirs()
      ParcelFileDescriptor.AutoCloseInputStream(
          instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/e2e-vision.gguf")
        )
        .use { input -> FileOutputStream(file).use { input.copyTo(it) } }
    }
    val params =
      SettingsJson.decodeLoad(
          """{"nCtx":8192,"nThreads":2,"nBatch":512,"flashAttention":"${arg("flash")}","kvCacheType":"${arg("kv")}"}"""
        )!!
        .toLoadParams()
    val engine = app.container.engine as LlamaEngine
    val rssBefore = status("VmRSS")
    val info = engine.load(file.absolutePath, params)

    val prompt =
      (1..120).joinToString(" ") { "Note $it: the garden had $it red tulips and ${it + 3} yellow daisies." } +
        " Summarise the notes."
    var done: GenerationEvent.Done? = null
    withTimeout(900_000) {
      engine.chat(listOf(ChatMessage("user", prompt)), SamplingParams(maxTokens = 64, seed = 7, temperature = 0f))
        .collect { if (it is GenerationEvent.Done) done = it }
    }
    val chat = done!!.stats
    val bench = withTimeout(900_000) { engine.bench(512, 128, 3) }
    val peak = status("VmHWM")
    // Fields only the head build has.
    fun extra(getter: String) = info.javaClass.methods.firstOrNull { it.name == getter }?.invoke(info) ?: "-"
    fun f(v: Double) = String.format(Locale.US, "%.2f", v)
    Log.i(
      "lomio-perf",
      "RESULT build=${arg("build")} run=${arg("run")} flash=${arg("flash")} kv=${arg("kv")} nCtx=${info.nCtx} " +
        "loadedFlash=${extra("getFlashAttention")} loadedKv=${extra("getKvCacheType")} " +
        "kvBytes=${extra("getKvCacheBytes")} computeBytes=${extra("getComputeBytes")} " +
        "promptTokens=${chat.promptTokens} generated=${chat.generatedTokens} chatPp=${f(chat.promptTokensPerSec)} " +
        "chatTg=${f(chat.genTokensPerSec)} benchPp=${f(bench.ppTokensPerSec)} benchTg=${f(bench.tgTokensPerSec)} " +
        "rssBeforeKb=$rssBefore peakKb=$peak",
    )
    assertTrue(chat.generatedTokens > 0)
    engine.unload()
  }
}
