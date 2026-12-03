package dev.lomio.ui.chat

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.data.ChatRepository
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.MessageRole
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A Rename, System prompt or message Delete dialog is opened in chat A. A launcher shortcut makes
 * chat B the open one; the dialog's Save/Delete is then delivered with A's id before it is
 * recomposed away. Neither chat may change.
 */
@RunWith(AndroidJUnit4::class)
class ChatEditsTest {
  private lateinit var db: LomioDatabase
  private lateinit var chats: ChatRepository
  private var open: String? = null
  private lateinit var edits: ChatEdits

  @Before
  fun setUp() {
    db = LomioDatabase.inMemory(ApplicationProvider.getApplicationContext())
    var clock = 1_000L
    chats = ChatRepository(db) { clock++ }
    edits = ChatEdits(chats) { open }
  }

  @After fun tearDown() = db.close()

  private suspend fun twoChats(): Pair<String, String> {
    val a = chats.create(null).id
    val b = chats.create(null).id
    chats.rename(a, "Garden")
    chats.rename(b, "Trip")
    chats.setSystemPrompt(a, "Answer as a gardener")
    chats.setSystemPrompt(b, "Answer as a guide")
    return a to b
  }

  @Test
  fun staleRenameAndSystemPromptAfterAShortcutSwitchChangeNeitherChat() = runTest {
    val (a, b) = twoChats()
    open = a
    open = b // the shortcut switch, before the old dialog's Save arrives
    edits.rename(a, "Hijacked")
    edits.setSystemPrompt(a, "Hijacked prompt")
    assertEquals("Garden", chats.conversation(a)?.title)
    assertEquals("Answer as a gardener", chats.conversation(a)?.systemPrompt)
    assertEquals("Trip", chats.conversation(b)?.title)
    assertEquals("Answer as a guide", chats.conversation(b)?.systemPrompt)
  }

  @Test
  fun staleMessageDeleteAfterAShortcutSwitchKeepsTheMessages() = runTest {
    val (a, b) = twoChats()
    val inA = chats.addMessage(a, MessageRole.USER, "Plan the garden beds")
    val inB = chats.addMessage(b, MessageRole.USER, "Plan the orchard")
    open = b
    edits.deleteMessage(a, inA.id)
    edits.deleteMessage(b, inA.id)
    assertEquals(listOf("Plan the garden beds"), chats.observeMessages(a).first().map { it.content })
    assertEquals(listOf("Plan the orchard"), chats.observeMessages(b).first().map { it.content })
    assertEquals(inB.id, chats.observeMessages(b).first().single().id)
  }

  @Test
  fun writesForTheOpenChatStillApply() = runTest {
    val (a, b) = twoChats()
    val msg = chats.addMessage(a, MessageRole.USER, "Plan the garden beds")
    open = a
    edits.rename(a, "Beds")
    edits.setSystemPrompt(a, "Be brief")
    edits.deleteMessage(a, msg.id)
    assertEquals("Beds", chats.conversation(a)?.title)
    assertEquals("Be brief", chats.conversation(a)?.systemPrompt)
    assertEquals(emptyList<String>(), chats.observeMessages(a).first().map { it.content })
    assertEquals("Trip", chats.conversation(b)?.title)
  }

  @Test
  fun nothingIsWrittenWhenNoChatIsOpen() = runTest {
    val (a, _) = twoChats()
    open = null
    edits.rename(a, "Hijacked")
    assertEquals("Garden", chats.conversation(a)?.title)
    assertNull(open)
  }
}
