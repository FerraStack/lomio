package dev.lomio.data

import dev.lomio.data.hf.GgufNames
import dev.lomio.data.hf.HfFile
import dev.lomio.data.hf.Projectors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectorsTest {
  private fun f(path: String, size: Long) = HfFile("org/repo", path, size, null)

  @Test
  fun textOnlyRepoHasNoProjector() {
    assertNull(Projectors.pick(listOf(f("Qwen3-1.7B-Q4_K_M.gguf", 1_100), f("Qwen3-1.7B-Q8_0.gguf", 1_800))))
  }

  @Test
  fun prefersQ8ThenF16() {
    // ggml-org/SmolVLM-256M-Instruct-GGUF layout.
    val files =
      listOf(
        f("SmolVLM-256M-Instruct-Q8_0.gguf", 175_054_528),
        f("SmolVLM-256M-Instruct-f16.gguf", 327_809_728),
        f("mmproj-SmolVLM-256M-Instruct-Q8_0.gguf", 103_769_856),
        f("mmproj-SmolVLM-256M-Instruct-f16.gguf", 190_031_616),
      )
    assertEquals("mmproj-SmolVLM-256M-Instruct-Q8_0.gguf", Projectors.pick(files)?.path)
    // unsloth/gemma-3-4b-it-GGUF layout: no Q8_0 projector.
    val gemma = listOf(f("gemma-3-4b-it-Q4_0.gguf", 2_370), f("mmproj-F32.gguf", 1_673), f("mmproj-BF16.gguf", 851), f("mmproj-F16.gguf", 851))
    assertEquals("mmproj-F16.gguf", Projectors.pick(gemma)?.path)
  }

  @Test
  fun unknownNamingPicksTheSmallestNonF32() {
    val files = listOf(f("model-Q4_K_M.gguf", 900), f("mmproj-model-f32.gguf", 600), f("mmproj-model.gguf", 300), f("mmproj-x.gguf", 200))
    assertEquals("mmproj-x.gguf", Projectors.pick(files)?.path)
    assertEquals("mmproj-model-f32.gguf", Projectors.pick(listOf(f("mmproj-model-f32.gguf", 600)))?.path)
  }

  @Test
  fun bonsaiRepoListingPairsQ2WithTheQ8ProjectorAndHidesBoth() {
    // prism-ml/Ternary-Bonsai-2-2B-gguf: `mmproj` sits in the middle of both projector names.
    val q2 = f("Ternary-Bonsai-2-2B-Q2_0.gguf", 546_689_504)
    val bf16 = f("Ternary-Bonsai-2-2B-mmproj-BF16.gguf", 671_372_832)
    val q8 = f("Ternary-Bonsai-2-2B-mmproj-Q8_0.gguf", 364_664_352)
    val files = listOf(f("Ternary-Bonsai-2-2B-PTQ1_0.gguf", 429_183_456), q2, bf16, q8)
    assertEquals(q8.path, Projectors.pick(files)?.path)
    assertEquals(listOf(true, true), listOf(bf16, q8).map { it.isProjector })
    // What the repo screen lists as standalone weights: no projector, and the weights stay.
    assertEquals(listOf("Ternary-Bonsai-2-2B-PTQ1_0.gguf", q2.path), files.filter { !it.isProjector }.map { it.path })
    assertEquals("Q2_0", q2.quant)
    assertEquals("Q8_0", Projectors.projectorQuant(q8.fileName))
    assertEquals("BF16", Projectors.projectorQuant(bf16.fileName))
  }

  @Test
  fun projectorNameIsAWholeNamePartInAnyPositionAndDirectory() {
    listOf("mmproj-model-f16.gguf", "MMPROJ-F16.gguf", "Model-mmproj-Q8_0.gguf", "model_mmproj.gguf", "sub/dir/model.mmproj.f16.gguf")
      .forEach { assertTrue(it, GgufNames.isProjector(it)) }
    listOf("Qwen3-1.7B-Q4_K_M.gguf", "mmprojector-Q4_0.gguf", "notmmproj-Q4_0.gguf", "mmproj/model-Q4_0.gguf")
      .forEach { assertFalse(it, GgufNames.isProjector(it)) }
  }

  @Test
  fun projectorQuantFromName() {
    assertEquals("F16", Projectors.projectorQuant("mmproj-model-f16.gguf"))
    assertEquals("BF16", Projectors.projectorQuant("mmproj-BF16.gguf"))
    assertEquals("Q8_0", Projectors.projectorQuant("mmproj-SmolVLM-256M-Instruct-Q8_0.gguf"))
    assertNull(Projectors.projectorQuant("mmproj-model.gguf"))
  }
}
