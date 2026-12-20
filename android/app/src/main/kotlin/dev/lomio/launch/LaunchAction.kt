package dev.lomio.launch

import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.lomio.MainActivity
import dev.lomio.domain.TextFiles

/** What a launcher shortcut, the Quick Settings tile or another app's share asks the app to do. */
sealed interface LaunchAction {
  /**
   * A fresh chat; [ask] also focuses the message field and opens the keyboard. [shared] is content
   * another app handed over: an unsent draft or a Pal file for local model review.
   */
  data class NewChat(val ask: Boolean, val shared: SharedContent? = null) : LaunchAction

  data class OpenChat(val conversationId: String) : LaunchAction
}

/**
 * Content shared from another app (Share sheet, or "Ask Lomio" in the text-selection menu). Always
 * untrusted: [text] is already cleaned and capped, [image] is a `content://` URI whose MIME type
 * the intent declared as an image, and [file] one whose declared type is a text type. Both are
 * checked again when they are read; nothing here is sent.
 */
data class SharedContent(
  val text: String?,
  /** The text was cut at [LaunchIntents.MAX_SHARED_BYTES]; [originalChars] is its length before. */
  val truncated: Boolean = false,
  val originalChars: Int = text?.length ?: 0,
  val image: Uri? = null,
  val file: Uri? = null,
  /** A JSON stream may be a PocketPal export. The display name and content must be checked separately. */
  val jsonFile: Boolean = false,
)

/** Intents for [LaunchAction]s, and the parsing of them in [MainActivity]. */
object LaunchIntents {
  const val ACTION_NEW_CHAT = "dev.lomio.action.NEW_CHAT"
  const val ACTION_OPEN_CHAT = "dev.lomio.action.OPEN_CHAT"
  const val EXTRA_CONVERSATION_ID = "dev.lomio.extra.CONVERSATION_ID"
  const val EXTRA_ASK = "dev.lomio.extra.ASK"

  /**
   * The most UTF-8 bytes of shared text kept. The context estimate counts 2.5 bytes per token
   * ([dev.lomio.domain.ContextWindow]), so this is about 2,400 tokens: it fits the default
   * 4,096-token window beside the instruction chips and the room kept for the reply.
   */
  const val MAX_SHARED_BYTES = 6_000

  /** Reuse the running activity (onNewIntent) instead of stacking a second one. */
  private const val FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP

  fun newChat(context: Context, ask: Boolean = false): Intent =
    Intent(context, MainActivity::class.java).setAction(ACTION_NEW_CHAT).putExtra(EXTRA_ASK, ask).addFlags(FLAGS)

  fun openChat(context: Context, conversationId: String): Intent =
    Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_CHAT).putExtra(EXTRA_CONVERSATION_ID, conversationId).addFlags(FLAGS)

  fun parse(action: String?, conversationId: String?, ask: Boolean): LaunchAction? =
    when (action) {
      ACTION_NEW_CHAT -> LaunchAction.NewChat(ask)
      ACTION_OPEN_CHAT -> conversationId?.takeIf { it.isNotBlank() }?.let { LaunchAction.OpenChat(it) }
      else -> null
    }

  /**
   * The intent comes from any app (the activity is exported), so nothing here may throw: a
   * malformed extras bundle is the sender's problem, not a crash. Only the text and one image
   * are read; a nested intent or any other extra is never looked at, let alone launched.
   */
  fun parse(intent: Intent?): LaunchAction? {
    if (intent == null) return null
    // Re-opening the task from Recents replays the intent that first started it: a share must act once.
    if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    return runCatching {
        when (intent.action) {
          Intent.ACTION_SEND ->
            parseShare(intent.action, intent.type, intent.getCharSequenceExtra(Intent.EXTRA_TEXT), streamOf(intent))
          Intent.ACTION_PROCESS_TEXT ->
            parseShare(intent.action, intent.type, intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT), null)
          else -> parse(intent.action, intent.getStringExtra(EXTRA_CONVERSATION_ID), intent.getBooleanExtra(EXTRA_ASK, false))
        }
      }
      .getOrNull()
  }

  /**
   * A new chat with a draft, from `ACTION_SEND` or `ACTION_PROCESS_TEXT`; null when nothing usable arrived.
   * [stream] is an image when the share declares an image type, and a text file when it declares a
   * text type (a share's text then becomes the message's draft beside the file). Each must be a
   * `content://` URI, or it is ignored.
   */
  fun parseShare(action: String?, type: String?, text: CharSequence?, stream: Uri?): LaunchAction.NewChat? {
    if (action != Intent.ACTION_SEND && action != Intent.ACTION_PROCESS_TEXT) return null
    val mime = type?.substringBefore(';')?.trim()?.lowercase()
    val isImage = action == Intent.ACTION_SEND && mime != null && mime.startsWith("image/") && mime.length > "image/".length
    val isText = mime != null && TextFiles.isSupportedType("", mime)
    if (!isText && !isImage) return null
    val image = stream?.takeIf { isImage && it.isSafeContentUri() }
    val file = stream?.takeIf { action == Intent.ACTION_SEND && isText && !isImage && it.isSafeContentUri() }
    val cleaned = text?.let { cleanSharedText(it) }
    if (cleaned == null && image == null && file == null) return null
    return LaunchAction.NewChat(
      ask = false,
      shared = SharedContent(
        cleaned?.text, cleaned?.truncated ?: false, cleaned?.originalChars ?: 0, image, file,
        jsonFile = file != null && mime == "application/json",
      ),
    )
  }

  /** Only a `content://` URI with an authority: the system's grant is the only way in. */
  private fun Uri.isSafeContentUri(): Boolean = scheme.equals("content", ignoreCase = true) && !authority.isNullOrEmpty()

  @Suppress("DEPRECATION")
  private fun streamOf(intent: Intent): Uri? =
    // A wrong type (or an unreadable parcel) under EXTRA_STREAM means no image, not a crash and not a lost caption.
    runCatching {
        if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
      }
      .getOrNull()

  internal class Cleaned(val text: String, val truncated: Boolean, val originalChars: Int)

  /**
   * Shared text as plain, bounded text: line breaks normalised, control characters (NUL, escape
   * sequences, C1) and the bidirectional overrides that make text read differently from how it is
   * stored removed, the ends trimmed, then cut to [MAX_SHARED_BYTES] on a character boundary.
   */
  internal fun cleanSharedText(raw: CharSequence, maxBytes: Int = MAX_SHARED_BYTES): Cleaned? {
    val text =
      buildString(raw.length) {
          val s = raw.toString().replace("\r\n", "\n").replace('\r', '\n')
          for (c in s) if (isAllowed(c)) append(c)
        }
        .trim()
    if (text.isEmpty()) return null
    var bytes = 0
    var end = 0
    while (end < text.length) {
      val cp = text.codePointAt(end)
      val size = utf8Size(cp)
      if (bytes + size > maxBytes) break
      bytes += size
      end += Character.charCount(cp)
    }
    if (end == text.length) return Cleaned(text, false, text.length)
    return Cleaned(text.substring(0, end).trimEnd(), true, text.length)
  }

  private fun isAllowed(c: Char): Boolean =
    when {
      c == '\n' || c == '\t' -> true
      c < ' ' || c in '\u007f'..'\u009f' -> false
      c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069' -> false // bidi embeddings/overrides/isolates
      c == '\ufffe' || c == '\uffff' -> false
      else -> true
    }

  private fun utf8Size(cp: Int): Int =
    when {
      cp < 0x80 -> 1
      cp < 0x800 -> 2
      cp < 0x10000 -> 3
      else -> 4
    }
}
