package dev.lomio.llama

/** llama.cpp's `flash_attn_type`. [AUTO] is its default: it probes the backend and decides. */
enum class FlashAttention(val id: String) {
  AUTO("auto"),
  ON("on"),
  OFF("off");

  companion object {
    /** A stored value; anything unknown (or missing) is the default. */
    fun fromId(id: String?): FlashAttention = entries.firstOrNull { it.id == id } ?: AUTO
  }
}

/** Data type of both the K and the V cache (llama.cpp's `type_k` / `type_v`; [F16] is its default). */
enum class KvCacheType(val id: String) {
  F16("f16"),
  Q8_0("q8_0");

  companion object {
    /** A stored value; anything unknown (or missing) is the default. */
    fun fromId(id: String?): KvCacheType = entries.firstOrNull { it.id == id } ?: F16
  }
}

/** Why a load doesn't use what was asked for (see [CacheRules]). */
enum class CacheLimit {
  /** The load offloads to the GPU: llama.cpp's defaults only. */
  GPU,
  /** llama.cpp refuses a quantized V cache without flash attention. */
  FLASH_ATTENTION_OFF,
  /** The model's attention heads don't suit the quantized type. */
  MODEL,
}

data class CacheChoice(val flashAttention: FlashAttention, val kvCacheType: KvCacheType, val limit: CacheLimit? = null)

/**
 * Which flash attention and K/V cache settings Lomio lets llama.cpp (b13071) have. The same rules
 * drive the settings screens, the memory estimate and the engine.
 */
object CacheRules {
  /**
   * @param gpu layers are offloaded to the OpenCL backend. Its flash attention and quantized-cache
   *   support differs between Adreno generations (ggml-opencl.cpp, `GGML_OP_FLASH_ATTN_EXT`) and CI
   *   has no Adreno, so GPU loads keep llama.cpp's defaults (auto, f16).
   * @param modelAllowsQuantized the model's head sizes are a multiple of the quantized block size
   *   (llama-context.cpp:4597-4616 refuses the context otherwise).
   */
  fun resolve(
    flashAttention: FlashAttention,
    kvCacheType: KvCacheType,
    gpu: Boolean = false,
    modelAllowsQuantized: Boolean = true,
  ): CacheChoice =
    when {
      gpu -> CacheChoice(FlashAttention.AUTO, KvCacheType.F16, CacheLimit.GPU)
      kvCacheType == KvCacheType.F16 -> CacheChoice(flashAttention, kvCacheType)
      // llama-context.cpp:4586-4596 and :602-606.
      flashAttention == FlashAttention.OFF -> CacheChoice(flashAttention, KvCacheType.F16, CacheLimit.FLASH_ATTENTION_OFF)
      !modelAllowsQuantized -> CacheChoice(flashAttention, KvCacheType.F16, CacheLimit.MODEL)
      else -> CacheChoice(flashAttention, kvCacheType)
    }
}

/** Parameters that require a model reload when changed. */
data class LoadParams(
  val nCtx: Int = 4096,
  /** 0 = pick automatically from the number of online cores. */
  val nThreads: Int = 0,
  val nBatch: Int = 512,
  /**
   * Layers to offload to the GPU (experimental OpenCL backend, Adreno). 0 = CPU only; a
   * negative value = all layers. If the GPU can't be used the model loads on the CPU and
   * [ModelInfo.gpuNote] says why.
   */
  val nGpuLayers: Int = 0,
  val useMmap: Boolean = true,
  /** Jinja chat template to use instead of the GGUF's own; null = the GGUF's. */
  val chatTemplate: String? = null,
  /** Vision projector (mmproj GGUF) to load with the model; null = text only. */
  val mmprojPath: String? = null,
  /** GPU loads ignore this and [kvCacheType] (see [CacheRules]). */
  val flashAttention: FlashAttention = FlashAttention.AUTO,
  val kvCacheType: KvCacheType = KvCacheType.F16,
)

/** Sampler settings for one generation. Defaults follow PocketPal / llama.cpp conventions. */
data class SamplingParams(
  val temperature: Float = 0.7f,
  val topK: Int = 40,
  val topP: Float = 0.95f,
  val minP: Float = 0.05f,
  /** 1.0 = disabled. */
  val repeatPenalty: Float = 1.0f,
  val repeatLastN: Int = 64,
  val presencePenalty: Float = 0f,
  val frequencyPenalty: Float = 0f,
  /** -1 = until EOS / context full. */
  val maxTokens: Int = -1,
  /** -1 = random seed. */
  val seed: Long = -1,
  /** Extra stop strings on top of the ones the chat template defines. */
  val stop: List<String> = emptyList(),
)

data class ChatMessage(
  /** "system" | "user" | "assistant" */
  val role: String,
  val content: String,
  /** Reasoning of earlier assistant turns; passed to templates that support it. */
  val reasoning: String? = null,
  /**
   * Image files (JPEG/PNG paths) attached to this message, placed before its text. Ignored
   * unless the model was loaded with a vision projector ([ModelInfo.supportsVision]).
   */
  val images: List<String> = emptyList(),
)

/** Metadata of a loaded model (from llama.cpp after load). */
data class ModelInfo(
  val description: String,
  val architecture: String?,
  val nParams: Long,
  val sizeBytes: Long,
  val nCtxTrain: Int,
  val nCtx: Int,
  val nLayer: Int,
  val chatTemplate: String?,
  /** True if the template supports an enable_thinking switch. */
  val supportsThinking: Boolean,
  /** True if a vision projector is loaded, so [ChatMessage.images] are seen by the model. */
  val supportsVision: Boolean = false,
  /** Where the weights run: "CPU" or "GPU (OpenCL): <device> · <n>/<total> layers". */
  val backend: String = "CPU",
  /** Set when GPU layers were requested but the model runs on the CPU: why. */
  val gpuNote: String? = null,
  /** What the context was created with (not necessarily what was asked for, see [CacheRules]). */
  val flashAttention: FlashAttention = FlashAttention.AUTO,
  val kvCacheType: KvCacheType = KvCacheType.F16,
  /** llama.cpp's own count of the memory the context cache takes, in bytes. */
  val kvCacheBytes: Long = 0,
  /** llama.cpp's own count of the compute buffers, in bytes. */
  val computeBytes: Long = 0,
)

/** Header metadata read straight from a GGUF file without loading weights. */
data class GgufMetadata(
  val architecture: String?,
  val name: String?,
  val sizeLabel: String?,
  /** llama.cpp `general.file_type`, e.g. 2 = Q4_0, 15 = Q4_K_M. */
  val fileType: Int?,
  val nCtxTrain: Int?,
  val nLayer: Int?,
  val nEmbd: Int?,
  val nHead: Int?,
  val nHeadKv: Int?,
  /** Per-head key / value width when the model declares it (otherwise nEmbd / nHead). */
  val keyLength: Int?,
  val valueLength: Int?,
  val chatTemplate: String?,
  val nTensors: Long,
  /** Sum of all tensor element counts (≈ parameter count). */
  val nParams: Long,
  /** Tokens in the vocabulary (the length of `tokenizer.ggml.tokens`). */
  val nVocab: Int? = null,
)

enum class StopReason { EOS, STOP_STRING, MAX_TOKENS, CONTEXT_FULL, CANCELLED, ERROR }

data class GenerationStats(
  val promptTokens: Int,
  /** Prompt tokens reused from the KV cache (prefix match with the previous turn). */
  val cachedTokens: Int,
  val generatedTokens: Int,
  val timeToFirstTokenMs: Long,
  val promptTokensPerSec: Double,
  val genTokensPerSec: Double,
  val stopReason: StopReason,
)

sealed interface GenerationEvent {
  /**
   * Prompt processing progress: [done] of [total] prompt tokens are in the KV cache (the reused
   * prefix counts as done). Sent before the first batch and after each one.
   */
  data class PromptProgress(val done: Int, val total: Int) : GenerationEvent

  /**
   * Full parsed snapshot of the assistant reply so far (not a delta): the template-aware
   * parser may rewrite earlier text, e.g. when a `<think>` tag closes.
   */
  data class Update(val content: String, val reasoning: String) : GenerationEvent

  data class Done(val content: String, val reasoning: String, val stats: GenerationStats) :
    GenerationEvent
}

data class BenchResult(
  val pp: Int,
  val tg: Int,
  val repetitions: Int,
  val ppTokensPerSec: Double,
  val ppStdDev: Double,
  val tgTokensPerSec: Double,
  val tgStdDev: Double,
  val modelDescription: String,
  val backend: String,
)

class LlamaException(message: String) : RuntimeException(message)
