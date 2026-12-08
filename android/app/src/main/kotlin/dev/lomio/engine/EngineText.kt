package dev.lomio.engine

import dev.lomio.data.settings.AppSettings
import dev.lomio.llama.GgufProblem

/**
 * User-facing messages from the engine layer, which has no Android resources. The app fills
 * them from string resources (AppContainer); the English defaults keep plain JVM tests simple.
 */
data class EngineText(
  val loadModelFirst: String = "Load a model first",
  val generationStopped: String = "Generation stopped",
  val generationFailed: String = "Generation failed",
  val modelNotFound: String = "Model not found",
  /** Takes the model's name. */
  val notDownloaded: (String) -> String = { "$it is not downloaded" },
  val loadFailed: String = "Failed to load model",
  /** Why a model file was refused before native code opened it; true: it was the image (vision) file. */
  val invalidModel: (GgufProblem, Boolean) -> String = { problem, _ -> problem.message },
  /** Takes the model's name. Its vision projector was downloaded with it and is gone now. */
  val projectorMissing: (String) -> String = { "$it: its image (vision) file is missing. Delete the model and download it again." },
  /** The global system prompt while the user has never edited it (localized default). */
  val defaultSystemPrompt: String = AppSettings.DEFAULT_SYSTEM_PROMPT,
  val gpuCrashNotice: String = "The app closed while loading a model on the GPU, so GPU acceleration was turned off.",
  /** Takes the reason the GPU could not be used. */
  val gpuFallbackNotice: (String) -> String = { "GPU acceleration isn't working ($it). Running on the CPU." },
)
