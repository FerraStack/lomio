package dev.lomio.ui.chat

import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/**
 * The one unsent, user-typed draft. Keep it above the screen switcher so a trip to
 * Settings, Models or a shared Pal never discards the text. SharedDraft stays separate.
 */
@Stable
class ComposerDraft internal constructor() {
  internal var owner by mutableStateOf<String?>(null)
    private set
  internal var text by mutableStateOf("")
    private set
  internal var editing by mutableStateOf<String?>(null)
    private set

  internal fun replace(chat: String?, value: String, edit: String? = null) {
    owner = chat
    text = value
    editing = edit?.takeIf { chat != null }
  }

  internal fun clear() = replace(null, "")

  internal companion object {
    val saver = Saver<ComposerDraft, Bundle>(
      save = { draft ->
        Bundle().apply {
          putString("owner", draft.owner)
          putString("text", draft.text)
          putString("editing", draft.editing)
        }
      },
      restore = { saved ->
        ComposerDraft().apply {
          replace(saved.getString("owner"), saved.getString("text").orEmpty(), saved.getString("editing"))
        }
      },
    )
  }
}

@Composable
internal fun rememberComposerDraft() = rememberSaveable(saver = ComposerDraft.saver) { ComposerDraft() }
