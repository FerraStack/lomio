package dev.lomio.launch

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.MainActivity
import dev.lomio.data.db.ConversationSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LaunchTest {
  private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

  @Test
  fun intentsRoundTrip() {
    val ask = LaunchIntents.newChat(context, ask = true)
    assertEquals(MainActivity::class.java.name, ask.component!!.className)
    assertTrue(ask.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
    assertEquals(LaunchAction.NewChat(ask = true), LaunchIntents.parse(ask))
    assertEquals(LaunchAction.NewChat(ask = false), LaunchIntents.parse(LaunchIntents.newChat(context)))
    assertEquals(LaunchAction.OpenChat("c42"), LaunchIntents.parse(LaunchIntents.openChat(context, "c42")))
  }

  @Test
  fun ordinaryLaunchesAndBrokenIntentsDoNothing() {
    assertNull(LaunchIntents.parse(Intent(Intent.ACTION_MAIN)))
    assertNull(LaunchIntents.parse(null))
    assertNull(LaunchIntents.parse(LaunchIntents.ACTION_OPEN_CHAT, conversationId = "", ask = false))
    // The static shortcut's XML intent carries only the action.
    assertEquals(LaunchAction.NewChat(ask = false), LaunchIntents.parse(Intent(LaunchIntents.ACTION_NEW_CHAT)))
  }

  // ---- Share-in (ACTION_SEND / ACTION_PROCESS_TEXT): another app's content is untrusted. ----

  private fun send(type: String?, build: Intent.() -> Unit = {}) = Intent(Intent.ACTION_SEND).apply { this.type = type; build() }

  private fun shared(intent: Intent) = (LaunchIntents.parse(intent) as? LaunchAction.NewChat)?.shared

  @Test
  fun sharedTextOrLinkBecomesADraftInANewChat() {
    val action = LaunchIntents.parse(send("text/plain") { putExtra(Intent.EXTRA_TEXT, "https://example.org/a?b=1") })
    assertEquals(LaunchAction.NewChat(ask = false, shared = SharedContent("https://example.org/a?b=1")), action)
    // Mime parameters and case don't matter.
    assertEquals("hi", shared(send("Text/Plain; charset=utf-8") { putExtra(Intent.EXTRA_TEXT, "hi") })?.text)
  }

  @Test
  fun selectedTextArrivesFromProcessText() {
    val intent = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").putExtra(Intent.EXTRA_PROCESS_TEXT, "Bonjour")
    assertEquals(LaunchAction.NewChat(ask = false, shared = SharedContent("Bonjour")), LaunchIntents.parse(intent))
    // A read-only flag only says the answer can't replace the selection; Lomio never replies.
    intent.putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
    assertEquals("Bonjour", shared(intent)?.text)
    // PROCESS_TEXT carries no image, whatever else is attached.
    val withStream = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").putExtra(Intent.EXTRA_PROCESS_TEXT, "x")
      .putExtra(Intent.EXTRA_STREAM, Uri.parse("content://media/external/images/1"))
    assertNull(shared(withStream)?.image)
  }

  @Test
  fun anImageNeedsAContentUriAndAnImageType() {
    val uri = Uri.parse("content://media/external/images/media/7")
    assertEquals(SharedContent(text = null, image = uri), shared(send("image/jpeg") { putExtra(Intent.EXTRA_STREAM, uri) }))
    // With a caption the text comes along too.
    assertEquals(SharedContent("look", image = uri), shared(send("image/png") { putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_TEXT, "look") }))
    for (bad in listOf("file:///sdcard/a.png", "http://example.org/a.png", "https://example.org/a.png", "android.resource://dev.lomio/1", "content:///no-authority", "content:", "javascript:alert(1)")) {
      assertNull("$bad must be refused", shared(send("image/png") { putExtra(Intent.EXTRA_STREAM, Uri.parse(bad)) }))
    }
    // A non-image type with a perfectly good content URI is not an image share.
    assertNull(LaunchIntents.parse(send("application/pdf") { putExtra(Intent.EXTRA_STREAM, uri) }))
    assertNull(LaunchIntents.parse(send("image/") { putExtra(Intent.EXTRA_STREAM, uri) }))
    assertNull(LaunchIntents.parse(send("*/*") { putExtra(Intent.EXTRA_STREAM, uri) }))
    // text/plain doesn't make a stream an image: with the text type it is a text file instead.
    assertNull(shared(send("text/plain") { putExtra(Intent.EXTRA_STREAM, uri) })?.image)
  }

  @Test
  fun palDetectionRequiresAJsonStreamWithAContentGrant() {
    val uri = Uri.parse("content://com.example.files/exports/17")
    val action = send("Application/JSON; charset=utf-8") { putExtra(Intent.EXTRA_STREAM, uri) }
    assertEquals(SharedContent(text = null, file = uri, jsonFile = true), shared(action))
    assertEquals(SharedContent("hello"), shared(send("application/json") { putExtra(Intent.EXTRA_TEXT, "hello") }))
    assertNull(shared(send("application/json") { putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///tmp/file.json")) }))
  }

  @Test
  fun aSharedTextFileNeedsAContentUriAndADeclaredTextType() {
    val uri = Uri.parse("content://com.example.files/documents/7")
    assertEquals(SharedContent(text = null, file = uri), shared(send("text/csv") { putExtra(Intent.EXTRA_STREAM, uri) }))
    // Markdown or code, and a text share beside the file: the text is the draft that comes with it.
    assertEquals(
      SharedContent("see attached", file = uri),
      shared(send("text/markdown") { putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_TEXT, "see attached") }),
    )
    assertEquals(SharedContent("notes", file = uri), shared(send("text/plain") { putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_TEXT, "notes") }))
    // A stream that is not a content URI with an authority is refused; with a caption, only the caption stays.
    for (bad in listOf("file:///sdcard/a.csv", "https://example.org/a.csv", "content:///no-authority", "content:")) {
      assertNull("$bad must be refused", LaunchIntents.parse(send("text/csv") { putExtra(Intent.EXTRA_STREAM, Uri.parse(bad)) }))
    }
    assertEquals(
      SharedContent("caption"),
      shared(send("text/csv") { putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///sdcard/a.csv")); putExtra(Intent.EXTRA_TEXT, "caption") }),
    )
    // A stream of another type is not a file, and a stream read as the wrong type is absent.
    assertNull(LaunchIntents.parse(send("application/pdf") { putExtra(Intent.EXTRA_STREAM, uri) }))
    assertNull(LaunchIntents.parse(send("application/octet-stream") { putExtra(Intent.EXTRA_STREAM, uri) }))
    assertNull(LaunchIntents.parse(send("text/csv") { putExtra(Intent.EXTRA_STREAM, "content://com.example.files/documents/7") }))
    // Selected text never carries a file.
    val processText = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/csv").putExtra(Intent.EXTRA_PROCESS_TEXT, "x").putExtra(Intent.EXTRA_STREAM, uri)
    assertNull(shared(processText)?.file)
  }

  @Test
  fun missingWrongTypedAndHostileExtrasAreIgnored() {
    assertNull(LaunchIntents.parse(send("text/plain")))
    assertNull(LaunchIntents.parse(send(null) { putExtra(Intent.EXTRA_TEXT, "no type") }))
    assertNull(LaunchIntents.parse(send("application/zip") { putExtra(Intent.EXTRA_TEXT, "wrong type") }))
    assertNull(LaunchIntents.parse(send("text/plain") { putExtra(Intent.EXTRA_TEXT, "   \n\t ") }))
    assertNull(LaunchIntents.parse(send("text/plain") { putExtra(Intent.EXTRA_TEXT, "\u0000\u001b\u202e") }))
    // Wrong extra types read as absent, not as a crash.
    assertNull(LaunchIntents.parse(send("text/plain") { putExtra(Intent.EXTRA_TEXT, 42) }))
    assertNull(LaunchIntents.parse(send("text/plain") { putExtra(Intent.EXTRA_TEXT, Bundle()) }))
    assertNull(LaunchIntents.parse(send("image/png") { putExtra(Intent.EXTRA_STREAM, "content://media/external/images/1") }))
    assertNull(LaunchIntents.parse(send("image/png") { putExtra(Intent.EXTRA_STREAM, 7) }))
    // A nested intent is never read, let alone followed.
    val nested = Intent().setClassName("dev.lomio", "dev.lomio.api.ApiServerService")
    assertNull(LaunchIntents.parse(send("text/plain") { putExtra(Intent.EXTRA_INTENT, nested) }))
    assertEquals("kept", shared(send("text/plain") { putExtra(Intent.EXTRA_INTENT, nested); putExtra(Intent.EXTRA_TEXT, "kept") })?.text)
    // Our own extras can't be smuggled in through a share: the action decides what is read.
    assertEquals(null, LaunchIntents.parse(Intent(Intent.ACTION_VIEW).putExtra(Intent.EXTRA_TEXT, "x").putExtra(LaunchIntents.EXTRA_ASK, true)))
    assertEquals(LaunchAction.NewChat(ask = false, shared = SharedContent("hi")), LaunchIntents.parse(send("text/plain") { putExtra(LaunchIntents.EXTRA_ASK, true); putExtra(Intent.EXTRA_TEXT, "hi") }))
    // Another action carrying shared-looking extras does nothing.
    assertNull(LaunchIntents.parseShare(Intent.ACTION_VIEW, "text/plain", "hi", null))
    assertNull(LaunchIntents.parseShare(null, "text/plain", "hi", null))
  }

  @Test
  fun aShareIsNotReplayedFromRecents() {
    val intent = send("text/plain") { putExtra(Intent.EXTRA_TEXT, "once") }
    assertEquals("once", shared(intent)?.text)
    assertNull(LaunchIntents.parse(intent.addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
  }

  @Test
  fun sharedTextIsCleanedAndCappedByUtf8Bytes() {
    // Line endings normalised; escape/NUL/C1/DEL and bidi overrides removed; tabs and newlines kept; ends trimmed.
    val raw = "\r\n  a\u0000b\u001bc\u007fd\u0085e\u202ef\u2067g\tH\r\nline2\rline3  \n"
    assertEquals("abcdefg\tH\nline2\nline3", shared(send("text/plain") { putExtra(Intent.EXTRA_TEXT, raw) })?.text)

    // Short text: untouched, not flagged.
    assertEquals(SharedContent("x".repeat(LaunchIntents.MAX_SHARED_BYTES)), shared(send("text/plain") { putExtra(Intent.EXTRA_TEXT, "x".repeat(LaunchIntents.MAX_SHARED_BYTES)) }))

    // Oversized ASCII text is cut at the byte cap and says so.
    val big = shared(send("text/plain") { putExtra(Intent.EXTRA_TEXT, "x".repeat(1_000_000)) })!!
    assertTrue(big.truncated)
    assertEquals(LaunchIntents.MAX_SHARED_BYTES, big.text!!.length)
    assertEquals(1_000_000, big.originalChars)

    // Cyrillic is two bytes a character: half as many fit.
    val ru = shared(send("text/plain") { putExtra(Intent.EXTRA_TEXT, "ж".repeat(20_000)) })!!
    assertTrue(ru.truncated)
    assertEquals(LaunchIntents.MAX_SHARED_BYTES / 2, ru.text!!.length)
    assertTrue(ru.text!!.toByteArray().size <= LaunchIntents.MAX_SHARED_BYTES)
  }

  @Test
  fun truncationNeverSplitsASurrogatePairOrLeavesTheLastLineDangling() {
    val emoji = "😀" // four UTF-8 bytes, two chars
    val cut = LaunchIntents.cleanSharedText(emoji.repeat(10), maxBytes = 10)!!
    assertTrue(cut.truncated)
    assertEquals(emoji.repeat(2), cut.text)
    assertEquals(20, cut.originalChars)
    // The cut falls on spaces: trailing whitespace goes, so the note starts on a clean line.
    assertEquals("ab", LaunchIntents.cleanSharedText("ab   cd", maxBytes = 4)!!.text)
    // A lone surrogate in the input is kept as a character, not a crash.
    assertEquals("a\ud83db", LaunchIntents.cleanSharedText("a\ud83db")!!.text)
  }

  private fun chat(id: String, title: String, updatedAt: Long, pinned: Boolean = false) = ConversationSummary(id, title, pinned, updatedAt, null)

  @Test
  fun lastChatIsTheMostRecentlyUpdatedEvenIfAnotherIsPinned() {
    val history = listOf(chat("p", "Pinned", 10, pinned = true), chat("a", "Newest", 30), chat("b", "Older", 20))
    assertEquals("a", Shortcuts.lastChat(history)!!.id)
    assertNull(Shortcuts.lastChat(emptyList()))
  }

  @Test
  fun labelsFitLaunchers() {
    assertEquals("Short" to "Short", Shortcuts.labels("Short"))
    val (short, long) = Shortcuts.labels("Reverse a string in Kotlin without the stdlib")
    assertTrue(short.length <= 12 && short.endsWith("…"))
    assertTrue(long.length <= 25 && long.endsWith("…"))
    assertEquals("Last chat" to "Last chat", Shortcuts.labels("  "))
  }

  @Test
  fun publishesAndRemovesTheLastChatShortcut() {
    Shortcuts.publishLastChat(context, chat("c1", "Trip to Lviv", 1))
    val s = ShortcutManagerCompat.getDynamicShortcuts(context).single { it.id == Shortcuts.LAST_CHAT_ID }
    assertEquals("Trip to Lviv", s.shortLabel.toString())
    assertEquals(LaunchAction.OpenChat("c1"), LaunchIntents.parse(s.intent))
    Shortcuts.publishLastChat(context, null)
    assertTrue(ShortcutManagerCompat.getDynamicShortcuts(context).none { it.id == Shortcuts.LAST_CHAT_ID })
  }
}
