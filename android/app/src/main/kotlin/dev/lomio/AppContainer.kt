package dev.lomio

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import dev.lomio.data.AttachmentStore
import dev.lomio.api.ApiServer
import dev.lomio.api.ApiServerController
import dev.lomio.api.ApiServerSettingsRepository
import dev.lomio.api.EngineApiBackend
import dev.lomio.data.ChatRepository
import dev.lomio.data.transfer.ChatArchive
import dev.lomio.data.AndroidExitInfoSource
import dev.lomio.data.GgufReader
import dev.lomio.data.ModelRepository
import dev.lomio.data.StorageRepository
import dev.lomio.data.TextDraftStore
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.download.DownloadDeps
import dev.lomio.data.download.DownloadGate
import dev.lomio.data.download.DownloadScheduler
import dev.lomio.data.download.ResumableDownloader
import dev.lomio.data.hf.HfClient
import dev.lomio.data.settings.SettingsRepository
import dev.lomio.domain.CrashGuard
import dev.lomio.domain.ExitNoticeController
import dev.lomio.engine.AndroidMemoryProvider
import dev.lomio.engine.ChatService
import dev.lomio.engine.LoadOutcome
import dev.lomio.engine.ModelManager
import dev.lomio.llama.Gguf
import dev.lomio.llama.InferenceEngine
import dev.lomio.llama.LlamaEngine
import dev.lomio.llama.PromptCache
import dev.lomio.ui.models.ModelsDeps
import dev.lomio.ui.models.RecommendedCatalog
import dev.lomio.ui.models.RecommendedModel
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import android.content.res.Resources
import dev.lomio.engine.EngineText
import dev.lomio.engine.localized

private val Context.dataStore by preferencesDataStore(name = "settings")
private val Context.apiServerStore by preferencesDataStore(name = "api_server")

/** Manual DI: one instance per process, created by [LomioApp]. */
class AppContainer(context: Context) : DownloadDeps {
  val appContext: Context = context.applicationContext

  /** Strings for code outside Compose (view models, workers, services), in the app's language. */
  override val text: Resources
    get() = appContext.resources

  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  val http: OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(20, TimeUnit.SECONDS)
      .readTimeout(60, TimeUnit.SECONDS)
      .build()

  override val db: LomioDatabase = LomioDatabase.create(appContext)
  override val settings = SettingsRepository(appContext.dataStore)

  @Volatile private var hfToken: String? = null
  override val hfClient = HfClient(http, token = { hfToken })
  override val downloader = ResumableDownloader(http)
  val downloads = DownloadScheduler(appContext)
  override val downloadGate = DownloadGate()

  /** The starter models (assets/recommended_models.json), read once at startup. */
  val recommended: List<RecommendedModel> = RecommendedCatalog.load(appContext)

  override val models = ModelRepository(appContext, db, downloads, GgufReader { Gguf.read(it) })
  val storage =
    StorageRepository(
      modelsDir = { models.modelsDir },
      cacheDirs = { listOfNotNull(appContext.cacheDir, appContext.externalCacheDir) },
      databaseFiles = { listOf("lomio.db", "lomio.db-wal", "lomio.db-shm").map(appContext::getDatabasePath) },
      chatCacheDir = { promptCache.dir },
    )
  val attachments = AttachmentStore(File(appContext.filesDir, "attachments"))
  val chats = ChatRepository(db, attachmentPath = { attachments.file(it).absolutePath })
  /** Unsent text files (sent ones live in the database with their message). */
  val textDrafts = TextDraftStore(File(appContext.filesDir, "text-drafts"))
  val archive = ChatArchive(db)

  /** Per-chat KV caches (in cacheDir: Android may clear them, which only costs speed). */
  val promptCache = PromptCache(File(appContext.cacheDir, "prompt-cache"))
  val engine: InferenceEngine =
    LlamaEngine(
      appContext.applicationInfo.nativeLibraryDir,
      gpuKernelCacheDir = java.io.File(appContext.cacheDir, "opencl-kernels").apply { mkdirs() }.absolutePath,
      promptCache = promptCache,
    )
  val crashGuard = CrashGuard(appContext.getSharedPreferences("crash_guard", Context.MODE_PRIVATE))
  val memory = AndroidMemoryProvider(appContext)

  /** Why the previous process ended (low memory, native crash, ANR); read on the first foreground. */
  val exitNotices =
    ExitNoticeController(appContext.getSharedPreferences("exit_notices", Context.MODE_PRIVATE), AndroidExitInfoSource(appContext))
  private val engineText =
    EngineText(
      loadModelFirst = text.getString(R.string.err_load_first),
      generationStopped = text.getString(R.string.err_generation_stopped),
      generationFailed = text.getString(R.string.message_failed),
      modelNotFound = text.getString(R.string.err_model_not_found),
      notDownloaded = { name -> text.getString(R.string.err_not_downloaded, name) },
      projectorMissing = { name -> text.getString(R.string.err_projector_missing, name) },
      loadFailed = text.getString(R.string.err_load_failed),
      invalidModel = { problem, projector -> problem.localized(text, projector) },
      gpuCrashNotice = text.getString(R.string.gpu_crash_notice),
      gpuFallbackNotice = { reason -> text.getString(R.string.gpu_fallback_notice, reason) },
      defaultSystemPrompt = text.getString(R.string.default_system_prompt),
    )
  val modelManager = ModelManager(engine, models, settings, crashGuard, memory, engineText)
  val chatService = ChatService(engine, modelManager, chats, models, settings, scope, engineText)
  @Volatile internal var editorGenerating = false
  internal val localBackend =
    EngineApiBackend(engine, { modelManager.activeModelId.value }, models, settings, { chatService.isBusy })
  val apiServer =
    ApiServerController(
      appContext,
      ApiServer(localBackend),
      ApiServerSettingsRepository(appContext.apiServerStore),
      scope,
    )

  /** The Models screen's view of the app: the repository, the Hub client, the starter list and the engine's state. */
  val modelsDeps: ModelsDeps =
    object : ModelsDeps {
      override val models get() = this@AppContainer.models
      override val hfClient get() = this@AppContainer.hfClient
      // Coding downloads are optional and never change first-run selection.
      override val recommended = this@AppContainer.recommended + RecommendedCatalog.load(appContext, coding = true)
      override val memory get() = this@AppContainer.memory
      override val text get() = this@AppContainer.text
      override val activeModelId get() = modelManager.activeModelId
      override val engineState get() = modelManager.engineState

      override suspend fun load(modelId: String): LoadOutcome = modelManager.load(modelId)

      override suspend fun unload() {
        modelManager.unload()
      }
    }

  fun setHfToken(token: String?) {
    hfToken = token
  }
}
