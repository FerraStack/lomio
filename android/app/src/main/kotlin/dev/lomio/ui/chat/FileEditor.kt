package dev.lomio.ui.chat

import androidx.compose.foundation.text.input.TextFieldState
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The preview and edit of one unsent file at a time, for the chat view model.
 *
 * The open file's id is saved with the view model's [SavedStateHandle], so a process death brings the
 * dialog back. The editor's buffer is not saved: a 256 KiB text in saved state would not fit the
 * binder's limit. It lives here, so a rotation keeps what was typed.
 *
 * Only the save that the open dialog asked for is applied. Opening another file or closing this one
 * cancels a save in flight, and a result is applied only while the dialog that asked for it is open.
 */
internal class FileEditor(
  private val handle: SavedStateHandle,
  private val draft: Draft,
  private val scope: CoroutineScope,
  private val budget: () -> Int?,
  private val noModel: () -> String,
) {
  /** The id of the open file, or null when no dialog is open. */
  val editingId: StateFlow<String?> = handle.getStateFlow<String?>(EDIT_KEY, null)

  private val refusal = MutableStateFlow<String?>(null)

  /** Why the last save was refused; the dialog shows it and stays open. */
  val error: StateFlow<String?> = refusal

  /** The editor of the open file, with the id of the file it holds the text of. */
  private var buffer: Pair<String, TextFieldState>? = null

  private var saving: Job? = null

  fun open(id: String) {
    finish()
    handle[EDIT_KEY] = id
  }

  fun close() {
    finish()
    handle[EDIT_KEY] = null
  }

  /** Ends what the last dialog had in flight: a save is cancelled, and its error and buffer go. */
  private fun finish() {
    saving?.cancel()
    saving = null
    buffer = null
    refusal.value = null
  }

  /**
   * The editor of the open file [id], holding the file's text until the user changes it. Created on
   * the first call for a file; null when the file is gone.
   */
  fun editorFor(id: String): TextFieldState? {
    buffer?.takeIf { it.first == id }?.let { return it.second }
    val text = draft.texts.value.firstOrNull { it.id == id }?.file?.text ?: return null
    return TextFieldState(text).also { buffer = id to it }
  }

  /** Saves [text] as the text of the file [id]. Only the dialog that is open for [id] takes the result. */
  fun save(id: String, text: String) {
    if (editingId.value != id) return
    val fitting = budget()
    if (fitting == null) {
      refusal.value = noModel()
      return
    }
    saving?.cancel()
    saving =
      scope.launch {
        val error = draft.editText(id, text, fitting)
        // The dialog for [id] was closed or replaced while the save ran: its result is not for the open one.
        if (editingId.value != id) return@launch
        refusal.value = error
        if (error == null) {
          buffer = null
          handle[EDIT_KEY] = null
        }
      }
  }

  private companion object {
    const val EDIT_KEY = "editingFile"
  }
}
