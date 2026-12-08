package dev.lomio.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuantNameTest {
  @Test
  fun ggufFileTypeMapsToTheQuantLabel() {
    assertEquals("Q2_0", ModelRepository.quantName(41)) // Bonsai's llama_ftype, read from the GGUF header
    assertEquals("Q4_K_M", ModelRepository.quantName(15))
    assertEquals("TQ2_0", ModelRepository.quantName(37))
    assertNull(ModelRepository.quantName(9999))
  }
}
