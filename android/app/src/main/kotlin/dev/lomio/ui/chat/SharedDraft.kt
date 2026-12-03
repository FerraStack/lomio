package dev.lomio.ui.chat

import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.lomio.domain.AppliedInstruction
import dev.lomio.domain.ShareAction
import dev.lomio.domain.ShareDraft

/**
 * Text another app shared, waiting in the message field. This object is the only copy of the
 * draft's text and of which instruction chip is in front of it: the message field reads and writes
 * [text] directly, so nothing is merged or mirrored. It never leaves the unsent state by itself;
 * only the user pressing Send does.
 *
 * [truncated] says the text was cut when it arrived, for the status line shown above the draft
 * (the text itself carries no marker).
 */
class SharedDraft(
  text: String,
  val truncated: Boolean = false,
  applied: AppliedInstruction? = null,
) {
  var text by mutableStateOf(text)

  /** The instruction a chip inserted, kept as written whatever language the app is in now. */
  var applied by mutableStateOf(applied)
    private set

  /** The chip whose instruction still opens the text (editing it away deselects the chip). */
  val selected: ShareAction?
    get() = applied?.takeIf { text.startsWith(it.text) }?.action

  /**
   * Taps [action]'s chip: its [instruction] (in the current language) goes in front of the text and
   * replaces the previous one; tapping the chosen chip again takes it off. The shared text and the
   * user's own edits are never touched.
   */
  fun toggle(action: ShareAction, instruction: String) {
    val off = selected == action
    text = ShareDraft.replaceInstruction(text, applied?.text, if (off) null else instruction)
    applied = if (off) null else AppliedInstruction(action, instruction)
  }

  fun save(): Bundle =
    Bundle().apply {
      putString(TEXT, text)
      putBoolean(TRUNCATED, truncated)
      applied?.let {
        putString(ACTION, it.action.name)
        putString(INSTRUCTION, it.text)
      }
    }

  companion object {
    private const val TEXT = "text"
    private const val TRUNCATED = "truncated"
    private const val ACTION = "action"
    private const val INSTRUCTION = "instruction"

    /** The draft [save] wrote, or null when [saved] holds none (or is not one). */
    fun restore(saved: Bundle?): SharedDraft? {
      val text = saved?.getString(TEXT) ?: return null
      val action = saved.getString(ACTION)?.let { name -> ShareAction.entries.firstOrNull { it.name == name } }
      val instruction = saved.getString(INSTRUCTION)
      return SharedDraft(
        text,
        truncated = saved.getBoolean(TRUNCATED),
        applied = if (action != null && instruction != null) AppliedInstruction(action, instruction) else null,
      )
    }
  }
}
