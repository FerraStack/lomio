package dev.lomio.ui.models

import android.content.res.Resources
import dev.lomio.data.ModelRepository
import dev.lomio.data.hf.HfClient
import dev.lomio.engine.DeviceMemoryProvider
import dev.lomio.engine.LoadOutcome
import dev.lomio.llama.EngineState
import kotlinx.coroutines.flow.StateFlow

/** What the Models screen's view model needs from the app: [dev.lomio.AppContainer] provides it, tests fake the engine side. */
interface ModelsDeps {
  val models: ModelRepository
  val hfClient: HfClient

  /** The starter models (assets/recommended_models.json). */
  val recommended: List<RecommendedModel>
  val memory: DeviceMemoryProvider

  /** Strings for code outside Compose, in the app's language. */
  val text: Resources
  val activeModelId: StateFlow<String?>
  val engineState: StateFlow<EngineState>

  suspend fun load(modelId: String): LoadOutcome

  suspend fun unload()
}
