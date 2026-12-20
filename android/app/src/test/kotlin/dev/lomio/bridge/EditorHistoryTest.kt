package dev.lomio.bridge

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ferrastack.local.LocalChat
import dev.lomio.data.ChatRepository
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.MessageRole
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditorHistoryTest {
  private lateinit var db: LomioDatabase
  private lateinit var chats: ChatRepository
  private lateinit var editor: EditorHistory

  @Before fun open() {
    db = LomioDatabase.inMemory(ApplicationProvider.getApplicationContext())
    chats = ChatRepository(db)
    editor = EditorHistory(db, chats)
  }

  @After fun close() = db.close()

  @Test fun newLinkAppendsOnceAndRefusesDivergingTurns() = runBlocking {
    val pair = listOf("Sort", "sorted()")
    val id = editor.save(null, null, 0, pair, null)
    val more = pair + listOf("Reverse", "reversed()")
    repeat(2) { assertEquals(id, editor.save(id, id, 2, more, null)) }
    assertEquals(more, editor.read(id))
    chats.addMessage(id, MessageRole.USER, "Another question")
    chats.addMessage(id, MessageRole.ASSISTANT, "Another reply")
    val conflicting = runCatching { editor.save(id, id, 4, more + listOf("stale", "new"), null) }
    assertEquals("conflict", (conflicting.exceptionOrNull() as BridgeProblem).reason)
    assertEquals(more + listOf("Another question", "Another reply"), editor.read(id))
    val unrelated = chats.create(null, "Private").id
    assertTrue(runCatching { editor.save(id, unrelated, 0, more, null) }.isFailure)
    assertTrue(chats.messages(unrelated).isEmpty())
    chats.delete(id)
    assertTrue(runCatching { editor.read(id) }.isFailure)
  }

  @Test fun attachmentsAreNotExposedOrUsedAsPlainText() = runBlocking {
    val id = chats.create(null).id
    chats.addMessage(id, MessageRole.USER, "look", attachments = listOf("test.jpeg"))
    chats.addMessage(id, MessageRole.ASSISTANT, "ok")
    assertEquals("text_only", (runCatching { editor.read(id) }.exceptionOrNull() as BridgeProblem).reason)
  }

  @Test fun onlyBoundedAlternatingTurnsAreAccepted() {
    assertTrue(LocalChat.valid(listOf("user"), false))
    assertTrue(LocalChat.valid(listOf("user", "assistant"), true))
    assertFalse(LocalChat.valid(listOf("user", "assistant"), false))
    assertFalse(LocalChat.valid(listOf("x".repeat(64_001)), false))
    assertFalse(LocalChat.valid(List(50) { "x" }, true))
    assertFalse(LocalChat.valid(listOf("  "), false))
    assertFalse(LocalChat.trusted(ApplicationProvider.getApplicationContext(), "ferride", true, 1))
  }
}
