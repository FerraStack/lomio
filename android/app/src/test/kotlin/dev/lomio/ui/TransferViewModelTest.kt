package dev.lomio.ui

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.R
import dev.lomio.data.ChatRepository
import dev.lomio.data.db.LomioDatabase
import dev.lomio.data.db.MessageRole
import dev.lomio.data.transfer.ChatArchive
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLog

/**
 * What an export leaves behind in the document the file picker created for it: the real view model,
 * archive and database against a content provider standing in for the picked location.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class TransferViewModelTest {
  @get:Rule val tmp = TemporaryFolder()

  private val ctx: Context = ApplicationProvider.getApplicationContext()
  private lateinit var db: LomioDatabase
  private lateinit var document: File
  private lateinit var provider: FakeDocuments
  private val toasts = mutableListOf<String>()
  // One thread standing in for the main one: what is queued on it runs in order.
  private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(main)
    ShadowLog.clear()
    db = LomioDatabase.inMemory(ctx)
    document = tmp.newFile("export.json")
    provider = FakeDocuments.register(document)
  }

  @After
  fun tearDown() {
    db.close()
    Dispatchers.resetMain()
    main.close()
  }

  /** Exports a one-message chat with a backup limit of [maxFileBytes] and returns the view model once done. */
  private fun export(maxFileBytes: Long = ChatArchive.MAX_IMPORT_BYTES): TransferViewModel = runBlocking {
    val chats = ChatRepository(db)
    val chat = chats.create(null, "Trip")
    chats.addMessage(chat.id, MessageRole.USER, "hello")
    val vm = TransferViewModel(ChatArchive(db, clock = { 1 }, maxFileBytes = maxFileBytes)) { ctx.resources }
    val collector = launch(Dispatchers.Main) { vm.messages.collect { toasts += it } }
    withContext(Dispatchers.Main) {} // subscribed
    vm.export(ctx.contentResolver, FakeDocuments.URI, ExportRequest(listOf(chat.id), ExportFormat.JSON)).join()
    withContext(Dispatchers.Main) {} // a toast, if any was sent, has arrived
    collector.cancelAndJoin()
    vm
  }

  private fun deleteWarnings() = ShadowLog.getLogsForTag("TransferViewModel").filter { it.type == Log.WARN }

  private val refusal get() = ctx.getString(R.string.archive_export_too_large)

  @Test
  fun aRefusedExportRemovesTheEmptyDocumentAndSaysWhyInTheApp() {
    val vm = export(maxFileBytes = 10)
    assertEquals(listOf(FakeDocuments.DELETE), provider.calls)
    assertFalse("the empty file is left behind", document.exists())
    assertEquals("nothing to warn about", 0, deleteWarnings().size)
    assertEquals(refusal, vm.exportError.value)
    assertEquals("the reason is not also a toast", emptyList<String>(), toasts)
    vm.dismissExportError()
    assertNull(vm.exportError.value)
  }

  @Test
  fun aRefusedExportOverAnExistingFileKeepsItAsItWas() {
    document.writeText("an earlier backup")
    val vm = export(maxFileBytes = 10)
    assertEquals(emptyList<String>(), provider.calls)
    assertEquals("an earlier backup", document.readText())
    assertEquals(refusal, vm.exportError.value)
  }

  @Test
  fun aLocationThatCannotDeleteStillGetsTheReason() {
    provider.refusesDelete = true
    val vm = export(maxFileBytes = 10)
    assertEquals(listOf(FakeDocuments.DELETE), provider.calls)
    assertTrue(document.exists())
    assertEquals(refusal, vm.exportError.value)
    assertEquals("logged once", 1, deleteWarnings().size)
  }

  @Test
  fun aSuccessfulExportWritesTheDocumentAndKeepsIt() {
    val vm = export()
    assertEquals(emptyList<String>(), provider.calls)
    assertTrue(document.readText().contains("\"Trip\""))
    assertNull(vm.exportError.value)
    assertEquals(listOf(ctx.getString(R.string.transfer_chat_exported)), toasts)
  }
}
