package dev.lomio.engine

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.data.ChatRepository
import dev.lomio.data.GgufReader
import dev.lomio.data.ModelRepository
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.MessageRole
import dev.lomio.data.db.MessageStatus
import dev.lomio.data.db.ModelEntity
import dev.lomio.data.db.ModelSource
import dev.lomio.data.db.ModelState
import kotlinx.coroutines.runBlocking
import dev.lomio.data.download.DownloadScheduler
import dev.lomio.data.settings.SettingsRepository
import dev.lomio.domain.ContextUsage
import dev.lomio.domain.ContextWindow
import dev.lomio.domain.TextFile
import dev.lomio.domain.TextFiles
import dev.lomio.llama.EngineState
import dev.lomio.llama.StopReason
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatServiceTest {
  @get:Rule val tmp = TemporaryFolder()

  private lateinit var db: LomioDatabase
  private lateinit var chats: ChatRepository
  private val engine = FakeEngine()
  private var activeModel: String? = "m1"

  @Before
  fun setUp() {
    db = LomioDatabase.inMemory(ApplicationProvider.getApplicationContext())
    chats = ChatRepository(db)
    // conversation.model_id is a foreign key: the model must exist.
    runBlocking {
      db.models().upsert(
        ModelEntity(id = "m1", source = ModelSource.LOCAL, displayName = "m1", sizeBytes = 1, state = ModelState.READY, createdAt = 1)
      )
    }
  }

  @After fun tearDown() = db.close()

  private fun TestScope.service(text: EngineText = EngineText()): ChatService {
    val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    val settings =
      SettingsRepository(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "s.preferences_pb") })
    val models = ModelRepository(ctx, db, DownloadScheduler(ctx), GgufReader { null })
    lastSettings = settings
    return ChatService(engine, { activeModel }, chats, models, settings, backgroundScope, text)
  }

  private lateinit var lastSettings: SettingsRepository

  @Test
  fun theUntouchedDefaultSystemPromptIsSentInTheAppsLanguage() = runTest {
    val s = service(EngineText(defaultSystemPrompt = "Ты — полезный ассистент."))
    val c = chats.create("m1")
    assertTrue(s.send(c.id, "hi"))
    s.awaitIdle()
    assertEquals("Ты — полезный ассистент.", engine.lastMessages.first { it.role == "system" }.content)

    // Once the user has written their own prompt, it is sent as is.
    lastSettings.update { it.copy(systemPrompt = "Answer in haiku.") }
    assertTrue(s.send(c.id, "again"))
    s.awaitIdle()
    assertEquals("Answer in haiku.", engine.lastMessages.first { it.role == "system" }.content)
  }

  /** Waits in real time: Room runs on its own threads, so virtual-time timeouts would misfire. */
  private suspend fun <T> real(block: suspend () -> T): T = withContext(Dispatchers.Default) { withTimeout(10_000) { block() } }

  private suspend fun ChatService.awaitIdle() = real { while (isBusy || state.value.isGenerating) delay(10) }

  @Test
  fun doubleTapSendStartsOnlyOneGeneration() = runTest {
    val s = service()
    val c = chats.create("m1")
    engine.gate = CompletableDeferred()
    assertTrue(s.send(c.id, "hi"))
    assertFalse("second send while busy must be rejected", s.send(c.id, "hi"))
    real { s.state.first { it.isGenerating } }
    assertFalse(s.send(c.id, "again"))
    engine.gate!!.complete(Unit)
    s.awaitIdle()
    assertEquals(1, engine.chatCalls)
    assertEquals("the chat id keys the prompt cache", c.id, engine.lastCacheKey)
    val msgs = chats.messages(c.id)
    assertEquals(listOf(MessageRole.USER, MessageRole.ASSISTANT), msgs.map { it.role })
    assertEquals("Hello", msgs[1].content)
    assertEquals(MessageStatus.COMPLETE, msgs[1].status)
  }

  private fun info(vision: Boolean) =
    dev.lomio.llama.ModelInfo("fake", "llama", 1, 1, 8192, 4096, 16, null, false, supportsVision = vision)

  @Test
  fun imagesReachAVisionModelOnly() = runTest {
    val img = tmp.newFile("cat.jpg")
    chats = ChatRepository(db, attachmentPath = { File(tmp.root, it).path })
    val s = service()
    val c = chats.create("m1")

    // Text-only model: the image stays in the chat but the model gets the text alone.
    engine.state.value = EngineState.Loaded("/m", info(vision = false))
    assertTrue(s.send(c.id, "What is this?", attachments = listOf("cat.jpg")))
    s.awaitIdle()
    assertEquals(listOf("cat.jpg"), dev.lomio.data.Attachments.decode(chats.messages(c.id)[0].attachments))
    assertEquals(emptyList<String>(), engine.lastMessages.last().images)

    // Vision model: the image path goes with the message, before the text.
    engine.state.value = EngineState.Loaded("/m", info(vision = true))
    assertTrue(s.regenerate(c.id))
    s.awaitIdle()
    val user = engine.lastMessages.last { it.role == "user" }
    assertEquals("What is this?", user.content)
    assertEquals(listOf(img.path), user.images)

    // An image-only message is sent too (no text).
    assertTrue(s.send(c.id, "", attachments = listOf("cat.jpg")))
    s.awaitIdle()
    val last = engine.lastMessages.last()
    assertEquals("user", last.role)
    assertEquals("", last.content)
    assertEquals(listOf(img.path), last.images)
    assertEquals(3, engine.chatCalls)
  }

  private val notes = TextFile("notes.txt", 24, "The door code is 4417.")

  @Test
  fun anAttachedFilesTextReachesThePromptAndStaysForFollowUps() = runTest {
    val s = service()
    val c = chats.create("m1")
    assertTrue(s.send(c.id, "What is the code?", files = listOf(notes)))
    s.awaitIdle()
    val expected = "Attached file: notes.txt\n```\nThe door code is 4417.\n```\n\nWhat is the code?"
    assertEquals(expected, engine.lastMessages.last { it.role == "user" }.content)
    // The message keeps the user's own text; the file is beside it.
    val stored = chats.messages(c.id).first()
    assertEquals("What is the code?", stored.content)
    assertEquals(listOf(notes), TextFiles.decodeStored(stored.files))

    assertTrue(s.send(c.id, "Again?"))
    s.awaitIdle()
    assertEquals(listOf(expected, "Again?"), engine.lastMessages.filter { it.role == "user" }.map { it.content })
    assertTrue(s.regenerate(c.id))
    s.awaitIdle()
    assertEquals(listOf(expected, "Again?"), engine.lastMessages.filter { it.role == "user" }.map { it.content })
  }

  @Test
  fun aMessageOfOnlyAFileIsSentAndNamesTheChat() = runTest {
    val s = service()
    val c = chats.create("m1")
    assertTrue(s.send(c.id, "", files = listOf(notes)))
    s.awaitIdle()
    assertEquals("notes.txt", chats.conversation(c.id)!!.title)
    assertTrue(engine.lastMessages.last().content.contains("The door code is 4417."))
    assertFalse("nothing at all is still not sent", s.send(c.id, "  "))
  }

  @Test
  fun editingAQuestionKeepsItsFiles() = runTest {
    val s = service()
    val c = chats.create("m1")
    s.send(c.id, "first", files = listOf(notes))
    s.awaitIdle()
    assertTrue(s.edit(c.id, chats.messages(c.id).first().id, "second"))
    s.awaitIdle()
    assertEquals(listOf(notes), TextFiles.decodeStored(chats.messages(c.id).first().files))
    assertTrue(engine.lastMessages.last().content.endsWith("\n\nsecond"))
    assertTrue(engine.lastMessages.last().content.contains("4417"))
    // Even with the text removed, the files are enough of a message.
    assertTrue(s.edit(c.id, chats.messages(c.id).first().id, ""))
    s.awaitIdle()
    assertEquals("", chats.messages(c.id).first().content)
    assertEquals(3, engine.chatCalls)
  }

  /** A file that the byte estimate says is too big for the window, but the tokenizer says is small. */
  private val roomy = TextFile("big.txt", 12_000, "word ".repeat(2_400))

  private suspend fun TestScope.followUp(s: ChatService): List<String> {
    engine.state.value = EngineState.Loaded("/m", info(vision = false)) // 4096 tokens
    val c = chats.create("m1")
    s.send(c.id, "read it", files = listOf(roomy))
    s.awaitIdle()
    s.send(c.id, "and now?")
    s.awaitIdle()
    return engine.lastMessages.filter { it.role == "user" }.map { it.content.substringAfterLast('\n') }
  }

  @Test
  fun theTokenizerDecidesWhetherAnEarlierFileStillFits() = runTest {
    engine.tokenizer = { it.length / 6 } // about 2,000 tokens: fits beside the reply's room
    assertEquals(listOf("read it", "and now?"), followUp(service()))
  }

  /** Chats with one file per turn, then a last question: what that last turn tokenized and sent. */
  private suspend fun TestScope.lastTurnAfter(sizes: List<Int>, count: (String) -> Int): List<String> {
    engine.state.value = EngineState.Loaded("/m", info(vision = false)) // 4096 tokens, 3072 for the prompt
    val tokenized = mutableListOf<String>()
    engine.tokenizer = { tokenized += it; count(it) }
    val s = service()
    val c = chats.create("m1")
    sizes.forEachIndexed { i, chars ->
      s.send(c.id, "q$i", files = listOf(TextFile("f$i.txt", chars.toLong(), "x".repeat(chars))))
      s.awaitIdle()
    }
    tokenized.clear()
    s.send(c.id, "last")
    s.awaitIdle()
    return tokenized.map { it.substringAfterLast('\n') }
  }

  private fun keptTurns() = engine.lastMessages.filter { it.role == "user" }.map { it.content.substringAfterLast('\n') }

  @Test
  fun filesAreCountedNewestFirstAndOnlyUntilTheRoomIsSpent() = runTest {
    // At 4 chars a token: 100, 2,500, 450 and 450 tokens. The second does not fit beside the newer
    // two; the first is behind it, so it is dropped without being counted, small as it is.
    val tokenized = lastTurnAfter(listOf(400, 10_000, 1_800, 1_800)) { it.length / 4 }
    assertEquals(listOf("q3", "q2", "q1"), tokenized)
    assertEquals(listOf("q2", "q3", "last"), keptTurns())
  }

  @Test
  fun aLongChatOfFilesCostsOneCountPerKeptFileAndOneMore() = runTest {
    // The review's case: ten turns, each with a file of about 2,250 tokens; one fits, two do not.
    val tokenized = lastTurnAfter(List(10) { 9_000 }) { it.length / 4 }
    assertEquals(listOf("q9", "q8"), tokenized)
    assertEquals(listOf("q9", "last"), keptTurns())
  }

  @Test
  fun aTokenizerThatFailsIsNotAskedAboutEveryFileEither() = runTest {
    // Each failed count falls back to the byte estimate (2,000 bytes = 800 tokens), which spends the room.
    val tokenized = lastTurnAfter(List(10) { 2_000 }) { error("busy") }
    assertEquals(listOf("q9", "q8", "q7", "q6"), tokenized)
    assertEquals(listOf("q7", "q8", "q9", "last"), keptTurns())
  }

  @Test
  fun summarizingCountsOnlyTheFilesItsSmallerRoomReaches() = runTest {
    engine.state.value = EngineState.Loaded("/m", info(vision = false))
    var counts = 0
    engine.tokenizer = { counts++; it.length / 4 }
    val s = service()
    val c = chats.create("m1")
    repeat(6) { chats.addMessage(c.id, MessageRole.USER, "q$it", files = listOf(TextFile("f.txt", 9_000, "x".repeat(9_000)))) }
    assertTrue(s.summarize(c.id))
    s.awaitIdle()
    assertEquals(2, counts)
    assertEquals(listOf("q5", ContextUsage.SUMMARY_INSTRUCTION.substringAfterLast('\n')), keptTurns())
  }

  @Test
  fun withoutATokenizerTheByteEstimateDecides() = runTest {
    // 12,000 bytes / 2.5 = 4,800 tokens: over the window, so the older turn is left out.
    assertEquals(listOf("and now?"), followUp(service()))
  }

  @Test
  fun regenerateKeepsTheOldReplyAsAVersion() = runTest {
    val s = service()
    val c = chats.create("m1")
    s.send(c.id, "hi")
    s.awaitIdle()
    val first = chats.messages(c.id).last()
    assertTrue(s.regenerate(c.id))
    s.awaitIdle()
    val shown = chats.observeMessages(c.id).first()
    assertEquals(listOf(MessageRole.USER, MessageRole.ASSISTANT), shown.map { it.role })
    assertEquals(1 to 2, shown[1].versionIndex to shown[1].versionCount)
    assertEquals(3, chats.allMessages(c.id).size)
    // The model only saw the question, not the old reply.
    assertEquals(listOf("user"), engine.lastMessages.filter { it.role != "system" }.map { it.role })
    // ‹ goes back to the first reply.
    chats.stepVersion(c.id, shown[1].id, -1)
    assertEquals(first.id, chats.messages(c.id).last().id)
  }

  @Test
  fun editAddsAVersionOfTheQuestionAndAnswersIt() = runTest {
    val s = service()
    val c = chats.create("m1")
    s.send(c.id, "first question")
    s.awaitIdle()
    val question = chats.messages(c.id).first()
    assertTrue(s.edit(c.id, question.id, "second question"))
    s.awaitIdle()
    val shown = chats.observeMessages(c.id).first()
    assertEquals(listOf("second question", "Hello"), shown.map { it.content })
    assertEquals(1 to 2, shown[0].versionIndex to shown[0].versionCount)
    assertEquals(listOf("second question"), engine.lastMessages.filter { it.role == "user" }.map { it.content })
    assertEquals(4, chats.allMessages(c.id).size)
  }

  @Test
  fun editWithAnotherChatsMessageLeavesBothChatsUnchanged() = runTest {
    val s = service()
    val a = chats.create("m1")
    val b = chats.create("m1")
    val aq = chats.addMessage(a.id, MessageRole.USER, "a1")
    val aa = chats.addMessage(a.id, MessageRole.ASSISTANT, "a answer")
    val aq2 = chats.addMessage(a.id, MessageRole.USER, "a2")
    chats.addMessage(b.id, MessageRole.USER, "b1")
    chats.addMessage(b.id, MessageRole.ASSISTANT, "b answer")
    val aBefore = chats.allMessages(a.id).map { it.id }
    val bBefore = chats.allMessages(b.id).map { it.id }
    val bPath = chats.messages(b.id).map { it.content }

    // A stale submit: the edit target belongs to A but the open chat is B.
    s.edit(b.id, aq2.id, "stale", true)
    s.awaitIdle()

    assertEquals(aBefore, chats.allMessages(a.id).map { it.id })
    assertEquals(bBefore, chats.allMessages(b.id).map { it.id })
    assertEquals(bPath, chats.messages(b.id).map { it.content })
    assertEquals(listOf("a1", "a answer", "a2"), chats.messages(a.id).map { it.content })
    assertEquals(0, engine.chatCalls)
    assertEquals(aa.id, chats.message(aq2.id)?.parentId)
    assertEquals(aq.id, chats.message(aa.id)?.parentId)
  }

  @Test(expected = IllegalArgumentException::class)
  fun addingUnderAParentFromAnotherChatIsRejected() = runTest {
    val a = chats.create("m1")
    val b = chats.create("m1")
    val q = chats.addMessage(a.id, MessageRole.USER, "q")
    chats.addMessage(b.id, MessageRole.USER, "x", parent = ChatRepository.Parent.Of(q.id))
  }

  @Test
  fun summarizeAndContinueReplacesEarlierTurnsWithANote() = runTest {
    val s = service()
    val c = chats.create("m1")
    chats.addMessage(c.id, MessageRole.USER, "My cat is called Miso.")
    chats.addMessage(c.id, MessageRole.ASSISTANT, "Nice name!")

    assertTrue(s.summarize(c.id))
    s.awaitIdle()
    // The request is the chat plus the instruction (so it reuses the chat's KV cache).
    assertEquals(ContextUsage.SUMMARY_INSTRUCTION, engine.lastMessages.last().content)
    assertTrue(engine.lastMessages.any { it.content == "My cat is called Miso." })
    val note = chats.messages(c.id).last()
    assertEquals(MessageRole.SYSTEM, note.role)
    assertEquals(MessageStatus.COMPLETE, note.status)
    assertEquals("Hello", note.content) // FakeEngine's reply

    // The next turn sees the note (inside the system message) instead of the earlier turns.
    assertTrue(s.send(c.id, "What is my cat called?"))
    s.awaitIdle()
    val sent = engine.lastMessages
    assertEquals("system", sent.first().role)
    assertTrue(sent.first().content.endsWith(ContextUsage.SUMMARY_PREFIX + "Hello"))
    assertEquals(listOf("system", "user"), sent.map { it.role })
    assertEquals("What is my cat called?", sent.last().content)
    // The earlier turns stay in the chat.
    assertEquals(5, chats.messages(c.id).size)
  }

  @Test
  fun editWithoutModelKeepsHistory() = runTest {
    val s = service()
    val c = chats.create(null)
    val u = chats.addMessage(c.id, MessageRole.USER, "question")
    chats.addMessage(c.id, MessageRole.ASSISTANT, "answer")
    activeModel = null
    s.edit(c.id, u.id, "edited")
    s.awaitIdle()
    assertEquals(listOf("question", "answer"), chats.messages(c.id).map { it.content })
    assertEquals("Load a model first", s.state.value.error)
    assertEquals(0, engine.chatCalls)
  }

  @Test
  fun longChatsAreTrimmedToTheContext() = runTest {
    val s = service()
    engine.state.value = EngineState.Loaded("/m", dev.lomio.llama.ModelInfo("x", null, 0, 0, 0, 1024, 0, null, false))
    val c = chats.create("m1")
    repeat(60) {
      chats.addMessage(c.id, MessageRole.USER, "question $it " + "q".repeat(300))
      chats.addMessage(c.id, MessageRole.ASSISTANT, "answer $it " + "a".repeat(300))
    }
    s.send(c.id, "latest")
    s.awaitIdle()
    val sent = engine.lastMessages
    assertEquals("system", sent.first().role)
    assertEquals("latest", sent.last().content)
    assertTrue(sent.size < 121)
    assertTrue(sent.sumOf(ContextWindow::estimateTokens) <= 1024 - ContextWindow.reserveFor(1024, -1))
  }

  @Test
  fun errorStopReasonIsStoredAsError() = runTest {
    val s = service()
    engine.stopReason = StopReason.ERROR
    val c = chats.create("m1")
    s.send(c.id, "hi")
    s.awaitIdle()
    assertEquals(MessageStatus.ERROR, chats.messages(c.id).last().status)
  }

  @Test
  fun engineFailureSettlesStateAndMessage() = runTest {
    val s = service()
    engine.failWith = IllegalStateException("native boom")
    val c = chats.create("m1")
    s.send(c.id, "hi")
    s.awaitIdle()
    val last = chats.messages(c.id).last()
    assertEquals(MessageStatus.ERROR, last.status)
    assertEquals("native boom", s.state.value.error)
    assertFalse(s.state.value.isGenerating)
  }
}
