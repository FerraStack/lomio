package dev.lomio

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.Intents.intended
import androidx.test.espresso.intent.Intents.intending
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lomio.data.StatsCodec
import dev.lomio.data.db.MessageRole
import dev.lomio.data.db.MessageStatus
import dev.lomio.data.settings.AppSettings
import dev.lomio.domain.GenerationSettings
import dev.lomio.domain.TextFiles
import dev.lomio.engine.ChatService
import dev.lomio.llama.ChatMessage
import dev.lomio.llama.EngineState
import dev.lomio.llama.InferenceEngine
import dev.lomio.llama.SamplingParams
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A text file attached end to end on the real engine: the attach button, the system document
 * picker (its intent answered with a real document from MediaStore, as it is another app), the
 * chip, Send, and a prompt that holds the file's text. A binary file is refused on the way. The
 * model's context is 256 tokens, so a long file is also shortened by the model's own tokenizer.
 */
@RunWith(AndroidJUnit4::class)
class TextFileChatTest {
  @get:Rule val compose = createAndroidComposeRule<MainActivity>()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val app
    get() = instrumentation.targetContext.applicationContext as LomioApp

  private val documents = mutableListOf<Uri>()

  private fun document(name: String, mime: String, bytes: ByteArray): Uri {
    val resolver = instrumentation.targetContext.contentResolver
    val values =
      ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
      }
    val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)) { "MediaStore refused $name" }
    documents += uri
    resolver.openOutputStream(uri)!!.use { it.write(bytes) }
    return uri
  }

  /** What this test created or changed, so the classes that run after it find the app as before. */
  private var previousSettings: AppSettings? = null
  private var modelId: String? = null
  private var chatId: String? = null

  @After
  fun tearDown() {
    runCatching { Intents.release() }
    documents.forEach { instrumentation.targetContext.contentResolver.delete(it, null, null) }
    val c = app.container
    runBlocking {
      chatId?.let { c.chats.delete(it) }
      modelId?.let {
        // The next class loads its own model and waits for one to be active: none must be left.
        c.modelManager.unload()
        c.models.delete(it)
      }
      previousSettings?.let { before -> c.settings.update { before } }
    }
  }

  /** The next pick returns [uri]. */
  private fun pick(uri: Uri) {
    intending(hasAction(Intent.ACTION_OPEN_DOCUMENT))
      .respondWith(Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri)))
    compose.onNodeWithContentDescription("Attach file").performClick()
  }

  private fun shown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

  private fun screenshot(name: String) {
    compose.waitForIdle()
    E2eShots.capture(name)
  }

  @Test
  fun attachesAFileAndThePromptHoldsItsText() {
    val c = app.container
    val dest = File(app.filesDir, "models/local/e2e-files.gguf")
    dest.parentFile!!.mkdirs()
    ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cat ${EndToEndChatTest.MODEL_ON_DEVICE}")).use { input ->
      FileOutputStream(dest).use { input.copyTo(it) }
    }
    assertTrue("model was not pushed", dest.length() > 1_000_000)
    runBlocking {
      previousSettings = c.settings.current()
      modelId = c.models.registerLocalFile(dest, displayName = MODEL_NAME).id
      c.settings.update {
        it.copy(
          onboardingDone = true,
          systemPrompt = "",
          generation = GenerationSettings.DEFAULTS.copy(maxTokens = 24, seed = 42, temperature = 0f),
          load = it.load.copy(nCtx = 256, nThreads = 2),
        )
      }
    }

    compose.onNodeWithContentDescription("Choose model").performClick()
    // The exact name is the picker's row; the empty chat's "Load <name>" button behind it only contains it.
    compose.waitUntil(10_000) { compose.onAllNodesWithText(MODEL_NAME).fetchSemanticsNodes().isNotEmpty() }
    compose.onAllNodesWithText(MODEL_NAME).onFirst().performClick()
    compose.waitUntil(120_000) { c.modelManager.engineState.value is EngineState.Loaded && c.modelManager.activeModelId.value == modelId }
    compose.waitUntil(60_000) { compose.onAllNodesWithText("Choose a model").fetchSemanticsNodes().isEmpty() }
    compose.waitUntil(30_000) { compose.onAllNodes(hasContentDescription("Attach file")).fetchSemanticsNodes().isNotEmpty() }

    Intents.init()
    // A binary file named like a text one is refused with a message, and nothing is attached.
    pick(document("lomio-e2e-binary.txt", "text/plain", byteArrayOf(0x50, 0x4B, 3, 4, 0, 0, 0, 1)))
    compose.waitUntil(15_000) { shown("it isn't text in UTF-8, UTF-16 or Windows-1251") }
    screenshot("e2e_files_1_refused")

    // A file far over a 256-token context is shortened, with the real tokenizer, and says so.
    val long = "name,amount\n" + (1..400).joinToString("") { "row$it,${it * 7}\n" }
    pick(document("lomio-e2e-long.csv", "text/csv", long.toByteArray()))
    compose.waitUntil(30_000) { shown("shortened") }
    val budget = TextFiles.tokenBudget(256, 24)
    screenshot("e2e_files_2_shortened")
    // The model's tokenizer did the cutting: the cost kept with the file is its count. The fallback
    // without a tokenizer would have recorded one token per byte instead.
    val shortened =
      File(app.filesDir, "text-drafts").listFiles()!!.mapNotNull { c.textDrafts.get(it.nameWithoutExtension) }
        .single { it.file.name == "lomio-e2e-long.csv" }
    val counted = runBlocking { c.engine.countTokens(shortened.file.text) }!!
    assertEquals(counted + TextFiles.WRAPPER_TOKENS, shortened.tokens)
    assertTrue("$counted tokens for ${shortened.file.text}", counted < TextFiles.utf8Bytes(shortened.file.text))
    assertTrue("$shortened is over $budget", shortened.tokens <= budget)
    compose.onNodeWithContentDescription("Remove lomio-e2e-long.csv").performClick()
    compose.waitUntil(10_000) { !shown("lomio-e2e-long.csv") }

    // A UTF-16 document that fits.
    val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + NOTES.toByteArray(Charsets.UTF_16LE)
    pick(document("lomio-e2e-notes.md", "text/markdown", bytes))
    compose.waitUntil(30_000) { shown("lomio-e2e-notes.md") }
    intended(hasAction(Intent.ACTION_OPEN_DOCUMENT), Intents.times(3))
    compose.onNode(hasSetTextAction() and hasText("Message")).performTextInput(QUESTION)
    screenshot("e2e_files_3_attached")

    val noteTokens = runBlocking { c.engine.countTokens(NOTES) }!!
    assertTrue("the notes must fit the budget: $noteTokens of $budget", noteTokens < budget - TextFiles.WRAPPER_TOKENS)

    compose.onNodeWithContentDescription("Send").performClick()
    compose.waitUntil(30_000) { runBlocking { c.chats.observeHistory("").first() }.firstOrNull()?.title == QUESTION }
    compose.waitUntil(180_000) { !c.chatService.isBusy }
    compose.waitUntil(15_000) { shown("tok/s") }
    screenshot("e2e_files_4_answer")

    val conversationId = runBlocking { c.chats.observeHistory("").first() }.first().id
    chatId = conversationId
    val messages = runBlocking { c.chats.messages(conversationId) }
    val user = messages.first { it.role == MessageRole.USER }
    assertEquals(QUESTION, user.content)
    val file = TextFiles.decodeStored(user.files).single()
    assertEquals("lomio-e2e-notes.md", file.name)
    assertEquals(NOTES, file.text)
    assertEquals(bytes.size.toLong(), file.sizeBytes)
    val reply = messages.last()
    assertEquals(MessageStatus.COMPLETE, reply.status)
    // The native prompt holds the file: it is longer than the file's tokens and the question's together.
    val questionTokens = runBlocking { c.engine.countTokens(QUESTION) }!!
    val stats = StatsCodec.decode(reply.statsJson)!!
    assertTrue(
      "the file is missing from the prompt: ${stats.promptTokens} < $noteTokens + $questionTokens",
      stats.promptTokens >= noteTokens + questionTokens,
    )

    // And what the engine is handed, read from the stored chat by the same code, holds the text.
    var handed: List<ChatMessage> = emptyList()
    val recording =
      object : InferenceEngine by c.engine {
        override fun chat(messages: List<ChatMessage>, sampling: SamplingParams, enableThinking: Boolean, cacheKey: String?) =
          c.engine.chat(messages, sampling, enableThinking, cacheKey).also { handed = messages }
      }
    val service = ChatService(recording, { c.modelManager.activeModelId.value }, c.chats, c.models, c.settings, c.scope)
    assertTrue(service.regenerate(conversationId))
    runBlocking { withTimeout(180_000) { while (service.isBusy) delay(50) } }
    val prompt = handed.single { it.role == "user" }.content
    assertTrue(prompt, prompt.contains(NOTES.trim()))
    assertTrue(prompt, prompt.endsWith(QUESTION))
  }

  companion object {
    const val MODEL_NAME = "Stories 15M (files e2e)"
    const val NOTES = "# Garden\nThe red key opens the shed.\n"
    const val QUESTION = "Which key opens it?"
  }
}
