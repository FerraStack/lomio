package dev.lomio.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.lomio.domain.GenerationSettings
import dev.lomio.domain.LoadSettings
import dev.lomio.domain.SettingsJson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

enum class ThemeMode { SYSTEM, LIGHT, DARK }

enum class Palette { LAGOON, IRIS, EMBER, GROVE }

data class AppSettings(
  val theme: ThemeMode = ThemeMode.SYSTEM,
  val dynamicColor: Boolean = true,
  val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
  val showStats: Boolean = true,
  val keepScreenOn: Boolean = true,
  val autoLoadLastModel: Boolean = true,
  /** Unload the model after this many minutes in the background; 0 = never. */
  val unloadAfterMinutes: Int = 10,
  val lastModelId: String? = null,
  /** Set once the first-run screens were finished or skipped. */
  val onboardingDone: Boolean = false,
  /** Kept in memory in plain text; stored only encrypted (see [SecretBox]). */
  val hfToken: String = "",
  val generation: GenerationSettings = GenerationSettings.DEFAULTS,
  val load: LoadSettings = LoadSettings(nCtx = 4096, nThreads = 0, nBatch = 512, useMmap = true),
  /** Experimental: offload layers to the GPU (OpenCL, Adreno). Off by default. */
  val gpuEnabled: Boolean = false,
  /** Layers to offload when [gpuEnabled]; 99 = all of them for any phone-sized model. */
  val gpuLayers: Int = 99,
  val palette: Palette = Palette.LAGOON,
  val blackBackground: Boolean = false,
  val editorAccess: Boolean = false,
  /** Only the last conversation explicitly linked by the editor can be resumed there. */
  internal val editorLink: String? = null,
) {
  companion object {
    const val DEFAULT_SYSTEM_PROMPT = "You are a helpful, concise assistant."
  }
}

class SettingsRepository(
  private val store: DataStore<Preferences>,
  private val secrets: SecretBox = KeystoreSecretBox(),
) {
  /** Last decrypted token, so every settings emission doesn't hit the Keystore. */
  @Volatile private var opened: Pair<String, String>? = null

  private fun openToken(sealed: String): String =
    opened?.takeIf { it.first == sealed }?.second
      ?: (secrets.open(sealed) ?: "").also { opened = sealed to it }

  /** Re-writes a token stored in plain text by an older version as ciphertext (issue #5). */
  suspend fun migrateSecrets() {
    if (store.data.first()[HF_TOKEN] != null) update { it }
  }

  val settings: Flow<AppSettings> = store.data.map(::fromPrefs)

  suspend fun current(): AppSettings = settings.first()

  suspend fun update(transform: (AppSettings) -> AppSettings) {
    store.edit { prefs ->
      val next = transform(fromPrefs(prefs))
      prefs[THEME] = next.theme.name
      prefs[DYNAMIC_COLOR] = next.dynamicColor
      prefs[PALETTE] = next.palette.name
      prefs[BLACK_BACKGROUND] = next.blackBackground
      prefs[EDITOR_ACCESS] = next.editorAccess
      if (next.editorAccess && next.editorLink != null) prefs[EDITOR_LINK] = next.editorLink else prefs.remove(EDITOR_LINK)
      prefs[SYSTEM_PROMPT] = next.systemPrompt
      prefs[SHOW_STATS] = next.showStats
      prefs[KEEP_SCREEN_ON] = next.keepScreenOn
      prefs[AUTO_LOAD] = next.autoLoadLastModel
      prefs[UNLOAD_AFTER] = next.unloadAfterMinutes
      if (next.lastModelId != null) prefs[LAST_MODEL] = next.lastModelId else prefs.remove(LAST_MODEL)
      prefs[ONBOARDING_DONE] = next.onboardingDone
      prefs.remove(HF_TOKEN) // legacy plaintext
      val sealed = prefs[HF_TOKEN_SEALED]
      when {
        next.hfToken.isBlank() -> prefs.remove(HF_TOKEN_SEALED)
        sealed != null && openToken(sealed) == next.hfToken -> Unit // unchanged: keep the ciphertext
        else -> prefs[HF_TOKEN_SEALED] = secrets.seal(next.hfToken).also { opened = it to next.hfToken }
      }
      prefs[GENERATION] = SettingsJson.encodeGen(next.generation)!!
      prefs[LOAD] = SettingsJson.encodeLoad(next.load)!!
      prefs[GPU_ENABLED] = next.gpuEnabled
      prefs[GPU_LAYERS] = next.gpuLayers
    }
  }

  private fun fromPrefs(p: Preferences): AppSettings {
    val d = AppSettings()
    return AppSettings(
      theme = p[THEME]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: d.theme,
      dynamicColor = p[DYNAMIC_COLOR] ?: d.dynamicColor,
      palette = Palette.entries.firstOrNull { it.name == p[PALETTE] } ?: d.palette,
      blackBackground = p[BLACK_BACKGROUND] ?: d.blackBackground,
      editorAccess = p[EDITOR_ACCESS] ?: false,
      editorLink = p[EDITOR_LINK]?.takeIf { p[EDITOR_ACCESS] == true },
      systemPrompt = p[SYSTEM_PROMPT] ?: d.systemPrompt,
      showStats = p[SHOW_STATS] ?: d.showStats,
      keepScreenOn = p[KEEP_SCREEN_ON] ?: d.keepScreenOn,
      autoLoadLastModel = p[AUTO_LOAD] ?: d.autoLoadLastModel,
      unloadAfterMinutes = p[UNLOAD_AFTER] ?: d.unloadAfterMinutes,
      lastModelId = p[LAST_MODEL],
      onboardingDone = p[ONBOARDING_DONE] ?: d.onboardingDone,
      hfToken = p[HF_TOKEN_SEALED]?.let(::openToken) ?: p[HF_TOKEN] ?: d.hfToken,
      generation = d.generation.overlay(SettingsJson.decodeGen(p[GENERATION])),
      load = d.load.overlay(SettingsJson.decodeLoad(p[LOAD])),
      gpuEnabled = p[GPU_ENABLED] ?: d.gpuEnabled,
      gpuLayers = p[GPU_LAYERS] ?: d.gpuLayers,
    )
  }

  private companion object {
    val THEME = stringPreferencesKey("theme")
    val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
    val PALETTE = stringPreferencesKey("palette")
    val BLACK_BACKGROUND = booleanPreferencesKey("black_background")
    val EDITOR_ACCESS = booleanPreferencesKey("ferride_access")
    val EDITOR_LINK = stringPreferencesKey("ferride_link")
    val SYSTEM_PROMPT = stringPreferencesKey("system_prompt")
    val SHOW_STATS = booleanPreferencesKey("show_stats")
    val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
    val AUTO_LOAD = booleanPreferencesKey("auto_load_last_model")
    val UNLOAD_AFTER = intPreferencesKey("unload_after_minutes")
    val LAST_MODEL = stringPreferencesKey("last_model_id")
    val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
    /** Plain text, written by versions before the Keystore change; migrated on start. */
    val HF_TOKEN = stringPreferencesKey("hf_token")
    val HF_TOKEN_SEALED = stringPreferencesKey("hf_token_sealed")
    val GENERATION = stringPreferencesKey("generation_json")
    val LOAD = stringPreferencesKey("load_json")
    val GPU_ENABLED = booleanPreferencesKey("gpu_enabled")
    val GPU_LAYERS = intPreferencesKey("gpu_layers")
  }
}
