package dev.lomio.engine

import dev.lomio.llama.InferenceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull

/** Longest wait for a token count before the caller uses its own estimate. */
const val TOKEN_COUNT_TIMEOUT_MS = 3_000L

/**
 * [InferenceEngine.countTokens] under a deadline. The count queues on the engine's one thread, so
 * a generation that starts first would hold it for minutes; it is awaited from [scope] and given
 * up on instead. Null when there is no count: no model, a busy engine, a failure or the deadline.
 */
suspend fun InferenceEngine.countTokensWithin(
  scope: CoroutineScope,
  text: String,
  timeoutMs: Long = TOKEN_COUNT_TIMEOUT_MS,
): Int? {
  val count = scope.async { runCatching { countTokens(text) }.getOrNull() }
  return try {
    withTimeoutOrNull(timeoutMs) { count.await() }
  } catch (e: CancellationException) {
    currentCoroutineContext().ensureActive()
    null
  } finally {
    count.cancel()
  }
}
