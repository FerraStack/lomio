package dev.lomio.domain

import dev.lomio.llama.CacheRules
import dev.lomio.llama.FlashAttention
import dev.lomio.llama.KvCacheType
import dev.lomio.llama.LoadParams

/** Shape of a model needed for the memory estimate (from the GGUF header). */
data class ModelShape(
  val fileSizeBytes: Long,
  val nLayers: Int?,
  val nEmbd: Int?,
  val nHead: Int?,
  val nHeadKv: Int?,
  val keyLength: Int? = null,
  val valueLength: Int? = null,
  /** Size of the vision projector (mmproj GGUF) loaded with the model; 0 = text only. */
  val projectorBytes: Long = 0,
  /** Tokens in the vocabulary; only needed with flash attention off ([MemoryFit.attentionBytes]). */
  val nVocab: Int? = null,
)

/** The load settings besides the context length that change what a context allocates. */
data class ContextConfig(
  val flashAttention: FlashAttention = FlashAttention.AUTO,
  val kvCacheType: KvCacheType = KvCacheType.F16,
  val nBatch: Int = 512,
) {
  companion object {
    /**
     * The configuration to plan memory for when loading with [params]. With [gpu] on, the cache is
     * planned as f16 (GPU loads use llama.cpp's defaults, see [CacheRules]) but the flash attention
     * choice is kept: a failed GPU load falls back to the CPU with it, and only "off" costs more.
     */
    fun of(params: LoadParams, gpu: Boolean = false): ContextConfig =
      ContextConfig(
        flashAttention = params.flashAttention,
        kvCacheType = CacheRules.resolve(params.flashAttention, params.kvCacheType, gpu).kvCacheType,
        nBatch = params.nBatch,
      )
  }
}

data class MemoryEstimate(
  val weightsBytes: Long,
  val kvCacheBytes: Long,
  val overheadBytes: Long,
  /** Vision projector weights plus its image-encoder compute buffers. */
  val projectorBytes: Long = 0,
  /** What flash attention off adds to the compute buffers (see [MemoryFit.attentionBytes]). */
  val attentionBytes: Long = 0,
) {
  val totalBytes: Long
    get() = weightsBytes + kvCacheBytes + overheadBytes + projectorBytes + attentionBytes
}

enum class Fit { FITS, TIGHT, WONT_FIT }

/**
 * Pre-load memory check (RESEARCH.md §7, product decision 1): weights + KV cache at the chosen
 * context + a compute-buffer allowance, compared against *available* RAM while leaving headroom
 * for Android's low-memory killer. PocketPal's #1 bug class is OOM on load.
 *
 * The KV cache and the flash-attention-off score matrix follow llama.cpp b13071 (the pinned
 * submodule); the file and line numbers below are its sources. `KvCacheSettingsTest` compares them
 * with what llama.cpp really allocates.
 */
object MemoryFit {
  /** Values in one q8_0 block (ggml-common.h:251, QK8_0). */
  private const val Q8_0_BLOCK = 32

  /** A q8_0 block: an f16 scale and 32 int8 values (ggml-common.h:252-256). */
  private const val Q8_0_BLOCK_BYTES = 34L

  /** Fixed allowance for compute buffers, the runtime and the app itself. */
  const val BASE_OVERHEAD_BYTES = 256L * 1024 * 1024

  /** Fraction of total RAM we never plan to use (LMK headroom; PocketPal uses 25–35%). */
  const val TOTAL_RAM_HEADROOM = 0.30

  /**
   * Fallback when the GGUF header lacks the attention shape: assume KV + buffers cost 30% of the
   * weights (i.e. ~1.3× file size in total) rather than pretending they are free.
   */
  const val UNKNOWN_SHAPE_KV_FRACTION = 0.30

  /** Cells of the cache: llama.cpp pads n_ctx to a multiple of 256 (llama-context.cpp:395). */
  fun cells(nCtx: Int): Long = (nCtx + 255L) / 256 * 256

  /**
   * Bytes of one row of [elements] values: ggml_row_size (ggml.c:1360-1365) with the f16
   * (ggml.c:678-685) and q8_0 (ggml.c:746-753) type traits. q8_0 rows are whole blocks.
   */
  fun rowBytes(type: KvCacheType, elements: Long): Long =
    when (type) {
      KvCacheType.F16 -> elements * 2
      KvCacheType.Q8_0 -> elements / Q8_0_BLOCK * Q8_0_BLOCK_BYTES
    }

  /** Per-head key and value widths: what the header declares, else nEmbd / nHead. */
  private fun headDims(shape: ModelShape): Pair<Int, Int>? {
    val nHead = shape.nHead?.takeIf { it > 0 } ?: return null
    val nEmbd = shape.nEmbd ?: return null
    return (shape.keyLength ?: (nEmbd / nHead)) to (shape.valueLength ?: (nEmbd / nHead))
  }

  /**
   * Whether the model can have a q8_0 cache: each head size must be a multiple of the block
   * (llama-context.cpp:4597-4616 refuses the context otherwise). Null = the header doesn't say.
   */
  fun supportsQuantizedKv(shape: ModelShape): Boolean? =
    headDims(shape)?.let { (k, v) -> k % Q8_0_BLOCK == 0 && v % Q8_0_BLOCK == 0 }

  /**
   * f32 Hadamard matrices a quantized cache adds per layer when a head size is a multiple of 64
   * (llama-kv-cache.cpp:311-345 picks the size, :376-401 allocates them).
   */
  private fun rotationBytes(headK: Int, headV: Int): Long {
    var bytes = 0L
    if (headK % 64 == 0) {
      var n = 64L
      while (headK % (2 * n) == 0L) n *= 2
      bytes += n * n * 4
    }
    if (headV % 64 == 0) bytes += 64L * 64 * 4
    return bytes
  }

  /**
   * KV cache size, or null when the header doesn't describe the attention layout. Per layer
   * llama.cpp allocates a K and a V tensor of (head size × KV heads) × cells in the chosen type
   * (llama-kv-cache.cpp:209-234); Lomio keeps llama.cpp's full-size sliding-window cache
   * (swa_full) and one sequence. A model that can't have a q8_0 cache is counted as f16, which is
   * what the engine then loads.
   */
  fun kvCacheBytesOrNull(shape: ModelShape, nCtx: Int, type: KvCacheType = KvCacheType.F16): Long? {
    val layers = shape.nLayers?.takeIf { it > 0 } ?: return null
    val (k, v) = headDims(shape) ?: return null
    val nHeadKv = (shape.nHeadKv ?: shape.nHead!!).toLong()
    val used = if (supportsQuantizedKv(shape) == true) type else KvCacheType.F16
    val rotation = if (used == KvCacheType.F16) 0 else rotationBytes(k, v)
    return layers * ((rowBytes(used, k * nHeadKv) + rowBytes(used, v * nHeadKv)) * cells(nCtx) + rotation)
  }

  fun kvCacheBytes(shape: ModelShape, nCtx: Int, type: KvCacheType = KvCacheType.F16): Long =
    kvCacheBytesOrNull(shape, nCtx, type) ?: (shape.fileSizeBytes * UNKNOWN_SHAPE_KV_FRACTION).toLong()

  /**
   * What flash attention off adds to the compute buffers. llama.cpp then builds every layer's
   * score matrix, f32 [cells, n_ubatch, n_head] (llama-graph.cpp:3315; the softmax at :3342 reuses
   * it, ggml-alloc.c:42), and the attention mask becomes f32 instead of f16 (llama-graph.cpp:44).
   * Layers run one after another, so one matrix is alive at a time, and the compute buffer is
   * reused: after the last layer the same space holds the output logits, f32 [n_vocab, n_ubatch]
   * (it reserves one output per micro-batch token, llama-context.cpp:323 and :831). So the buffer grows by the wider
   * mask plus what the matrix needs beyond the logits. Without a vocabulary size the whole matrix is
   * counted. With auto or on no matrix is built.
   */
  fun attentionBytes(shape: ModelShape, nCtx: Int, config: ContextConfig): Long {
    if (config.flashAttention != FlashAttention.OFF) return 0
    val nHead = shape.nHead ?: return 0
    // The engine's n_batch and n_ubatch (lomio_jni.cpp, open_model), capped at n_ctx
    // (llama-context.cpp:319-321).
    var batch = if (config.nBatch > 0) config.nBatch else 512
    if (shape.projectorBytes > 0) batch = maxOf(batch, 512)
    val ubatch = minOf(nCtx, batch, 512).toLong()
    val scores = cells(nCtx) * ubatch * 4 * nHead
    val logits = (shape.nVocab ?: 0).toLong() * ubatch * 4
    val widerMask = cells(nCtx) * ubatch * 2
    return widerMask + maxOf(0L, scores - logits)
  }

  /**
   * Image-encoder compute buffers relative to the projector's size. A rule of thumb, not a
   * measurement: the ViT activations for one image tile are of the same order as a fraction of
   * its weights, so plan for half the file on top of the file itself.
   */
  const val PROJECTOR_BUFFER_FRACTION = 0.5

  fun projectorBytes(shape: ModelShape): Long =
    if (shape.projectorBytes <= 0) 0 else shape.projectorBytes + (shape.projectorBytes * PROJECTOR_BUFFER_FRACTION).toLong()

  fun estimate(shape: ModelShape, nCtx: Int, config: ContextConfig = ContextConfig()): MemoryEstimate {
    val weights = shape.fileSizeBytes
    // Compute buffers grow with the model; 5% of the weights is a conservative rule of thumb.
    val overhead = BASE_OVERHEAD_BYTES + weights / 20
    return MemoryEstimate(
      weights,
      kvCacheBytes(shape, nCtx, config.kvCacheType),
      overhead,
      projectorBytes(shape),
      attentionBytes(shape, nCtx, config),
    )
  }

  /**
   * Budget = available RAM, capped so that [TOTAL_RAM_HEADROOM] of total RAM always stays free
   * for the system. FITS leaves a further 15% margin inside the budget; TIGHT uses the margin;
   * anything over the budget is WONT_FIT. Callers must ask the user before loading TIGHT or
   * WONT_FIT models.
   *
   * @param availableBytes `ActivityManager.MemoryInfo.availMem`, plus the footprint of a model
   *   that will be unloaded first (see [reclaimable]).
   * @param totalBytes `ActivityManager.MemoryInfo.totalMem`
   */
  fun verdict(estimate: MemoryEstimate, availableBytes: Long, totalBytes: Long): Fit {
    val need = estimate.totalBytes
    val budget = minOf(availableBytes.toDouble(), totalBytes * (1 - TOTAL_RAM_HEADROOM))
    return when {
      need <= budget * 0.85 -> Fit.FITS
      need <= budget -> Fit.TIGHT
      else -> Fit.WONT_FIT
    }
  }

  /** Memory that becomes available when the currently loaded model is unloaded first. */
  fun reclaimable(loaded: ModelShape?, loadedCtx: Int, config: ContextConfig = ContextConfig()): Long =
    loaded?.let { estimate(it, loadedCtx, config).totalBytes } ?: 0

  /** Largest context (multiple of 256, ≥ 512) that still [Fit.FITS], or null if none does. */
  fun maxFittingContext(
    shape: ModelShape,
    availableBytes: Long,
    totalBytes: Long,
    limit: Int,
    config: ContextConfig = ContextConfig(),
  ): Int? {
    var best: Int? = null
    var ctx = 512
    while (ctx <= limit) {
      if (verdict(estimate(shape, ctx, config), availableBytes, totalBytes) == Fit.FITS) best = ctx else break
      ctx += 256
    }
    return best
  }
}
