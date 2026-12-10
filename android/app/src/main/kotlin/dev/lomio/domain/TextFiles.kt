package dev.lomio.domain

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.Serializable

/**
 * A text file attached to a user message, as stored with it: what the chip shows ([name],
 * [sizeBytes], [truncated]) and what the model reads ([text]).
 *
 * @param sizeBytes size of the original file, which may be larger than [text].
 * @param truncated only the beginning of the file is in [text].
 */
@Serializable
data class TextFile(
  val name: String,
  val sizeBytes: Long,
  val text: String,
  val truncated: Boolean = false,
)

/** Why a picked file was not attached. */
enum class FileRefusal {
  /** Neither its type nor its name says it is text, Markdown, code or CSV. */
  UNSUPPORTED_TYPE,
  /** Binary content, or text in no supported encoding (UTF-8, BOM-marked UTF-16, Windows-1251). */
  NOT_TEXT,
  /** Over [TextFiles.MAX_FILE_BYTES]. */
  TOO_BIG,
  EMPTY,
  /** The model's context has no room left for it. */
  NO_ROOM,
  /** The message already holds [TextFiles.MAX_FILES]. */
  TOO_MANY,
  /**
   * The message's files together would take more than [TextFiles.MAX_STORED_BYTES] stored, though
   * the model's context may have room: a different limit from [NO_ROOM], with its own words.
   */
  MESSAGE_TOO_LARGE,
  /** An edited text is over [TextFiles.MAX_TEXT_BYTES], which one file keeps. */
  TEXT_TOO_LONG,
}

/** A file's text cut to a token budget; [tokens] is what it costs in the prompt. */
data class FittedText(val text: String, val tokens: Int, val cut: Boolean)

/** Pure handling of attached text files: what is accepted, how it is decoded, cut and prompted. */
object TextFiles {
  const val MAX_FILES = 4

  /** A larger file is refused rather than cut: it was hardly meant to go into a phone's context. */
  const val MAX_FILE_BYTES = 10L * 1024 * 1024

  /**
   * Most UTF-8 bytes of text kept of one file. Not a limit on the message: [MAX_FILES] files may
   * each hold this much, which [MAX_STORED_BYTES] bounds.
   */
  const val MAX_TEXT_BYTES = 256 * 1024

  /**
   * Most bytes one message's files take as stored (the `files` column, JSON escapes included).
   * Whatever the context and the content, this leaves the database row readable (Android reads a row
   * through a 2 MiB window, see ChatArchive.MAX_ROW_BYTES) with room for a long message beside them.
   */
  const val MAX_STORED_BYTES = 1_310_720

  /** Bytes read from the front of a file: enough for [MAX_TEXT_BYTES] in UTF-16, and the BOM. */
  const val MAX_HEAD_BYTES = 2 * MAX_TEXT_BYTES + 2

  const val MAX_NAME_CHARS = 120

  /** Prompt cost of what surrounds a file's text (label, name, fences), rounded up. */
  const val WRAPPER_TOKENS = 32

  /** Less room than this for the text itself is no room: a few words of a file help nobody. */
  const val MIN_TEXT_TOKENS = 16

  private val mimeTypes =
    setOf(
      "application/csv", "application/ecmascript", "application/graphql", "application/javascript",
      "application/json", "application/ld+json", "application/sql", "application/toml",
      "application/typescript", "application/x-csv", "application/x-httpd-php", "application/x-javascript",
      "application/x-latex", "application/x-ndjson", "application/x-perl", "application/x-python",
      "application/x-python-code", "application/x-ruby", "application/x-sh", "application/x-shellscript",
      "application/x-sql", "application/x-tex", "application/x-toml", "application/x-typescript",
      "application/x-yaml", "application/xhtml+xml", "application/xml", "application/yaml",
    )

  private val extensions =
    setOf(
      "adoc", "asm", "bash", "bat", "bib", "c", "cc", "cfg", "cjs", "clj", "cmake", "cmd", "conf", "cpp", "cs",
      "css", "csv", "cxx", "dart", "diff", "dockerfile", "editorconfig", "erl", "ex", "exs", "fish", "fs",
      "gitignore", "go", "gql", "gradle", "graphql", "groovy", "h", "hcl", "hh", "hpp", "hs", "htm", "html",
      "ini", "java", "jl", "js", "json", "json5", "jsonl", "jsx", "kt", "kts", "less", "log", "lua", "m",
      "markdown", "md", "mdown", "mjs", "mk", "ml", "mli", "mm", "ndjson", "nim", "nix", "org", "patch", "php",
      "pl", "pm", "properties", "proto", "ps1", "py", "r", "rb", "rs", "rst", "s", "sass", "scala", "scss",
      "sh", "sql", "srt", "sv", "svelte", "swift", "tex", "text", "tf", "toml", "ts", "tsv", "tsx", "txt", "v",
      "vhd", "vtt", "vue", "xml", "yaml", "yml", "zig", "zsh",
    )

  private val bareNames = setOf("changelog", "dockerfile", "gemfile", "license", "makefile", "rakefile", "readme")

  /**
   * Whether the file is of a kind that can be attached. The provider's [mime] type or the [name]
   * is enough: providers report many source files as `application/octet-stream`, and `.ts` as a
   * video. The content is checked separately ([decode]), so a wrong claim gets no binary through.
   */
  fun isSupportedType(name: String, mime: String?): Boolean {
    val type = mime?.substringBefore(';')?.trim()?.lowercase()
    if (type != null && (type.startsWith("text/") || type in mimeTypes)) return true
    val lower = name.lowercase()
    return if ('.' in lower) lower.substringAfterLast('.') in extensions else lower in bareNames
  }

  /**
   * The text of [bytes]: UTF-8 (with or without a BOM), UTF-16 with a BOM (the BOM is dropped), or
   * Windows-1251 Cyrillic for a file that is not UTF-8. Null when it is not text: malformed for its
   * encoding, or holding NULs or more than a stray control character. A BOM fixes the encoding, so a
   * BOM-marked file that is malformed is refused rather than read as Windows-1251, and so is UTF-8 with a
   * damaged byte, which Windows-1251 would turn into Cyrillic mojibake. [complete] is false
   * when [bytes] is only the front of the file, so a character cut in half at the end is left out
   * instead of counting as malformed.
   */
  fun decode(bytes: ByteArray, complete: Boolean = true): String? {
    fun startsWith(vararg b: Int) = bytes.size >= b.size && b.indices.all { bytes[it] == b[it].toByte() }
    return when {
      startsWith(0xEF, 0xBB, 0xBF) -> strictDecode(bytes, 3, Charsets.UTF_8, complete)?.takeIf(::looksLikeText)
      startsWith(0xFF, 0xFE) -> strictDecode(bytes, 2, Charsets.UTF_16LE, complete)?.takeIf(::looksLikeText)
      startsWith(0xFE, 0xFF) -> strictDecode(bytes, 2, Charsets.UTF_16BE, complete)?.takeIf(::looksLikeText)
      else -> {
        // Strict UTF-8 takes precedence: a file that decodes as UTF-8 is UTF-8 even if it would read
        // differently as Windows-1251. Only a file that is not UTF-8 is tried as Windows-1251.
        val utf8 = strictDecode(bytes, 0, Charsets.UTF_8, complete)
        when {
          utf8 != null -> utf8.takeIf(::looksLikeText)
          // UTF-8 with a damaged byte is refused, not read as Windows-1251: that shows the damage as Cyrillic.
          mostlyUtf8(bytes) -> null
          else -> strictDecode(bytes, 0, WINDOWS_1251, complete)?.takeIf(::looksLikeWindows1251)
        }
      }
    }
  }

  /** Whether at least half of the high bytes of [bytes] sit in well-formed UTF-8 sequences. */
  private fun mostlyUtf8(bytes: ByteArray): Boolean {
    var high = 0
    var inSequences = 0
    var i = 0
    while (i < bytes.size) {
      val b = bytes[i].toInt() and 0xFF
      if (b < 0x80) {
        i++
        continue
      }
      high++
      val more =
        when (b) {
          in 0xC2..0xDF -> 1
          in 0xE0..0xEF -> 2
          in 0xF0..0xF4 -> 3
          else -> 0
        }
      val wellFormed = more > 0 && i + more < bytes.size && (1..more).all { (bytes[i + it].toInt() and 0xC0) == 0x80 }
      if (wellFormed) {
        high += more
        inSequences += 1 + more
        i += 1 + more
      } else {
        i++
      }
    }
    return high > 0 && inSequences * 2 >= high
  }

  private val WINDOWS_1251: Charset = Charset.forName("windows-1251")

  /**
   * Windows-1251 bytes 0x80–0x9F that read as a symbol or a Cyrillic letter Russian and Ukrainian text
   * does not use (the typographic ones are in [TYPOGRAPHY]). Text with two or more is another encoding, CP866 most of all.
   */
  private const val C1_SYMBOLS = "ЂЃѓ†‡‰ЉЊЌЋЏђљњќћџ™"

  /** Typographic characters that Russian and Ukrainian text uses beside its letters (and that Windows-1251 has). */
  private const val TYPOGRAPHY = "«»„“”‘’‚‹›–—…№€•·°±§©®µ¶\u00A0"

  /**
   * Whether [text], read as Windows-1251, is Cyrillic text rather than other data. Every byte decodes
   * in that encoding, so the content has to show it: no control characters beyond [looksLikeText]'s
   * allowance, Cyrillic letters with few other symbols, ASCII text in a long enough file, few words
   * that mix Latin and Cyrillic letters (what a Latin-1 accent turns into), no C1 symbols, and no case
   * flips inside words (KOI8-R and CP866 text read this way). An ANSI escape sequence and a backslash
   * escape such as `\n` are not part of a word.
   */
  private fun looksLikeWindows1251(text: String): Boolean {
    if (!looksLikeText(text)) return false
    var cyrillic = 0
    var symbols = 0
    var ascii = 0
    var words = 0
    var mixed = 0
    var c1 = 0
    var flips = 0
    var inEscape = false
    var inWord = false
    var wordLatin = false
    var wordCyrillic = false
    var wordMixed = false
    var prevLower = false
    var i = 0
    while (i < text.length) {
      val c = text[i++]
      if (inEscape) {
        // ESC [ parameters, ended by a letter.
        if (c in 'A'..'Z' || c in 'a'..'z') inEscape = false
        inWord = false
        prevLower = false
        continue
      }
      if (c == '\u001B') {
        inEscape = true
        inWord = false
        prevLower = false
        continue
      }
      // A backslash escape (\n, \" and the like) is code or the text of a string, not a word.
      if (c == '\\' && i < text.length && isLatin(text[i])) {
        ascii += 2
        i++
        inWord = false
        prevLower = false
        continue
      }
      val latin = isLatin(c)
      val cyr = c in 'Ѐ'..'ӿ'
      when {
        c in C1_SYMBOLS -> c1++
        c < '\u0080' -> ascii++
        cyr -> cyrillic++
        c !in TYPOGRAPHY -> symbols++
      }
      // A lowercase Cyrillic letter followed by an uppercase one, inside a word: rare in Russian text.
      if (cyr && prevLower && Character.isUpperCase(c)) flips++
      prevLower = cyr && Character.isLowerCase(c)
      if (latin || cyr) {
        if (!inWord) {
          inWord = true
          words++
          wordLatin = false
          wordCyrillic = false
          wordMixed = false
        }
        if (latin) wordLatin = true else wordCyrillic = true
        if (wordLatin && wordCyrillic && !wordMixed) {
          wordMixed = true
          mixed++
        }
      } else {
        inWord = false
      }
    }
    return cyrillic > 0 &&
      symbols * 10 <= cyrillic + symbols &&
      (text.length < 16 || ascii * 20 >= text.length) &&
      mixed * 20 <= words &&
      c1 < 2 &&
      !(flips >= 2 && flips * 100 > cyrillic)
  }

  private fun isLatin(c: Char) = c in 'A'..'Z' || c in 'a'..'z'

  private fun strictDecode(bytes: ByteArray, skip: Int, charset: Charset, complete: Boolean): String? {
    val decoder =
      charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
    val input = ByteBuffer.wrap(bytes, skip, bytes.size - skip)
    // No supported encoding yields more chars than it has bytes.
    val out = CharBuffer.allocate(bytes.size - skip + 1)
    if (decoder.decode(input, out, complete).isError) return null
    if (complete && decoder.flush(out).isError) return null
    out.flip()
    return out.toString()
  }

  private fun looksLikeText(text: String): Boolean {
    var control = 0
    for (c in text) {
      if (c == '\u0000') return false
      // Tabs, line ends, form feeds and the escape of ANSI colour codes in logs are ordinary.
      if ((c < ' ' && c != '\t' && c != '\n' && c != '\r' && c != '\u000C' && c != '\u001B') || c == '\u007F') control++
    }
    return control * 100 <= text.length
  }

  /** A provider's display name made safe to show and to put on one line of a prompt. */
  fun cleanName(raw: String?): String {
    val cleaned =
      raw.orEmpty()
        .filterNot { it.isISOControl() || it in '‪'..'‮' || it in '⁦'..'⁩' || it == ' ' || it == ' ' }
        .trim()
    if (cleaned.isEmpty()) return "file"
    if (cleaned.length <= MAX_NAME_CHARS) return cleaned
    // Keep the extension: it says what the file is.
    val ext = cleaned.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length <= 12 }?.let { ".$it" }.orEmpty()
    return head(cleaned, MAX_NAME_CHARS - 1 - ext.length) + "…" + ext
  }

  /**
   * Tokens all files of one message may take: three quarters of what the prompt may use once room
   * for the reply is set aside, so the question and the system prompt still fit.
   */
  fun tokenBudget(nCtx: Int, maxTokens: Int): Int =
    ((nCtx - ContextWindow.reserveFor(nCtx, maxTokens)) * 3 / 4).coerceAtLeast(0)

  /** The first [chars] characters, never half of a surrogate pair. */
  private fun head(text: String, chars: Int): String {
    if (chars >= text.length) return text
    var end = chars.coerceAtLeast(0)
    if (end > 0 && Character.isHighSurrogate(text[end - 1])) end--
    return text.substring(0, end)
  }

  /** [head] ending at a line break when one is near the cut: half a CSV row misleads. */
  private fun headAtLine(text: String, chars: Int): String {
    val cut = head(text, chars)
    if (cut.length == text.length) return cut
    val newline = cut.lastIndexOf('\n')
    return if (newline >= 0 && newline >= cut.length * 4 / 5) cut.substring(0, newline + 1) else cut
  }

  /** Bytes [text] takes in UTF-8, counted without encoding it. */
  fun utf8Bytes(text: String): Int {
    var n = 0
    var i = 0
    while (i < text.length) {
      val c = text[i]
      when {
        c.code < 0x80 -> n += 1
        c.code < 0x800 -> n += 2
        Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
          n += 4
          i++
        }
        else -> n += 3
      }
      i++
    }
    return n
  }

  /** The front of [text] that takes at most [maxBytes] in UTF-8. */
  fun cutToBytes(text: String, maxBytes: Int): String {
    if (utf8Bytes(text) <= maxBytes) return text
    // The longest prefix by characters that fits: a prefix never takes fewer bytes than a shorter one.
    var low = 0
    var high = minOf(text.length, maxBytes.coerceAtLeast(0))
    while (low < high) {
      val mid = (low + high + 1) / 2
      if (utf8Bytes(head(text, mid)) <= maxBytes) low = mid else high = mid - 1
    }
    return headAtLine(text, low)
  }

  /**
   * The front of [text] that costs at most [budget] tokens, or null when not even a little fits.
   * [count] is the model's tokenizer; once it answers null (no model, or the engine is busy) the cut
   * falls back to one byte per token, which no byte-level tokenizer exceeds.
   */
  suspend fun fit(text: String, budget: Int, count: suspend (String) -> Int?): FittedText? {
    if (budget <= 0) return null
    // Text never averages this many bytes a token, so a long file is not tokenized whole (on the
    // engine's one thread) only to learn that it is far too long.
    var candidate = cutToBytes(text, minOf(budget.toLong() * PRECUT_BYTES_PER_TOKEN, MAX_TEXT_BYTES.toLong()).toInt())
    if (candidate.isEmpty()) return null
    repeat(FIT_ROUNDS) {
      val tokens = count(candidate) ?: return fitByBytes(text, budget)
      if (tokens <= budget) return FittedText(candidate, tokens, candidate.length < text.length)
      // Shrink in proportion, a tenth under: text is not equally dense everywhere.
      val keep = (candidate.length.toLong() * budget / tokens * 9 / 10).toInt()
      candidate = headAtLine(candidate, keep)
      if (candidate.isEmpty()) return null
    }
    return fitByBytes(text, budget)
  }

  private fun fitByBytes(text: String, budget: Int): FittedText? {
    val cut = cutToBytes(text, budget)
    return if (cut.isEmpty()) null else FittedText(cut, utf8Bytes(cut), cut.length < text.length)
  }

  private const val FIT_ROUNDS = 8
  private const val PRECUT_BYTES_PER_TOKEN = 16

  /**
   * What the model reads for a message: each file, fenced and labelled with its name, then the
   * user's own text. The fence is longer than any run of backticks inside, so a file cannot close
   * it early.
   */
  fun promptContent(files: List<TextFile>, message: String): String {
    if (files.isEmpty()) return message
    return buildString {
      files.forEach { f ->
        append("Attached file: ").append(f.name)
        if (f.truncated) append(" (only the beginning is included)")
        append('\n')
        appendFenced(f.text)
        append('\n')
      }
      if (message.isNotEmpty()) append('\n').append(message)
    }.trimEnd('\n')
  }

  /** [text] in a code fence it cannot break out of. */
  fun StringBuilder.appendFenced(text: String) {
    var longest = 0
    var run = 0
    for (c in text) {
      run = if (c == '`') run + 1 else 0
      if (run > longest) longest = run
    }
    val fence = "`".repeat(maxOf(3, longest + 1))
    append(fence).append('\n').append(text)
    if (!text.endsWith('\n')) append('\n')
    append(fence)
  }

  /** Stored form of a message's files (the `files` column). */
  fun encode(files: List<TextFile>): String? =
    files.takeIf { it.isNotEmpty() }?.let { SettingsJson.json.encodeToString(it) }

  /** Whether [files] can be stored on one message, see [MAX_STORED_BYTES]. */
  fun fitOneMessage(files: List<TextFile>): Boolean = utf8Bytes(encode(files).orEmpty()) <= MAX_STORED_BYTES

  /** [encode] read back; an unreadable value gives no files, and [UnreadableData] says why. */
  fun decodeStored(json: String?): List<TextFile> =
    json
      ?.let {
        runCatching { SettingsJson.json.decodeFromString<List<TextFile>>(it) }
          .onFailure { e -> UnreadableData.record("message files", UnreadableData.typeOf(e)) }
          .getOrNull()
      }
      .orEmpty()
}
