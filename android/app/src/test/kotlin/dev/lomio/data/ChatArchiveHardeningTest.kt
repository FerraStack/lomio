package dev.lomio.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.MessageRole
import dev.lomio.data.transfer.ArchiveException
import dev.lomio.data.transfer.ArchiveRowTooLargeException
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

  /** The stored size of one message row, as the importer measures it. */
  private fun bytesOf(vararg texts: String?) = texts.sumOf { ChatArchive.utf8Size(it) + 16 }

  @Test
  fun aRowJustUnderTheBudgetIsStoredAndReadBack() = runTest {
    // Three-byte characters: the budget is bytes of the whole row, not characters of one field.
    val fixed = bytesOf("m", "c", null, "user", "", null, "COMPLETE", null, null)
    val big = "€".repeat(((ChatArchive.MAX_ROW_BYTES - fixed) / 3).toInt())
    ChatArchive(db).importJson(export(chat("c", message("m", content = big))))
    assertEquals(big.length, ChatRepository(db).message("m")!!.content.length)
  }

  @Test
  fun aRowOverTheBudgetIsRefusedBecauseItCouldNotBeReadBackAndNothingIsKept() = runTest {
    // A row over the database cursor window (2 MiB) throws when read: the chat would never open again.
    val big = "x".repeat(ChatArchive.MAX_ROW_BYTES + 1)
    assertEquals(ChatArchive.TOO_LARGE, assertRefused(export(chat("c", message("m", content = big)))).message)
    assertEquals(ChatArchive.TOO_LARGE, assertRefused(export(chat("c", message("m")).replace("t-c", big))).message)
    assertEquals(ChatArchive.TOO_LARGE, assertRefused(export(chat("c", """{"id":"m","role":"user","content":"x","reasoning":"$big","createdAt":1}"""))).message)
    assertEquals(null, ChatRepository(db).message("m"))
    assertEquals(null, db.conversations().get("c"))
  }

  @Test
  fun anIdParentOrLeafTooBigForTheRowIsRefusedAsAWholeFileEvenWithShortContent() = runTest {
    val id = "i".repeat(2 * 1024 * 1024) // 2 MiB: fits the archive cap, not a cursor window
    // The message id, its parent link, the chat's leaf and the chat's own id.
    val files =
      listOf(
        export(chat("c", message("ok"), message(id))),
        export(chat("c", message("ok"), message("m2", parent = id))),
        export(chat("c", message("ok")).replace(""""createdAt":1,"updatedAt""", """"leafId":"$id","createdAt":1,"updatedAt""")),
        export(chat(id, message("ok"))),
      )
    for (f in files) assertEquals(ChatArchive.TOO_LARGE, assertRefused(f).message)
    // Atomic: the valid first message of each refused file was not kept either.
    assertEquals(null, ChatRepository(db).message("ok"))
    assertEquals(null, db.conversations().get("c"))
  }

  @Test
  fun aLaterBadRowRefusesTheWholeFileIncludingEarlierGoodChats() = runTest {
    val big = "x".repeat(ChatArchive.MAX_ROW_BYTES)
    assertEquals(ChatArchive.TOO_LARGE, assertRefused(export(chat("good", message("g1")), chat("bad", message("b1", content = big)))).message)
    assertEquals(null, db.conversations().get("good"))
    assertEquals(null, ChatRepository(db).message("g1"))
  }

  @Test
  fun aPromptOfTwoHundredThousandAndOneCharactersSurvivesARealExportAndImport() = runTest {
    // What the send path stores: no length limit, 200,001 characters of ordinary text.
    val prompt = "Привіт, світе! ".repeat(14_000).take(200_001)
    assertEquals(200_001, prompt.length)
    val chats = ChatRepository(db)
    val conversation = chats.create(null)
    chats.addMessage(conversation.id, MessageRole.USER, prompt)
    chats.addMessage(conversation.id, MessageRole.ASSISTANT, "ok", modelId = null)
    val text = ChatArchive(db).exportJson()

    // A second, empty database: the file travels to another phone.
    val other = LomioDatabase.inMemory(ApplicationProvider.getApplicationContext())
    try {
      val result = ChatArchive(other).importJson(text)
      assertEquals(1, result.imported)
      val back = other.messages().list(conversation.id)
      assertEquals(listOf(prompt, "ok"), back.map { it.content })
      assertEquals(db.messages().list(conversation.id).map { it.id }, back.map { it.id })
      // And it exports again to the same content: the round trip is stable.
      assertEquals(text.length, ChatArchive(other).exportJson().length)
    } finally {
      other.close()
    }
  }

  @Test
  fun everyMessageTheAppCanWriteInOneRowIsAccepted() = runTest {
    // A user prompt, a long reply with its reasoning and a stats record, at 3 bytes a character.
    val body = "€".repeat(200_000)
    val chats = ChatRepository(db)
    val c = chats.create(null)
    chats.addMessage(c.id, MessageRole.USER, body)
    val reply = chats.addMessage(c.id, MessageRole.ASSISTANT, body)
    db.messages().finish(reply.id, body, body, dev.lomio.data.db.MessageStatus.COMPLETE, null)
    val text = ChatArchive(db).exportJson()
    val other = LomioDatabase.inMemory(ApplicationProvider.getApplicationContext())
    try {
      assertEquals(1, ChatArchive(other).importJson(text).imported)
    } finally {
      other.close()
    }
  }

  // --- whatever is exported can be restored ---

  private suspend fun seed(vararg contents: String, title: String = "t"): String {
    val chats = ChatRepository(db)
    val c = chats.create(null, title)
    contents.forEach { chats.addMessage(c.id, MessageRole.USER, it) }
    return c.id
  }

  private suspend fun withOtherDatabase(block: suspend (LomioDatabase) -> Unit) {
    val other = LomioDatabase.inMemory(ApplicationProvider.getApplicationContext())
    try {
      block(other)
    } finally {
      other.close()
    }
  }

  @Test
  fun anExportExactlyAtTheSizeLimitRestoresAndOneByteMoreIsRefusedBeforeWriting() = runTest {
    // Two- and one-byte characters and characters JSON escapes: the limit is on the finished file.
    val id = seed("ї".repeat(2_000), "line\n\"quoted\"\\".repeat(100))
    val size = ChatArchive(db, clock = { 1 }).exportJson().toByteArray().size.toLong()

    val atLimit = ChatArchive(db, clock = { 1 }, maxFileBytes = size).exportJson()
    assertEquals(size, atLimit.toByteArray().size.toLong())
    withOtherDatabase { other ->
      val read = ChatArchive.readLimited(ByteArrayInputStream(atLimit.toByteArray()), max = size)
      assertEquals(1, ChatArchive(other, maxFileBytes = size).importJson(read).imported)
      assertEquals(db.messages().list(id).map { it.content }, other.messages().list(id).map { it.content })
    }

    try {
      ChatArchive(db, clock = { 1 }, maxFileBytes = size - 1).exportJson()
      fail("exported a file that the same limit would refuse")
    } catch (e: ArchiveException) {
      assertEquals(ChatArchive.EXPORT_TOO_LARGE, e.message)
    }
  }

  @Test
  fun sixtyFiveRowsOfOneMebibyteAreRefusedAtExportNotAtRestore() = runTest {
    val row = "x".repeat(1 shl 20)
    val id = seed()
    val chats = ChatRepository(db)
    repeat(65) { chats.addMessage(id, MessageRole.USER, row) }
    try {
      ChatArchive(db).exportJson()
      fail("wrote a backup over the import limit")
    } catch (e: ArchiveException) {
      assertEquals(ChatArchive.EXPORT_TOO_LARGE, e.message)
    }
  }

  @Test
  fun aRowAtTheBudgetRoundTripsAndOneByteOverRefusesTheExportNamingTheChat() = runTest {
    val chats = ChatRepository(db)
    val id = seed("", title = "Long paste")
    val stored = db.messages().list(id).single()
    val fixed = bytesOf(stored.id, id, stored.parentId, "user", "", null, "COMPLETE", null, null)
    db.messages().upsert(stored.copy(content = "x".repeat((ChatArchive.MAX_ROW_BYTES - fixed).toInt())))
    val text = ChatArchive(db).exportJson()
    withOtherDatabase { other -> assertEquals(1, ChatArchive(other).importJson(text).imported) }

    db.messages().upsert(chats.message(stored.id)!!.let { it.copy(content = it.content + "x") })
    try {
      ChatArchive(db).exportJson()
      fail("exported a message that no import accepts")
    } catch (e: ArchiveRowTooLargeException) {
      assertEquals("Long paste", e.chatTitle)
    }
    // Another chat on its own still exports.
    val small = seed("hi", title = "Small")
    assertTrue(ChatArchive(db).exportJson(listOf(small)).contains("Small"))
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
