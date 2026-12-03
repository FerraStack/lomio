package dev.lomio.domain

/** A cheap guard to run before parsing JSON that came from outside the app. */
object JsonDepth {
  /** Deepest nesting of arrays and objects accepted; real replies and requests are under 10 levels deep. */
  const val MAX = 32

  /**
   * True if [text] nests arrays/objects deeper than [limit]. One linear pass that allocates nothing;
   * brackets inside strings are ignored. Parsing a body of millions of `[` would otherwise build a
   * tree that deep before any schema check could refuse it.
   */
  fun exceeds(text: String, limit: Int = MAX): Boolean {
    var depth = 0
    var inString = false
    var escaped = false
    for (ch in text) {
      if (inString) {
        if (escaped) escaped = false else if (ch == '\\') escaped = true else if (ch == '"') inString = false
      } else {
        when (ch) {
          '"' -> inString = true
          '[', '{' -> if (++depth > limit) return true
          ']', '}' -> depth--
        }
      }
    }
    return false
  }
}
