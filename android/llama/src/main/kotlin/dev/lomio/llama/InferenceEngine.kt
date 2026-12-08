package dev.lomio.llama

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

sealed interface EngineState {
  data object Idle : EngineState

  data class Loading(val path: String) : EngineState

  data class Loaded(val path: String, val info: ModelInfo) : EngineState

  data class Generating(val path: String, val info: ModelInfo) : EngineState

  /** [problem] is set when a file was refused for its header, so the app can say why in its own language. */
  data class Failed(val path: String, val message: String, val problem: GgufProblem? = null, val projector: Boolean = false) : EngineState
}

/**
 * The app talks to inference only through this interface so it can be faked in tests.
 *
 * All native work runs on one dedicated thread inside the implementation; callers may use
 * any dispatcher.
 */
interface InferenceEngine {
  val state: StateFlow<EngineState>

  /** Loads a GGUF model, unloading the previous one first. */
  suspend fun load(path: String, params: LoadParams = LoadParams()): ModelInfo

  suspend fun unload()

  /**
   * Formats [messages] with the model's own chat template (llama.cpp `common_chat`), runs
   * generation and emits parsed snapshots. Reuses the KV cache for the longest common token
   * prefix with the previous call, so switching conversations never leaks state.
   * Cancelling the collector, or calling [stop], ends generation promptly.
   *
   * @param cacheKey identifies the conversation (e.g. its id). When the engine switches to
   *   another key, the KV cache of the previous one is saved to disk and this one's is restored
   *   if present (prompt cache), so returning to a long chat doesn't re-process its history.
   */
  fun chat(
    messages: List<ChatMessage>,
    sampling: SamplingParams = SamplingParams(),
    enableThinking: Boolean = true,
    cacheKey: String? = null,
  ): Flow<GenerationEvent>

  /**
   * Tokens [text] takes with the loaded model's tokenizer (as user input: no special tokens), or
   * null when it can't be asked now: no model is loaded, or it is generating.
   */
  suspend fun countTokens(text: String): Int? = null

  /** Requests the running generation to stop; thread-safe, returns immediately. */
  fun stop()

  /** llama-bench style pp/tg measurement on the loaded model. */
  suspend fun bench(pp: Int = 512, tg: Int = 128, repetitions: Int = 3): BenchResult
}
