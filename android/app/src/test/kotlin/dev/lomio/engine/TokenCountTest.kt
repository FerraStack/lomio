package dev.lomio.engine

import dev.lomio.llama.InferenceEngine
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TokenCountTest {
  private fun engine(count: suspend (String) -> Int?): InferenceEngine =
    object : InferenceEngine by FakeEngine() {
      override suspend fun countTokens(text: String): Int? = count(text)
    }

  @Test
  fun theEnginesCountIsPassedOn() = runTest {
    assertEquals(3, engine { it.length }.countTokensWithin(backgroundScope, "abc"))
  }

  @Test
  fun anEngineThatCannotCountOrFailsGivesNoCount() = runTest {
    assertNull(engine { null }.countTokensWithin(backgroundScope, "abc"))
    assertNull(engine { error("native failure") }.countTokensWithin(backgroundScope, "abc"))
  }

  @Test
  fun aBusyEngineIsGivenUpOnAtTheDeadline() = runTest {
    assertNull(engine { awaitCancellation() }.countTokensWithin(backgroundScope, "abc"))
    assertEquals(TOKEN_COUNT_TIMEOUT_MS, currentTime)
  }
}
