package dev.lomio.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import dev.lomio.ui.components.AdaptiveDrawerScaffold
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.LaunchedEffect
import android.widget.Toast
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.core.content.ContextCompat
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.saveable.rememberSaveable
import dev.lomio.AppContainer
import dev.lomio.launch.LaunchAction
import dev.lomio.BuildConfig
import dev.lomio.domain.Fit
import dev.lomio.domain.GpuSupport
import dev.lomio.engine.PendingLoad
import dev.lomio.ui.components.Format
import dev.lomio.ui.about.AboutScreen
import dev.lomio.ui.bench.BenchmarkScreen
import dev.lomio.ui.chat.ChatActions
import dev.lomio.ui.chat.rememberComposerDraft
import dev.lomio.ui.chat.ChatScreen
import dev.lomio.ui.chat.ChatUiState
import dev.lomio.ui.chat.ChatViewModel
import dev.lomio.ui.drawer.Destination
import dev.lomio.ui.drawer.DrawerActions
import dev.lomio.ui.drawer.DrawerContent
import dev.lomio.data.TextFileSource
import dev.lomio.data.hf.HfSort
import dev.lomio.data.transfer.HubModel
import dev.lomio.data.transfer.PocketPalModels
import dev.lomio.ui.models.PocketPalImport
import dev.lomio.ui.models.HfSearchScreen
import dev.lomio.ui.models.HfUiState
import dev.lomio.ui.models.ModelsActions
import dev.lomio.ui.models.ModelSettingsActions
import dev.lomio.ui.models.ModelSettingsScreen
import dev.lomio.ui.models.ModelSettingsViewModel
import dev.lomio.ui.models.ModelsScreen
import dev.lomio.ui.models.ModelsViewModel
import dev.lomio.ui.settings.ApiServerActions
import dev.lomio.ui.settings.ApiServerViewModel
import dev.lomio.ui.settings.SettingsScreen
import dev.lomio.ui.search.SearchActions
import dev.lomio.ui.search.SearchScreen
import dev.lomio.ui.search.SearchViewModel
import dev.lomio.ui.storage.StorageActions
import dev.lomio.ui.storage.StorageScreen
import dev.lomio.ui.storage.StorageViewModel
import dev.lomio.ui.onboarding.OnboardingActions
import dev.lomio.ui.onboarding.OnboardingScreen
import dev.lomio.ui.onboarding.OnboardingStep
import dev.lomio.ui.onboarding.OnboardingViewModel
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import dev.lomio.R
import dev.lomio.ui.components.ExportErrorDialog

/** Test tag of the area every screen is laid out in (inside the keyboard padding). */
const val ROUTE_VIEWPORT_TAG = "route_viewport"

/** Screens on the back stack. The chat screen shows whichever conversation ChatViewModel has open. */
enum class Screen { CHAT, SEARCH, MODELS, HF_SEARCH, MODEL_SETTINGS, SETTINGS, BENCHMARK, ABOUT, STORAGE }

private fun Screen.destination() =
  when (this) {
    Screen.CHAT, Screen.SEARCH -> Destination.CHAT
    Screen.MODELS, Screen.HF_SEARCH, Screen.MODEL_SETTINGS -> Destination.MODELS
    Screen.SETTINGS -> Destination.SETTINGS
    Screen.BENCHMARK -> Destination.BENCHMARK
    Screen.ABOUT -> Destination.ABOUT
    Screen.STORAGE -> Destination.MODELS
  }

/**
 * What a restored Hugging Face route must reload because its view model came back empty. The
 * search the user had typed (query and sort) comes back with it, so Back from a restored repo
 * lands on the same list and not on the default Trending one.
 */
internal sealed interface HfRestore {
  data object None : HfRestore

  data class Search(val query: String, val sort: HfSort) : HfRestore

  data class Repo(val repo: String, val query: String, val sort: HfSort) : HfRestore
}

internal fun hfRestorePlan(
  screen: Screen,
  state: HfUiState,
  savedRepo: String?,
  savedQuery: String = "",
  savedSort: HfSort = HfSort.TRENDING,
): HfRestore =
  when {
    screen != Screen.HF_SEARCH -> HfRestore.None
    state.repo != null || state.results.isNotEmpty() -> HfRestore.None
    savedRepo != null -> HfRestore.Repo(savedRepo, savedQuery, savedSort)
    else -> HfRestore.Search(savedQuery, savedSort)
  }

/** What the root draws: [LOADING] while the stored settings and model list are still being read. */
internal enum class RootPhase { LOADING, ONBOARDING, APP }

/** First run (onboarding): no models yet and not finished; it stays up while its own download runs. */
internal fun rootPhase(onboardingDone: Boolean?, hasModels: Boolean?, onboardingStarted: Boolean): RootPhase =
  when {
    onboardingDone == null -> RootPhase.LOADING
    onboardingDone -> RootPhase.APP
    hasModels == null -> RootPhase.LOADING
    !hasModels || onboardingStarted -> RootPhase.ONBOARDING
    else -> RootPhase.APP
  }

/**
 * The chat state to draw in [phase]. The exit notice is held back until the app is known to stay on
 * its screens: drawing it marks it handled, and the chat drawn while loading may give way to onboarding.
 */
internal fun ChatUiState.drawnIn(phase: RootPhase): ChatUiState = if (phase == RootPhase.APP) this else copy(exitNotice = null)

@Composable
fun LomioRoot(
  container: AppContainer,
  settingsVm: SettingsViewModel,
  /** From a launcher shortcut or the Quick Settings tile; [onLaunchHandled] clears it. */
  launch: LaunchAction? = null,
  onLaunchHandled: () -> Unit = {},
) {
  val chatVm: ChatViewModel = viewModel { ChatViewModel(container, createSavedStateHandle()) }
  val composerDraft = rememberComposerDraft()
  val modelsVm: ModelsViewModel = viewModel { ModelsViewModel(container.modelsDeps) }
  val drawerVm: DrawerViewModel = viewModel { DrawerViewModel(container) }
  val benchVm: BenchViewModel = viewModel { BenchViewModel(container) }
  val searchVm: SearchViewModel = viewModel { SearchViewModel(container) }
  val transferVm: TransferViewModel = viewModel { TransferViewModel(container.archive) { container.text } }

  // Saved: a rotation or a font-size change must not throw the user back to the chat.
  val backStack = rememberSaveable(saver = BackStackSaver) { mutableStateListOf(Screen.CHAT) }
  var settingsModelId by rememberSaveable { mutableStateOf<String?>(null) }
  val screen = backStack.lastOrNull() ?: Screen.CHAT
  // The open Hugging Face repo and its search are saved here and reloaded after process death.
  val hfRoute = rememberHfRoute(modelsVm.browser, screen)
  var requestedFile by rememberSaveable { mutableStateOf<String?>(null) }
  val drawer = rememberDrawerState(DrawerValue.Closed)
  val scope = rememberCoroutineScope()
  val context = LocalContext.current

  fun navigate(to: Screen) {
    if (to == Screen.CHAT) {
      backStack.clear()
      backStack.add(Screen.CHAT)
    } else {
      backStack.removeAll { it == to }
      backStack.add(to)
    }
  }
  fun openDrawer() = scope.launch { drawer.open() }
  fun openModelSettings(id: String) {
    settingsModelId = id
    navigate(Screen.MODEL_SETTINGS)
  }

  var sharedPal by rememberSaveable { mutableStateOf<Uri?>(null) }
  fun lookupModel(target: HubModel) {
    sharedPal = null
    requestedFile = target.file?.let { "${target.repo}/$it" }
    hfRoute.openRepo(target.repo)
    navigate(Screen.HF_SEARCH)
  }

  var focusComposer by remember { mutableIntStateOf(0) }
  LaunchedEffect(launch) {
    if (launch == null) return@LaunchedEffect
    sharedPal = null
    when (launch) {
      is LaunchAction.NewChat -> {
        // A Pal export is a model lookup, not chat text. Do not close the current chat,
        // persist its prompts or caption, or contact the Hub before the user chooses.
        val shared = launch.shared
        if (shared?.jsonFile == true && shared.file != null &&
          PocketPalModels.isExportName(TextFileSource.displayName(context.contentResolver, shared.file))
        ) {
          sharedPal = shared.file
          drawer.close()
          onLaunchHandled()
          return@LaunchedEffect
        }
        if (shared != null) chatVm.receiveShare(shared.text, shared.truncated, shared.image, shared.file) else chatVm.open(null)
        if (launch.ask) focusComposer++
      }
      // A pinned shortcut can outlive its chat: fall back to a new one.
      is LaunchAction.OpenChat -> chatVm.open(launch.conversationId.takeIf { container.chats.conversation(it) != null })
    }
    navigate(Screen.CHAT)
    drawer.close()
    onLaunchHandled()
  }

  BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
  BackHandler(enabled = !drawer.isOpen && backStack.size > 1) {
    if (screen == Screen.HF_SEARCH && hfRoute.back()) return@BackHandler
    backStack.popScreen()
  }

  val onboardingVm: OnboardingViewModel = viewModel { OnboardingViewModel(container) }
  val chatState by chatVm.state.collectAsStateWithLifecycle()
  val pendingLoad by container.modelManager.pendingConfirmation.collectAsStateWithLifecycle()
  pendingLoad?.let { p ->
    MemoryWarningDialog(
      p,
      onConfirm = { scope.launch { container.modelManager.confirmPending() } },
      onDismiss = container.modelManager::dismissPending,
    )
  }
  val settings by settingsVm.settings.collectAsStateWithLifecycle()

  // Keep the screen awake while generating (RESEARCH.md §9.1).
  val view = LocalView.current
  val keepOn = chatState.isGenerating && settings?.keepScreenOn != false
  DisposableEffect(keepOn) {
    view.keepScreenOn = keepOn
    onDispose { view.keepScreenOn = false }
  }

  dev.lomio.ui.models.ModelExportHost(modelsVm.export)
  val importLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      uri?.let { modelsVm.import(it) }
    }
  // Export / import via the system file picker (SAF).
  val exportJsonLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.JSON.mime)) { uri ->
      val r = transferVm.pending
      transferVm.pending = null
      if (uri != null && r != null) transferVm.export(context.contentResolver, uri, r)
    }
  val exportMarkdownLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.MARKDOWN.mime)) { uri ->
      val r = transferVm.pending
      transferVm.pending = null
      if (uri != null && r != null) transferVm.export(context.contentResolver, uri, r)
    }
  val importChatsLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      uri?.let { transferVm.import(context.contentResolver, it) }
    }
  fun startExport(request: ExportRequest) {
    transferVm.pending = request
    when (request.format) {
      ExportFormat.JSON -> exportJsonLauncher.launch(request.fileName)
      ExportFormat.MARKDOWN -> exportMarkdownLauncher.launch(request.fileName)
    }
  }
  LaunchedEffect(transferVm) {
    // Long: an import result can be a whole sentence.
    transferVm.messages.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
  }
  val exportError by transferVm.exportError.collectAsStateWithLifecycle()
  exportError?.let { ExportErrorDialog(it, onDismiss = transferVm::dismissExportError) }

  val notificationPermission =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

  // Already granted: don't launch the system dialog. In instrumentation tests that dialog is
  // an empty activity which stops MainActivity while the API server is being switched off.
  fun askNotificationPermission() {
    if (Build.VERSION.SDK_INT < 33) return
    if (
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
    ) {
      return
    }
    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
  }

  val allModels by container.models.observeModels().collectAsStateWithLifecycle(initialValue = null)
  val onboardingStarted by onboardingVm.started.collectAsStateWithLifecycle()
  val phase = rootPhase(settings?.onboardingDone, allModels?.isNotEmpty(), onboardingStarted)
  if (phase == RootPhase.ONBOARDING) {
    val state by onboardingVm.state.collectAsStateWithLifecycle()
    // Onboarding ends on the chat as it is: a share that opened the app before it (its draft is in
    // the chat view model) must still be there, once, so this never opens another chat.
    val done = { navigate(Screen.CHAT) }
    if (state.step != OnboardingStep.WELCOME) BackHandler { onboardingVm.back() }
    OnboardingScreen(
      state = state,
      actions =
        OnboardingActions(
          onNext = onboardingVm::next,
          onBack = onboardingVm::back,
          onSelect = onboardingVm::select,
          onDownload = {
            askNotificationPermission()
            onboardingVm.download()
          },
          onRetry = { onboardingVm.retry() },
          onStartChat = { onboardingVm.startChat(done) },
          onSkip = { onboardingVm.finish(done) },
        ),
    )
    return
  }

  // Defer a first-launch share until onboarding is complete. Cancel returns to the existing screen.
  val pal = sharedPal
  if (pal != null && phase == RootPhase.APP) {
    PocketPalImport(
      sharedFile = pal,
      onGguf = {
        sharedPal = null
        navigate(Screen.MODELS)
        importLauncher.launch(arrayOf("application/octet-stream", "*/*"))
      },
      onLookup = ::lookupModel,
      onClose = { sharedPal = null },
    )
    return
  }

  AdaptiveDrawerScaffold(
    drawerState = drawer,
    gesturesEnabled = screen != Screen.HF_SEARCH,
    drawerContent = {
      val query by drawerVm.query.collectAsStateWithLifecycle()
      val history by drawerVm.history.collectAsStateWithLifecycle()
      DrawerContent(
        current = screen.destination(),
        currentChatId = chatState.conversationId,
        query = query,
        history = history,
        actions =
          DrawerActions(
            onNewChat = {
              chatVm.open(null)
              navigate(Screen.CHAT)
              scope.launch { drawer.close() }
            },
            onNavigate = { d ->
              navigate(
                when (d) {
                  Destination.CHAT -> Screen.CHAT
                  Destination.MODELS -> Screen.MODELS
                  Destination.BENCHMARK -> Screen.BENCHMARK
                  Destination.SETTINGS -> Screen.SETTINGS
                  Destination.ABOUT -> Screen.ABOUT
                }
              )
              scope.launch { drawer.close() }
            },
            onOpenChat = { id ->
              chatVm.open(id)
              navigate(Screen.CHAT)
              scope.launch { drawer.close() }
            },
            onSearch = drawerVm::search,
            onPin = { id, p -> drawerVm.pin(id, p) },
            onRename = { id, t -> drawerVm.rename(id, t) },
            onDelete = { id ->
              if (id == chatState.conversationId) chatVm.open(null)
              drawerVm.delete(id)
            },
            onExport = { id, title, format -> startExport(ExportRequest(listOf(id), format, title)) },
            onOpenSearch = { q ->
              searchVm.setQuery(q.trim())
              navigate(Screen.SEARCH)
              scope.launch { drawer.close() }
            },
          ),
      )
    },
  ) {
    // With edge-to-edge the window no longer resizes for the keyboard: every screen (search
    // fields, settings text fields, ...) must make room for it itself.
    Box(Modifier.fillMaxSize().then(if (screen == Screen.CHAT) Modifier else Modifier.imePadding())) {
    // The area a screen gets: the tests measure it against the real keyboard.
    Box(Modifier.fillMaxSize().testTag(ROUTE_VIEWPORT_TAG)) {
    when (screen) {
      Screen.CHAT ->
        ChatScreen(
          state = chatState.drawnIn(phase),
          composer = composerDraft,
          focusComposer = focusComposer,
          actions =
            ChatActions(
              onOpenDrawer = { openDrawer() },
              onSend = { chatVm.send(it) },
              onAttach = chatVm::attach,
              onAttachFiles = chatVm::attachFiles,
              onRemoveFile = chatVm::removeFile,
              onCancelReadingFiles = chatVm::cancelReadingFiles,
              onRemoveAttachment = chatVm::removeAttachment,
              onStop = chatVm::stop,
              onLoadModel = { chatVm.loadModel(it) },
              onManageModels = { navigate(Screen.MODELS) },
              onRegenerate = { chatVm.regenerate(it) },
              onShare = { share(context, it) },
              onDeleteMessage = chatVm::deleteMessage,
              onStepVersion = chatVm::stepVersion,
              onSummarize = chatVm::summarize,
              onCopy = { copy(context, it) },
              onEdit = chatVm::edit,
              onToggleThinking = chatVm::toggleThinking,
              onRename = { id, title -> chatVm.rename(id, title) },
              onSetSystemPrompt = { id, prompt -> chatVm.setSystemPrompt(id, prompt) },
              onSetGeneration = { chatVm.setGenerationOverride(it) },
              onSaveGenerationAsModelDefault = chatVm::saveGenerationAsModelDefault,
              onOpenModelSettings = { container.modelManager.activeModelId.value?.let(::openModelSettings) },
              onExport = { format ->
                chatState.conversationId?.let { startExport(ExportRequest(listOf(it), format, chatState.title)) }
              },
              onNewChat = { chatVm.open(null) },
              onDelete = chatVm::delete,
              onDismissCrash = chatVm::dismissCrash,
              onDismissGpuNotice = chatVm::dismissGpuNotice,
              onDismissExitNotice = chatVm::dismissExitNotice,
              onExitNoticeShown = chatVm::exitNoticeShown,
              onDismissLoadError = chatVm::dismissLoadError,
              onErrorShown = chatVm::errorShown,
              onScrolledToMessage = chatVm::scrolledToMessage,
            ),
        )
      Screen.SEARCH -> {
        val state by searchVm.state.collectAsStateWithLifecycle()
        SearchScreen(
          state = state,
          actions =
            SearchActions(
              onBack = { backStack.popScreen() },
              onQuery = searchVm::setQuery,
              onOpen = { r ->
                chatVm.openAt(r.conversationId, r.messageId)
                navigate(Screen.CHAT)
              },
            ),
        )
      }
      Screen.MODELS -> {
        val state by modelsVm.state.collectAsStateWithLifecycle()
        ModelsScreen(
          state = state,
          actions =
            ModelsActions(
              onOpenDrawer = { openDrawer() },
              onSearchHf = {
                requestedFile = null
                hfRoute.back()
                hfRoute.startSearch()
                navigate(Screen.HF_SEARCH)
              },
              onPocketPal = ::lookupModel,
              onOpenRepo = { repo ->
                requestedFile = null
                hfRoute.openRepo(repo)
                navigate(Screen.HF_SEARCH)
              },
              onDownloadRecommended = {
                askNotificationPermission()
                modelsVm.downloadRecommended(it)
              },
              onImport = { importLauncher.launch(arrayOf("application/octet-stream", "*/*")) },
              onLoad = { modelsVm.load(it) },
              onUnload = { modelsVm.unload() },
              onDelete = { modelsVm.delete(it) },
              onExport = modelsVm.export::open,
              onPause = { modelsVm.pause(it) },
              onResume = { modelsVm.resume(it) },
              onSettings = ::openModelSettings,
              onMessageShown = modelsVm::messageShown,
              onStorage = { navigate(Screen.STORAGE) },
            ),
        )
      }
      Screen.HF_SEARCH -> {
        val state by hfRoute.state.collectAsStateWithLifecycle()
        HfSearchScreen(
          state = state.copy(requested = state.repo?.let { repo ->
            requestedFile?.takeIf { it.startsWith("$repo/") }?.removePrefix("$repo/")
          }),
          actions =
            hfRoute.actions(
              onExit = { backStack.popScreen() },
              onDownload = {
                askNotificationPermission()
                modelsVm.download(it)
              },
            ),
        )
      }
      Screen.MODEL_SETTINGS ->
        settingsModelId?.let { id ->
          val vm: ModelSettingsViewModel = viewModel(key = "model-settings-$id") { ModelSettingsViewModel(container, id) }
          val state by vm.state.collectAsStateWithLifecycle()
          ModelSettingsScreen(
            state = state,
            actions =
              ModelSettingsActions(
                onBack = { backStack.popScreen() },
                onRename = vm::rename,
                onSystemPrompt = { vm.setSystemPrompt(it) },
                onGen = { vm.setGeneration(it) },
                onLoad = { vm.setLoad(it) },
                onTemplateMode = vm::setTemplateMode,
                onPreset = vm::setPreset,
                onCustomTemplate = vm::setCustomTemplate,
                onReload = { vm.reload() },
                onReset = { vm.reset() },
              ),
          )
        }
      Screen.SETTINGS ->
        settings?.let { s ->
          val tokenCheck by settingsVm.tokenCheck.collectAsStateWithLifecycle()
          val apiVm: ApiServerViewModel = viewModel { ApiServerViewModel(container) }
          val api by apiVm.state.collectAsStateWithLifecycle()
          SettingsScreen(
            settings = s,
            onChange = { settingsVm.update(it) },
            onOpenDrawer = { openDrawer() },
            tokenCheck = tokenCheck,
            onTestToken = { settingsVm.testToken() },
            gpu = remember { GpuSupport.detect() },
            onExportAll = { startExport(ExportRequest(null, it)) },
            onImport = { importChatsLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
            apiServer = api,
            apiServerActions =
              ApiServerActions(
                onEnabled = { on ->
                  // The server's ongoing notification (with its Stop button) needs this on 13+.
                  if (on) askNotificationPermission()
                  apiVm.setEnabled(on)
                },
                onPort = { apiVm.setPort(it) },
                onLan = { apiVm.setLan(it) },
                onNewKey = { apiVm.newKey() },
                onRequireKeyLocal = { apiVm.setRequireKeyLocal(it) },
              ),
          )
        }
      Screen.BENCHMARK -> {
        val state by benchVm.state.collectAsStateWithLifecycle()
        BenchmarkScreen(state, onOpenDrawer = { openDrawer() }, onProfile = benchVm::setProfile, onRun = { benchVm.run() })
      }
      Screen.ABOUT -> AboutScreen(BuildConfig.VERSION_NAME, onOpenDrawer = { openDrawer() })
      Screen.STORAGE -> {
        val storageVm: StorageViewModel = viewModel { StorageViewModel(container) }
        val state by storageVm.state.collectAsStateWithLifecycle()
        StorageScreen(
          state = state,
          actions =
            StorageActions(
              onBack = { backStack.popScreen() },
              onDelete = storageVm::delete,
              onClearCache = { storageVm.clearCache() },
              onClearChatCaches = { storageVm.clearChatCaches() },
              onRemoveLeftovers = { storageVm.removeLeftovers() },
              onMessageShown = storageVm::messageShown,
            ),
        )
      }
    }
    }
    }
  }
}

/** Confirmation before loading a model that is tight on, or over, the memory budget. */
@Composable
fun MemoryWarningDialog(p: PendingLoad, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  val need = Format.bytes(p.estimate.totalBytes)
  val avail = Format.bytes(p.memory.availableBytes)
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(if (p.fit == Fit.WONT_FIT) R.string.memory_wont_fit_title else R.string.memory_tight_title)) },
    text = {
      Text(
        stringResource(R.string.memory_needs, p.modelName, need, avail) + " " +
          stringResource(if (p.fit == Fit.WONT_FIT) R.string.memory_wont_fit_body else R.string.memory_tight_body)
      )
    },
    confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.memory_load_anyway)) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
  )
}

private fun share(context: Context, text: String) {
  val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
  context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

private fun copy(context: Context, text: String) {
  context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Lomio", text))
}
