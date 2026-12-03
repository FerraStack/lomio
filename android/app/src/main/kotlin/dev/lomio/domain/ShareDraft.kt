package dev.lomio.domain

/** The one-tap instructions offered above a draft that came from another app. */
enum class ShareAction { SUMMARIZE, TRANSLATE, EXPLAIN }

/**
 * Text another app shared with Lomio, waiting in the message field. [id] is new for every share,
 * so the screen applies each one once; [action] is the instruction chip currently put in front
 * of the text. Never sent without the user pressing Send.
 */
data class SharedDraft(val id: Long, val text: String, val action: ShareAction? = null)

/** Pure text handling for [SharedDraft]; the strings themselves are localised in the UI. */
object ShareDraft {
  /** A share into a field that already holds the user's own text must not delete it. */
  fun merge(existing: String, incoming: String): String =
    when {
      incoming.isBlank() -> existing
      existing.isBlank() -> incoming
      else -> existing.trimEnd() + "\n\n" + incoming
    }

  /**
   * Puts [prompt] in front of [input], taking [previous] (the instruction a chip put there
   * before) off first so tapping another chip replaces the instruction and never stacks them.
   */
  fun withPrompt(input: String, previous: String?, prompt: String): String {
    val rest = withoutPrompt(input, previous)
    return if (rest.isBlank()) prompt else "$prompt\n\n$rest"
  }

  /** [input] without the instruction [previous], when it still starts with it. */
  fun withoutPrompt(input: String, previous: String?): String =
    if (previous != null && input.startsWith(previous)) input.removePrefix(previous).trimStart('\n') else input
}
