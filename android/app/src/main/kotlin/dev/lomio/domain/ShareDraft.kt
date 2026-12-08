package dev.lomio.domain

/** The one-tap instructions offered above a draft that came from another app. */
enum class ShareAction { SUMMARIZE, TRANSLATE, EXPLAIN }

/**
 * The instruction a chip put in front of a draft, exactly as it was inserted. It is remembered as
 * written ([text]) and not rebuilt from the current language, so it can still be found and taken
 * off after the app's language changed.
 */
data class AppliedInstruction(val action: ShareAction, val text: String)

/** Pure text handling for a draft from another app; the strings themselves are localised in the UI. */
object ShareDraft {
  /**
   * [text] with the instruction [previous] (as a chip inserted it) taken off the front, and [next]
   * put there instead; a null [next] only takes it off, so tapping another chip replaces the
   * instruction and never stacks them. Text that no longer starts with [previous] (the user edited
   * the instruction away) is kept as it is: only what a chip inserted is ever removed.
   */
  fun replaceInstruction(text: String, previous: String?, next: String?): String {
    val rest = if (previous != null && text.startsWith(previous)) text.removePrefix(previous).trimStart('\n') else text
    return when {
      next == null -> rest
      rest.isBlank() -> next
      else -> "$next\n\n$rest"
    }
  }
}
