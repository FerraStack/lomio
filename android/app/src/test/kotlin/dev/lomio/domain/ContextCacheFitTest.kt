package dev.lomio.domain

import dev.lomio.llama.FlashAttention
import dev.lomio.llama.KvCacheType
import dev.lomio.llama.LoadParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The memory estimate per cache type and flash attention setting, against llama.cpp b13071's
 * allocation formulas worked out by hand (sources cited in [MemoryFit]). The emulator test
 * `KvCacheSettingsTest` compares the same function with what llama.cpp really allocates.
 */
class ContextCacheFitTest {
  private val gib = 1024L * 1024 * 1024

  // 28 layers, 24 heads, 8 KV heads, head size 128.
  private val llama3b = ModelShape(fileSizeBytes = 2 * gib, nLayers = 28, nEmbd = 3072, nHead = 24, nHeadKv = 8)

  // SmolVLM-256M's text model: head size 64, 3 KV heads.
  private val smol = ModelShape(fileSizeBytes = 200L shl 20, nLayers = 30, nEmbd = 576, nHead = 9, nHeadKv = 3)

  @Test
  fun f16CacheIsTwoBytesAValue() {
    // K row = V row = 128 * 8 values * 2 bytes = 2048 bytes; 4096 cells; 28 layers.
    assertEquals(28L * 4096 * (2048 + 2048), MemoryFit.kvCacheBytes(llama3b, 4096, KvCacheType.F16))
    assertEquals(469_762_048L, MemoryFit.kvCacheBytes(llama3b, 4096))
  }

  @Test
  fun q8CacheIsA34ByteBlockPer32ValuesPlusRotationMatrices() {
    // Row = 1024 values / 32 * 34 = 1088 bytes. Head 128: a 128x128 f32 matrix for K (65536 bytes),
    // a 64x64 one for V (16384 bytes) per layer.
    val expected = 28L * ((1088 + 1088) * 4096L + 65_536 + 16_384)
    assertEquals(expected, MemoryFit.kvCacheBytes(llama3b, 4096, KvCacheType.Q8_0))
    assertEquals(251_854_848L, expected)
  }

  @Test
  fun rotationFollowsTheHeadSize() {
    // Head 64: 64x64 for both. Row = 192 / 32 * 34 = 204 bytes.
    assertEquals(30L * (408 * 4096L + 2 * 16_384), MemoryFit.kvCacheBytes(smol, 4096, KvCacheType.Q8_0))
    // Head 96 is a multiple of 32 but not of 64: no matrices. Row = 96 * 4 / 32 * 34 = 408.
    val head96 = smol.copy(keyLength = 96, valueLength = 96, nHeadKv = 4)
    assertEquals(30L * 816 * 4096, MemoryFit.kvCacheBytes(head96, 4096, KvCacheType.Q8_0))
    // Different key and value widths: each by its own size.
    val mixed = smol.copy(keyLength = 128, valueLength = 96, nHeadKv = 1)
    assertEquals(30L * ((136 + 102) * 256L + 65_536), MemoryFit.kvCacheBytes(mixed, 256, KvCacheType.Q8_0))
  }

  @Test
  fun cellsArePaddedTo256() {
    assertEquals(256L, MemoryFit.cells(1))
    assertEquals(1024L, MemoryFit.cells(1000))
    assertEquals(1024L, MemoryFit.cells(1024))
    assertEquals(MemoryFit.kvCacheBytes(llama3b, 1024), MemoryFit.kvCacheBytes(llama3b, 1000))
  }

  @Test
  fun aHeadThatIsNotWholeBlocksStaysF16() {
    // stories15M: 288 / 6 = head 48, which llama.cpp refuses for q8_0.
    val stories = ModelShape(21L shl 20, nLayers = 6, nEmbd = 288, nHead = 6, nHeadKv = 6)
    assertEquals(false, MemoryFit.supportsQuantizedKv(stories))
    assertEquals(MemoryFit.kvCacheBytes(stories, 512), MemoryFit.kvCacheBytes(stories, 512, KvCacheType.Q8_0))
    assertEquals(true, MemoryFit.supportsQuantizedKv(smol))
    assertEquals(false, MemoryFit.supportsQuantizedKv(smol.copy(valueLength = 48)))
  }

  @Test
  fun unknownShapeKeepsTheSameAllowanceForEveryType() {
    val shape = ModelShape(gib, null, null, null, null)
    assertNull(MemoryFit.supportsQuantizedKv(shape))
    assertEquals(MemoryFit.kvCacheBytes(shape, 4096), MemoryFit.kvCacheBytes(shape, 4096, KvCacheType.Q8_0))
    assertEquals(0L, MemoryFit.attentionBytes(shape, 4096, ContextConfig(flashAttention = FlashAttention.OFF)))
  }

  @Test
  fun onlyFlashAttentionOffBuildsTheScoreMatrix() {
    // Vocabulary unknown here: the whole matrix is counted.
    val off = ContextConfig(flashAttention = FlashAttention.OFF)
    // 4096 cells x 512 ubatch x (24 heads x 4 bytes of f32 scores + 2 bytes of wider mask).
    assertEquals(4096L * 512 * 98, MemoryFit.attentionBytes(llama3b, 4096, off))
    assertEquals(205_520_896L, MemoryFit.attentionBytes(llama3b, 4096, off))
    for (fa in listOf(FlashAttention.AUTO, FlashAttention.ON)) {
      assertEquals(0L, MemoryFit.attentionBytes(llama3b, 4096, ContextConfig(flashAttention = fa)))
    }
    val estimate = MemoryFit.estimate(llama3b, 4096, off)
    assertEquals(MemoryFit.estimate(llama3b, 4096).totalBytes + 205_520_896L, estimate.totalBytes)
  }

  @Test
  fun theScoreMatrixSharesItsSpaceWithTheOutputLogits() {
    val off = ContextConfig(flashAttention = FlashAttention.OFF)
    val shape = llama3b.copy(nVocab = 128_256)
    // Logits: 128256 x 512 x 4 = 262,668,288 bytes. At 4096 the matrix (201,326,592) fits in them,
    // so only the wider mask is new.
    assertEquals(4096L * 512 * 2, MemoryFit.attentionBytes(shape, 4096, off))
    // At 16384 the matrix (805,306,368) outgrows them.
    assertEquals(16_384L * 512 * 2 + (805_306_368L - 262_668_288L), MemoryFit.attentionBytes(shape, 16_384, off))
    assertEquals(0L, MemoryFit.attentionBytes(shape, 16_384, ContextConfig()))
  }

  @Test
  fun theMicroBatchFollowsTheEngine() {
    val off = ContextConfig(flashAttention = FlashAttention.OFF, nBatch = 128)
    assertEquals(4096L * 128 * 98, MemoryFit.attentionBytes(llama3b, 4096, off))
    // A projector raises n_batch to 512; the micro-batch never exceeds 512 or the context.
    assertEquals(4096L * 512 * 98, MemoryFit.attentionBytes(llama3b.copy(projectorBytes = 1), 4096, off))
    assertEquals(4096L * 512 * 98, MemoryFit.attentionBytes(llama3b, 4096, off.copy(nBatch = 2048)))
    assertEquals(256L * 256 * 98, MemoryFit.attentionBytes(llama3b, 256, off.copy(nBatch = 512)))
    assertEquals(4096L * 512 * 98, MemoryFit.attentionBytes(llama3b, 4096, off.copy(nBatch = 0)))
  }

  @Test
  fun theSameMemoryTakesALongerContextWithQ8() {
    val f16 = MemoryFit.maxFittingContext(llama3b, 4 * gib, 12 * gib, 65_536)!!
    val q8 = MemoryFit.maxFittingContext(llama3b, 4 * gib, 12 * gib, 65_536, ContextConfig(kvCacheType = KvCacheType.Q8_0))!!
    val off = MemoryFit.maxFittingContext(llama3b, 4 * gib, 12 * gib, 65_536, ContextConfig(flashAttention = FlashAttention.OFF))!!
    assertTrue("q8 $q8 vs f16 $f16", q8 > f16)
    assertTrue("off $off vs f16 $f16", off < f16)
  }

  @Test
  fun thePlannedConfigurationFollowsWhatTheEngineLoads() {
    val q8 = LoadParams(kvCacheType = KvCacheType.Q8_0, nBatch = 256)
    assertEquals(ContextConfig(FlashAttention.AUTO, KvCacheType.Q8_0, 256), ContextConfig.of(q8))
    assertEquals(KvCacheType.F16, ContextConfig.of(q8.copy(flashAttention = FlashAttention.OFF)).kvCacheType)
    // GPU: f16; "off" is still planned for, because a failed GPU load runs on the CPU with it.
    assertEquals(KvCacheType.F16, ContextConfig.of(q8, gpu = true).kvCacheType)
    assertEquals(
      FlashAttention.OFF,
      ContextConfig.of(q8.copy(flashAttention = FlashAttention.OFF), gpu = true).flashAttention,
    )
    // The defaults are what Lomio did before these settings existed.
    assertEquals(ContextConfig(FlashAttention.AUTO, KvCacheType.F16, 512), ContextConfig.of(LoadParams()))
  }
}
