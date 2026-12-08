package dev.lomio.ui

import android.content.ContentResolver
import android.content.res.Resources
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.lomio.data.transfer.ArchiveException
import dev.lomio.data.transfer.ArchiveRowTooLargeException
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.lomio.R
import dev.lomio.data.transfer.ChatArchive

enum class ExportFormat(val mime: String, val extension: String, val label: String) {
  MARKDOWN("text/markdown", "md", "Markdown"),
  JSON("application/json", "json", "JSON (can be imported)"),
}

/** What to export; [ids] null = every chat. */
data class ExportRequest(val ids: List<String>?, val format: ExportFormat, val title: String? = null) {
  /** Suggested file name for the system file picker. */
  val fileName: String
    get() {
      val base =
        title?.let { t -> t.replace(Regex("[\\\\/:*?\"<>|\\n\\r]+"), " ").trim().take(60).ifBlank { null } }
          ?: "lomio-chats-${LocalDate.now()}"
      return "$base.${format.extension}"
    }
}

/** Writes exports to, and reads imports from, files the user picked (SAF). */
class TransferViewModel(private val archive: ChatArchive, private val resources: () -> Resources) : ViewModel() {
  /** The export waiting for the file picker; kept here so it survives a rotation. */
  var pending: ExportRequest? = null

  private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

  /** Short results, shown as a toast. */
  val messages: SharedFlow<String> = _messages.asSharedFlow()

  private val _exportError = MutableStateFlow<String?>(null)

  /**
   * Why the last export was refused or failed, shown in a dialog until dismissed: it names a chat and
   * says what to do instead, which a toast cuts off after two lines.
   */
  val exportError: StateFlow<String?> = _exportError.asStateFlow()

  fun dismissExportError() {
    _exportError.value = null
  }

  fun export(resolver: ContentResolver, uri: Uri, request: ExportRequest) =
    viewModelScope.launch {
      val result = runCatching {
        val text =
          try {
            when (request.format) {
              ExportFormat.JSON -> archive.exportJson(request.ids)
              ExportFormat.MARKDOWN -> archive.exportMarkdown(request.ids)
            }
          } catch (e: Exception) {
            // The picker has already created the file, and nothing will be written into it.
            discardIfEmpty(resolver, uri)
            throw e
          }
        withContext(Dispatchers.IO) {
          resolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } ?: error("can't open the file")
        }
      }
      result
        .onSuccess {
          val done = if (request.ids?.size == 1) R.string.transfer_chat_exported else R.string.transfer_chats_exported
          _messages.emit(resources().getString(done))
        }
        .onFailure {
          _exportError.value =
            if (it is ArchiveException) archiveMessage(it) else resources().getString(R.string.transfer_export_failed, it.message.orEmpty())
        }
    }

  /**
   * Best-effort removal of the document at [uri] if it holds no bytes. The picker can also hand back
   * an existing file the user chose to replace; that one has content (an earlier backup, say) and stays.
   */
  private suspend fun discardIfEmpty(resolver: ContentResolver, uri: Uri) =
    withContext(Dispatchers.IO) {
      runCatching {
        val empty = resolver.openInputStream(uri)?.use { it.read() == -1 } == true
        if (empty) check(DocumentsContract.deleteDocument(resolver, uri)) { "the provider did not delete it" }
      }
        // Only logged: the user is already told why the export failed.
        .onFailure { Log.w(TAG, "could not remove the empty export document", it) }
    }

  fun import(resolver: ContentResolver, uri: Uri) =
    viewModelScope.launch {
      val message =
        try {
          val text =
            withContext(Dispatchers.IO) {
              resolver.openInputStream(uri)?.use { ChatArchive.readLimited(it) } ?: error("can't open the file")
            }
          val r = archive.importJson(text)
          when {
            r.imported == 0 && r.skipped > 0 -> resources().getQuantityString(R.plurals.import_all_present, r.skipped, r.skipped)
            r.skipped > 0 -> resources().getQuantityString(R.plurals.import_result_skipped, r.imported, r.imported, r.skipped)
            else -> resources().getQuantityString(R.plurals.import_result, r.imported, r.imported)
          }
        } catch (e: ArchiveException) {
          archiveMessage(e)
        } catch (e: Exception) {
          resources().getString(R.string.transfer_import_failed, e.message.orEmpty())
        }
      _messages.emit(message)
    }

  /** A title of any length, cut to what a dialog reads well; never in the middle of a surrogate pair. */
  private fun shortTitle(title: String): String {
    if (title.length <= MAX_TITLE_CHARS) return title
    val cut = if (Character.isHighSurrogate(title[MAX_TITLE_CHARS - 1])) MAX_TITLE_CHARS - 1 else MAX_TITLE_CHARS
    return title.substring(0, cut).trimEnd() + "…"
  }

  /** ChatArchive has no resources; its user-facing errors are mapped here. */
  private fun archiveMessage(e: ArchiveException): String =
    if (e is ArchiveRowTooLargeException) resources().getString(R.string.archive_export_message_too_long, shortTitle(e.chatTitle))
    else when (e.message) {
      ChatArchive.EXPORT_TOO_LARGE -> resources().getString(R.string.archive_export_too_large)
      ChatArchive.NOT_LOMIO -> resources().getString(R.string.archive_not_lomio)
      ChatArchive.NEWER_VERSION -> resources().getString(R.string.archive_newer)
      ChatArchive.TOO_LARGE -> resources().getString(R.string.archive_too_large)
      else -> e.message.orEmpty()
    }

  private companion object {
    const val MAX_TITLE_CHARS = 120
    const val TAG = "TransferViewModel"
  }
}
