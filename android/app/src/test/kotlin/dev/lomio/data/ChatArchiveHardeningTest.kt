package dev.lomio.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.transfer.ArchiveException
import dev.lomio.data.transfer.ChatArchive
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** A chat export is a file from anywhere: corrupt, truncated, hostile or huge input is refused with a message. */
@RunWith(AndroidJUnit4::class)
class ChatArchiveHardeningTest {
  private lateinit var db: LomioDatabase

  @Before
  fun setUp() {
    db = LomioDatabase.inMemory(ApplicationProvider.getApplicationContext())
  }

  @After fun tearDown() = db.close()

  private fun export(vararg conversations: String, version: Int = 1) =
    """{"format":"lomio-chats","version":$version,"exportedAt":1,"conversations":[${conversations.joinToString(",")}]}"""

  private fun chat(id: String, vararg messages: String) =
    """{"id":"$id","title":"t-$id","createdAt":1,"updatedAt":2,"messages":[${messages.joinToString(",")}]}"""

  private fun message(id: String, parent: String? = null, content: String = "hi") =
    """{"id":"$id",${parent?.let { """"parentId":"$it",""" } ?: ""}"role":"user","content":"$content","createdAt":1}"""

  private suspend fun assertRefused(text: String): ArchiveException {
    try {
      ChatArchive(db).importJson(text)
      fail("accepted: ${text.take(80)}")
    } catch (e: ArchiveException) {
      assertTrue(e.message!!.isNotBlank())
      return e
    }
    error("unreachable")
  }

  // --- size ---

  @Test
  fun readLimitedStopsAtTheLimitEvenForAStreamThatNeverEnds() {
    var produced = 0L
    val endless =
      object : InputStream() {
        override fun read(): Int = 0x20.also { produced++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
          b.fill(0x20, off, off + len)
          produced += len
          return len
        }
      }
    try {
      ChatArchive.readLimited(endless, max = 1_000_000)
      fail("read an endless stream")
    } catch (e: ArchiveException) {
      assertEquals(ChatArchive.TOO_LARGE, e.message)
    }
    // At most one buffer past the limit was pulled, so memory use is bounded by the limit.
    assertTrue("pulled $produced bytes", produced <= 1_000_000 + 64 * 1024)
  }

  @Test
  fun readLimitedReadsAFileAtExactlyTheLimitAndRefusesOneByteMore() {
    val text = "x".repeat(1000)
    assertEquals(text, ChatArchive.readLimited(ByteArrayInputStream(text.toByteArray()), max = 1000))
    try {
      ChatArchive.readLimited(ByteArrayInputStream((text + "y").toByteArray()), max = 1000)
      fail()
    } catch (e: ArchiveException) {
      assertEquals(ChatArchive.TOO_LARGE, e.message)
    }
  }

  @Test
  fun readLimitedDecodesBrokenUtf8WithoutThrowing() {
    val s = ChatArchive.readLimited(ByteArrayInputStream(byteArrayOf(0x7B, 0xC3.toByte(), 0x28, 0xFF.toByte())))
    assertTrue(s.startsWith("{"))
  }

  // --- structure ---

  @Test
  fun deeplyNestedJsonIsRefusedBeforeParsing() = runTest {
    assertRefused("[".repeat(1_000_000))
    assertRefused(export(chat("c", message("m")).replace("\"title\":\"t-c\"", "\"title\":" + "[".repeat(5000))))
  }

  @Test
  fun versionsOutsideTheKnownRange() = runTest {
    assertEquals(ChatArchive.NEWER_VERSION, assertRefused(export(version = 2)).message)
    assertEquals(ChatArchive.NOT_LOMIO, assertRefused(export(version = 0)).message)
    assertEquals(ChatArchive.NOT_LOMIO, assertRefused(export(version = -7)).message)
  }

  @Test
  fun wrongTypesAndMissingFieldsAreNotAnExport() = runTest {
    val bad =
      listOf(
        "",
        "null",
        "[]",
        "{}",
        """{"format":"lomio-chats"}""",
        """{"format":"lomio-chats","version":1,"exportedAt":"now","conversations":[]}""",
        """{"format":"lomio-chats","version":1,"exportedAt":1,"conversations":{}}""",
        """{"format":"lomio-chats","version":1,"exportedAt":1,"conversations":[null]}""",
        """{"format":"lomio-chats","version":1,"exportedAt":1,"conversations":[{"id":1}]}""",
        export("""{"id":"c","title":"t","createdAt":1,"updatedAt":2,"messages":[{"id":"m"}]}"""),
        export(chat("c", """{"id":"m","role":"user","content":5,"createdAt":1}""")),
        "\u0000\u0001",
      )
    for (b in bad) assertEquals(ChatArchive.NOT_LOMIO, assertRefused(b).message)
  }

  // --- hostile content that parses ---

  @Test
  fun aMessageIdOfAnotherChatIsNotOverwrittenOrMoved() = runTest {
    ChatArchive(db).importJson(export(chat("victim", message("m1", content = "original"))))
    // A crafted file reuses the victim's message id inside a new conversation.
    val result = ChatArchive(db).importJson(export(chat("attacker", message("m1", content = "forged"), message("m2", "m1"))))
    assertEquals(1, result.imported)
    val repo = ChatRepository(db)
    assertEquals("original", repo.message("m1")!!.content)
    assertEquals("victim", repo.message("m1")!!.conversationId)
    assertEquals("the other message of the new chat still arrives", "attacker", repo.message("m2")!!.conversationId)
  }

  @Test
  fun aMessageIdRepeatedAcrossConversationsOfOneFileKeepsTheFirst() = runTest {
    ChatArchive(db).importJson(export(chat("a", message("dup", content = "first")), chat("b", message("dup", content = "second"))))
    val m = ChatRepository(db).message("dup")!!
    assertEquals("first", m.content)
    assertEquals("a", m.conversationId)
  }

  @Test
  fun parentCyclesAndDanglingParentsDoNotHangTheirChat() = runTest {
    ChatArchive(db)
      .importJson(
        export(
          """{"id":"loop","title":"t","createdAt":1,"updatedAt":2,"leafId":"b","messages":[
            {"id":"a","parentId":"b","role":"user","content":"1","createdAt":1},
            {"id":"b","parentId":"a","role":"assistant","content":"2","createdAt":2},
            {"id":"self","parentId":"self","role":"user","content":"3","createdAt":3},
            {"id":"orphan","parentId":"nope","role":"user","content":"4","createdAt":4}]}"""
        )
      )
    val repo = ChatRepository(db)
    // Reading the chat back terminates and returns something sensible.
    assertTrue(repo.messages("loop").isNotEmpty())
  }

  @Test
  fun aFieldAtTheLimitIsStoredAndReadBack() = runTest {
    val big = "é".repeat(ChatArchive.MAX_FIELD_CHARS)
    ChatArchive(db).importJson(export(chat("big", message("m", content = big))))
    assertEquals(big.length, ChatRepository(db).message("m")!!.content.length)
  }

  @Test
  fun aFieldPastTheLimitIsRefusedBecauseTheRowCouldNotBeReadBack() = runTest {
    // A row over the database cursor window (2 MB) throws when read: the chat would never open again.
    val big = "x".repeat(ChatArchive.MAX_FIELD_CHARS + 1)
    assertEquals(ChatArchive.TOO_LARGE, assertRefused(export(chat("c", message("m", content = big)))).message)
    assertEquals(ChatArchive.TOO_LARGE, assertRefused(export(chat("c", message("m")).replace("t-c", big))).message)
    assertEquals(ChatArchive.TOO_LARGE, assertRefused(export(chat("c", """{"id":"m","role":"user","content":"x","reasoning":"$big","createdAt":1}"""))).message)
    // Nothing of the refused file was kept.
    assertEquals(null, ChatRepository(db).message("m"))
  }

  // --- fuzzing with fixed seeds ---

  @Test
  fun everyTruncationOfARealExportEndsInAnArchiveException() = runTest {
    val full = export(chat("c1", message("m1"), message("m2", "m1")), chat("c2", message("m3")))
    // A prefix of valid JSON is never a whole export; the whole thing imports.
    for (len in 0 until full.length) {
      try {
        ChatArchive(db).importJson(full.substring(0, len))
        fail("accepted a $len-char prefix")
      } catch (e: ArchiveException) {
        // refused with a message
      }
    }
    assertEquals(2, ChatArchive(db).importJson(full).imported)
  }

  @Test
  fun mutatedExportsEitherImportOrAreRefusedWithAMessage() = runTest {
    val full = export(chat("c1", message("m1"), message("m2", "m1")), chat("c2", message("m3")))
    var refused = 0
    for (seed in 0 until 300) {
      val rnd = Random(seed)
      val chars = full.toCharArray()
      repeat(1 + rnd.nextInt(4)) { chars[rnd.nextInt(chars.size)] = "{}[]\",:0-xé".random(rnd) }
      try {
        ChatArchive(db).importJson(String(chars))
      } catch (e: ArchiveException) {
        refused++
      }
    }
    assertTrue("only $refused of 300 mutations were refused", refused > 30)
  }
}
