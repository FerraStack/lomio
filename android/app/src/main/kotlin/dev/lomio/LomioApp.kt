package dev.lomio

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.lomio.launch.Shortcuts
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class LomioApp : Application() {
  lateinit var container: AppContainer
    private set

  override fun onCreate() {
    super.onCreate()
    container = AppContainer(this)
    // Runs for every process start, including WorkManager starting us for a download:
    // no model loading here (it costs gigabytes of RAM).
    container.modelManager.onProcessStart()
    container.scope.launch {
      container.chats.recoverInterrupted()
      container.settings.migrateSecrets()
      container.modelManager.handleGpuCrash()
      // Prompt caches of deleted chats.
      runCatching { container.promptCache.retainOnly(container.db.conversations().allIds().toSet()) }
      // Images of deleted chats (and never-sent drafts) are removed here.
      runCatching { container.attachments.sweep(container.chats.referencedAttachments()) }
      runCatching { container.textDrafts.sweep() }
      container.settings.settings.map { it.hfToken }.distinctUntilChanged().collect {
        container.setHfToken(it)
      }
    }
    // Keep the launcher's "continue your last chat" shortcut current.
    container.scope.launch {
      container.chats
        .observeHistory("")
        .map { Shortcuts.lastChat(it) }
        .distinctUntilChanged { a, b -> a?.id == b?.id && a?.title == b?.title }
        .collect { runCatching { Shortcuts.publishLastChat(this@LomioApp, it) } }
    }
    ProcessLifecycleOwner.get().lifecycle.addObserver(ForegroundObserver(container))
  }

  /** Auto-loads on the first foreground; unloads after N minutes in the background. */
  private class ForegroundObserver(private val c: AppContainer) : DefaultLifecycleObserver {
    private var unloadJob: Job? = null

    override fun onStart(owner: LifecycleOwner) {
      unloadJob?.cancel()
      unloadJob = null
      // Only here, not in onCreate: a download can start the process with nobody to read the notice.
      c.scope.launch { c.exitNotices.checkOnce() }
      c.scope.launch { c.modelManager.onFirstForeground() }
      // The API server's switch survives restarts; its service may only start from the foreground.
      c.scope.launch { c.apiServer.resumeIfEnabled() }
    }

    override fun onStop(owner: LifecycleOwner) {
      unloadJob?.cancel()
      unloadJob =
        c.scope.launch {
          val minutes = c.settings.current().unloadAfterMinutes
          if (minutes <= 0) return@launch
          delay(minutes * 60_000L)
          // Never cut off a reply that is still being written in the background.
          while (c.chatService.isBusy || c.editorGenerating) delay(30_000)
          // The local API server serves the loaded model; keep it while the server runs.
          if (c.apiServer.isRunning) return@launch
          if (c.modelManager.activeModelId.value != null) c.modelManager.unload()
        }
    }
  }
}
