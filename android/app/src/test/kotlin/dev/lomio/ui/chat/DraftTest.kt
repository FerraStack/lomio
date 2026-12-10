package dev.lomio.ui.chat

import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.data.DraftText
import dev.lomio.data.FileRefused
import dev.lomio.data.SourceText
import dev.lomio.domain.TextFile
import dev.lomio.domain.TextFiles
import dev.lomio.domain.ShareAction
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The unsent extras of a chat have one owner. What another app shares is a draft of its own: a
 * second share is a separate draft, opening a chat (or sending) ends it, an image copy that
 * finishes late is thrown away, and everything survives being saved and restored together.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class DraftTest {
  /** Stands in for the attachment store; each import waits on its own gate so a test decides when it ends. */
  internal class FakeFiles : DraftFiles {
    val types = mutableMapOf<Uri, String?>()
    val importGate = mutableMapOf<Uri, CompletableDeferred<Unit>>()
    val typeGate = mutableMapOf<Uri, CompletableDeferred<Unit>>()
    val failing = mutableSetOf<Uri>()
    val stored = mutableSetOf<String>()
    val discarded = mutableListOf<String>()
    private var next = 0

    override suspend fun typeOf(uri: Uri): String? {
      typeGate[uri]?.await()
      return types.getOrDefault(uri, "image/png")
    }

    override suspend fun import(uri: Uri): String {
      importGate[uri]?.await()
      if (uri in failing) throw IOException("unreadable")
      return "img${++next}.jpg".also { stored += it }
    }

    override fun discard(name: String) {
      stored -= name
      discarded += name
    }

    override fun notAnImage() = "not an image"

    override fun couldntAttach(cause: Exception) = "couldn't: ${cause.message}"

    /** Unsent text files "on disk": what outlives a draft object. */
    val textStore = mutableMapOf<String, DraftText>()
    val textGate = mutableMapOf<Uri, CompletableDeferred<Unit>>()
    val rooms = mutableListOf<Int>()
    var textTokens = 40
    var textBody = "x"
    private var nextText = 0
    private var nextId = 0

    override suspend fun readText(uri: Uri): SourceText {
      textGate[uri]?.await()
      if (uri in failing) throw IOException("unreadable")
      return SourceText("f${++nextText}.txt", 1, textBody, truncated = false)
    }

    override suspend fun putText(source: SourceText, room: Int): DraftText {
      rooms += room
      val id = "t${++nextId}"
      return DraftText(id, TextFile(source.name, source.sizeBytes, source.text, source.truncated), textTokens)
        .also { textStore[it.id] = it }
    }

    override fun loadText(id: String) = textStore[id]

    override fun discardText(id: String) {
      textStore -= id
    }

    override fun couldntAttachFile(cause: Exception) =
      if (cause is FileRefused) "refused: ${cause.reason}" else "couldn't: ${cause.message}"

    override fun couldntSaveFile(name: String, cause: Exception) =
      if (cause is FileRefused) "refused: ${cause.reason}" else "couldn't: ${cause.message}"

    /** What the tokenizer counts an edited text as: one token a character, unless a test says otherwise. */
    var tokensOf: (String) -> Int? = { it.length }
    var countGate: CompletableDeferred<Unit>? = null
    var replaceGate: CompletableDeferred<Unit>? = null
    var replaceFails = false
    val counted = mutableListOf<String>()

    override suspend fun countTokens(text: String): Int? {
      counted += text
      countGate?.await()
      return tokensOf(text)
    }

    /** The ids whose file was written by an edit, in order. */
    val replaced = mutableListOf<String>()

    override suspend fun replaceText(id: String, file: TextFile, tokens: Int): DraftText {
      replaceGate?.await()
      if (replaceFails) throw IOException("disk full")
      replaced += id
      return DraftText(id, file, tokens).also { textStore[id] = it }
    }
  }

  private val files = FakeFiles()
  private val errors = mutableListOf<String>()
  private val a = Uri.parse("content://media/external/images/1")
  private val b = Uri.parse("content://media/external/images/2")

  private fun draft(restored: Bundle? = null) = Draft(restored, files) { errors += it }

  /** What the system does to a saved bundle on process death: a round trip through a parcel. */
  private fun parceled(bundle: Bundle): Bundle {
    val p = Parcel.obtain()
    try {
      bundle.writeToParcel(p, 0)
      p.setDataPosition(0)
      return Bundle.CREATOR.createFromParcel(p).apply { classLoader = Draft::class.java.classLoader }
    } finally {
      p.recycle()
    }
  }

  /** Starts [block] and returns once it first waits, like a view model launching an import. */
  private fun TestScope.later(block: suspend () -> Unit) {
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { block() }
  }

  // ---- One owner, bound to its draft ----

  @Test
  fun anImageThatFinishesAfterAnotherChatWasOpenedIsDiscarded() = runTest {
    val d = draft()
    d.startShared(SharedDraft("shared text"))
    val gate = CompletableDeferred<Unit>().also { files.importGate[a] = it }
    later { d.attach(listOf(a), checkType = true) }
    assertEquals(emptyList<String>(), d.images.value) // still copying

    d.clear() // the user opened an existing chat
    gate.complete(Unit)

    assertEquals(emptyList<String>(), d.images.value)
    assertNull(d.shared.value)
    // The copy nobody waits for is removed, and no error is shown for it.
    assertEquals(listOf("img1.jpg"), files.discarded)
    assertEquals(emptyList<String>(), errors)
  }

  @Test
  fun anImageFromTheFirstShareNeverLandsInTheSecond() = runTest {
    val d = draft()
    d.startShared(SharedDraft("first"))
    val gate = CompletableDeferred<Unit>().also { files.importGate[a] = it }
    later { d.attach(listOf(a), checkType = true) }

    // A second share arrives while the first image is still being copied: a separate draft.
    val second = SharedDraft("second")
    d.startShared(second)
    gate.complete(Unit)

    assertSame(second, d.shared.value)
    assertEquals("second", d.shared.value!!.text)
    assertEquals(emptyList<String>(), d.images.value)
    assertEquals(1, files.discarded.size)
  }

  @Test
  fun theSecondShareHasItsOwnTextAndChipAndKeepsNothingOfTheFirst() = runTest {
    val d = draft()
    val first = SharedDraft("first")
    d.startShared(first)
    first.toggle(ShareAction.SUMMARIZE, "Summarize this briefly.")
    d.attach(listOf(a))
    assertEquals(1, d.images.value.size)

    val second = SharedDraft("second")
    d.startShared(second)

    assertEquals("second", d.shared.value!!.text)
    assertNull(d.shared.value!!.selected)
    assertEquals(emptyList<String>(), d.images.value)
    // The first draft object was not merged into: its text is still its own.
    assertEquals("Summarize this briefly.\n\nfirst", first.text)
  }

  @Test
  fun openingAChatOrSendingEndsTheDraftAndItsImages() = runTest {
    val d = draft()
    d.startShared(SharedDraft("shared"))
    d.attach(listOf(a))
    d.clear()
    assertNull(d.shared.value)
    assertEquals(emptyList<String>(), d.images.value)
  }

  @Test
  fun aTypeCheckThatFinishesAfterTheDraftEndedChangesNothing() = runTest {
    val d = draft()
    d.startShared(SharedDraft("shared"))
    val gate = CompletableDeferred<Unit>().also { files.typeGate[a] = it }
    files.types[a] = "text/plain" // it would be refused, but nobody is waiting for the answer
    later { d.attach(listOf(a), checkType = true) }
    d.clear()
    gate.complete(Unit)
    assertEquals(emptyList<String>(), errors)
    assertEquals(emptyList<String>(), d.images.value)
    assertEquals(emptyList<String>(), files.discarded) // nothing was copied
  }

  @Test
  fun aFileThatIsNotAnImageIsRefusedWithAMessageAndNeverCopied() = runTest {
    val d = draft()
    d.startShared(SharedDraft("shared"))
    files.types[a] = "text/plain"
    d.attach(listOf(a), checkType = true)
    assertEquals(listOf("not an image"), errors)
    assertEquals(emptyList<String>(), d.images.value)
    assertTrue(files.stored.isEmpty())
    // A type that is missing is just as refused.
    files.types[b] = null
    d.attach(listOf(b), checkType = true)
    assertEquals(listOf("not an image", "not an image"), errors)
  }

  @Test
  fun anUnreadableImageSaysSoAndLeavesNothing() = runTest {
    val d = draft()
    d.startShared(SharedDraft("shared"))
    files.failing += a
    d.attach(listOf(a))
    assertEquals(listOf("couldn't: unreadable"), errors)
    assertEquals(emptyList<String>(), d.images.value)
    assertTrue(files.stored.isEmpty())
  }

  @Test
  fun atMostFourImagesAreKept() = runTest {
    val d = draft()
    val uris = (1..6).map { Uri.parse("content://media/external/images/$it") }
    d.attach(uris)
    assertEquals(Draft.MAX_IMAGES, d.images.value.size)
    assertEquals(4, files.stored.size) // the rest were never copied
  }

  // ---- A share that lands nothing leaves no draft ----

  @Test
  fun aRefusedImageOnlyShareLeavesNoDraftButStillSaysWhy() = runTest {
    val d = draft()
    d.startShared(SharedDraft("an earlier share"))
    files.types[a] = "text/plain"
    d.startSharedImage(a)
    assertNull(d.shared.value)
    assertEquals(emptyList<String>(), d.images.value)
    assertEquals(listOf("not an image"), errors)
  }

  @Test
  fun anUnreadableImageOnlyShareLeavesNoDraftButStillSaysWhy() = runTest {
    val d = draft()
    files.failing += a
    d.startSharedImage(a)
    assertNull(d.shared.value)
    assertEquals(emptyList<String>(), d.images.value)
    assertEquals(listOf("couldn't: unreadable"), errors)
    assertTrue(files.stored.isEmpty())
  }

  @Test
  fun anImageOnlyShareThatLandsGetsItsEmptyDraftWithItsChips() = runTest {
    val d = draft()
    d.startSharedImage(a)
    assertEquals("", d.shared.value!!.text)
    assertEquals(1, d.images.value.size)
    assertEquals(emptyList<String>(), errors)
  }

  @Test
  fun anImageOnlyShareThatFinishesAfterTheDraftEndedMakesNoDraft() = runTest {
    val d = draft()
    val gate = CompletableDeferred<Unit>().also { files.importGate[a] = it }
    later { d.startSharedImage(a) }
    d.clear() // the user opened an existing chat while the image was being copied
    gate.complete(Unit)
    assertNull(d.shared.value)
    assertEquals(emptyList<String>(), d.images.value)
    assertEquals(1, files.discarded.size)
  }

  @Test
  fun aRefusedImageWithACaptionKeepsTheCaptionDraft() = runTest {
    val d = draft()
    val caption = SharedDraft("the caption")
    d.startShared(caption)
    files.types[a] = "text/plain"
    d.attach(listOf(a), checkType = true)
    assertSame(caption, d.shared.value)
    assertEquals("the caption", d.shared.value!!.text)
    assertEquals(emptyList<String>(), d.images.value)
    assertEquals(listOf("not an image"), errors)
  }

  // ---- Saved and restored together ----

  @Test
  fun textChipAndImagesComeBackTogetherAfterProcessDeath() = runTest {
    val d = draft()
    val shared = SharedDraft("Shared words", truncated = true)
    d.startShared(shared)
    shared.toggle(ShareAction.TRANSLATE, "Translate this. Target language: English.")
    shared.text += "\n\nmy edit"
    d.attach(listOf(a, b))

    val back = draft(parceled(d.save()))

    val restored = back.shared.value
    assertNotNull(restored)
    assertEquals("Translate this. Target language: English.\n\nShared words\n\nmy edit", restored!!.text)
    assertEquals(ShareAction.TRANSLATE, restored.selected)
    assertTrue(restored.truncated)
    assertEquals(d.images.value, back.images.value)
  }

  @Test
  fun aSavedStateWithNothingRestoresNothing() {
    assertNull(draft(parceled(draft().save())).shared.value)
    assertEquals(emptyList<String>(), draft(parceled(draft().save())).images.value)
    assertNull(draft(null).shared.value)
    assertNull(draft(Bundle()).shared.value)
  }

  @Test
  fun aFreshShareAfterRestoreIsNotSuppressed() = runTest {
    val before = draft()
    before.startShared(SharedDraft("first"))
    val after = draft(parceled(before.save()))
    assertEquals("first", after.shared.value!!.text)

    // The restored draft knows nothing about a share counter: the next share simply replaces it.
    after.startShared(SharedDraft("second"))
    assertEquals("second", after.shared.value!!.text)
    after.attach(listOf(a), checkType = true)
    assertEquals(1, after.images.value.size)
  }

  @Test
  fun anInstructionEditedAwayStaysDeselectedAfterRestore() = runTest {
    val d = draft()
    val s = SharedDraft("body")
    d.startShared(s)
    s.toggle(ShareAction.EXPLAIN, "Explain this in simple terms.")
    s.text = "body only" // the user deleted the instruction
    val restored = draft(parceled(d.save())).shared.value!!
    assertNull(restored.selected)
    assertEquals("body only", restored.text)
  }


  // ---- Text files ----

  private fun Draft.ids() = texts.value.map { it.id }

  @Test
  fun textFilesShareOneBudget() = runTest {
    val d = draft()
    d.attachTexts(listOf(a, b), budget = 100)
    assertEquals(listOf("t1", "t2"), d.ids())
    assertEquals("the second file is offered what the first left", listOf(100, 60), files.rooms)
    // A third that costs more than what is left is thrown away and said so.
    d.attachTexts(listOf(a), budget = 100)
    assertEquals(listOf("t1", "t2"), d.ids())
    assertEquals(listOf("refused: NO_ROOM"), errors)
    assertEquals(setOf("t1", "t2"), files.textStore.keys)
    assertEquals(0, d.reading.value)
  }

  @Test
  fun filesTooLargeForOneRowAreRefusedWhateverTheContextHolds() = runTest {
    // Each newline is two bytes once stored: two such files fit a row, a third does not. That is
    // the stored-row limit, not the context: it has its own words.
    files.textBody = "\n".repeat(TextFiles.MAX_TEXT_BYTES)
    val d = draft()
    d.attachTexts(listOf(a, b, a), budget = 1_000_000)
    assertEquals(listOf("t1", "t2"), d.ids())
    assertEquals(listOf("refused: MESSAGE_TOO_LARGE"), errors)
    assertEquals("the refused one is not left on disk", setOf("t1", "t2"), files.textStore.keys)
    assertTrue(TextFiles.fitOneMessage(d.texts.value.map { it.file }))
  }

  @Test
  fun fourFilesOfOrdinaryTextAtTheirLargestFitOneMessage() = runTest {
    files.textBody = "word,1234\n".repeat(TextFiles.MAX_TEXT_BYTES / 10)
    val d = draft()
    d.attachTexts(List(TextFiles.MAX_FILES) { a }, budget = 1_000_000)
    assertEquals(TextFiles.MAX_FILES, d.texts.value.size)
    assertEquals(emptyList<String>(), errors)
  }

  @Test
  fun noMoreThanFourFiles() = runTest {
    val d = draft()
    d.attachTexts(List(TextFiles.MAX_FILES + 2) { a }, budget = 10_000)
    assertEquals(TextFiles.MAX_FILES, d.texts.value.size)
    assertEquals(listOf("refused: TOO_MANY"), errors)
    assertEquals(TextFiles.MAX_FILES, files.textStore.size)
  }

  @Test
  fun anUnreadableFileIsReportedAndTheNextOneStillAttaches() = runTest {
    files.failing += a
    val d = draft()
    d.attachTexts(listOf(a, b), budget = 100)
    assertEquals(1, d.texts.value.size)
    assertEquals(listOf("couldn't: unreadable"), errors)
  }

  @Test
  fun textFilesSurviveProcessDeathAndOnlyTheirIdsAreSaved() = runTest {
    val d = draft()
    d.attachTexts(listOf(a, b), budget = 100)
    val saved = d.save()
    assertEquals(arrayListOf("t1", "t2"), saved.getStringArrayList("texts"))

    val restored = draft(parceled(saved))
    assertEquals(d.texts.value, restored.texts.value)
    assertEquals(0, restored.reading.value)

    // A file that is gone from disk is left out.
    files.textStore -= "t1"
    assertEquals(listOf("t2"), draft(parceled(saved)).ids())
  }

  @Test
  fun removingAFileAndEndingTheDraftDeleteWhatWasKept() = runTest {
    val d = draft()
    d.attachTexts(listOf(a, b), budget = 100)
    d.removeText("t1")
    assertEquals(listOf("t2"), d.ids())
    assertEquals(setOf("t2"), files.textStore.keys)
    d.clear()
    assertTrue(d.texts.value.isEmpty())
    assertTrue(files.textStore.isEmpty())
  }

  @Test
  fun aShareStartsADraftWithoutTheEarlierFiles() = runTest {
    val d = draft()
    d.attachTexts(listOf(a), budget = 100)
    d.startShared(SharedDraft("shared"))
    assertTrue(d.texts.value.isEmpty())
    assertTrue(files.textStore.isEmpty())
  }

  @Test
  fun aFileReadAfterTheDraftEndedIsDiscarded() = runTest {
    val d = draft()
    files.textGate[a] = CompletableDeferred()
    later { d.attachTexts(listOf(a), budget = 100) }
    assertEquals(1, d.reading.value)
    d.clear()
    assertEquals(0, d.reading.value)
    files.textGate.getValue(a).complete(Unit)
    assertTrue(d.texts.value.isEmpty())
    assertTrue(files.textStore.isEmpty())
    assertEquals(0, d.reading.value)
    assertTrue(errors.isEmpty())
  }

  @Test
  fun aCancelledReadNoLongerHoldsSendOrLandsLater() = runTest {
    val d = draft()
    files.textGate[a] = CompletableDeferred()
    later { d.attachTexts(listOf(a), budget = 100) }
    d.cancelReading()
    assertEquals(0, d.reading.value)
    // A new pick works while the old one still hangs.
    d.attachTexts(listOf(b), budget = 100)
    files.textGate.getValue(a).complete(Unit)
    assertEquals(1, d.texts.value.size)
    assertEquals(1, files.textStore.size)
    assertEquals(0, d.reading.value)
  }

  @Test
  fun aSharedFileThatFinishesAfterAnotherShareIsDropped() = runTest {
    val d = draft()
    d.startShared(SharedDraft("first"))
    val gate = CompletableDeferred<Unit>().also { files.textGate[a] = it }
    later { d.attachTexts(listOf(a), budget = 100) }
    d.startShared(SharedDraft("second")) // the user shared something else meanwhile
    gate.complete(Unit)
    assertEquals(emptyList<String>(), d.ids())
    assertEquals(emptySet<String>(), files.textStore.keys)
    assertEquals("second", d.shared.value?.text)
    assertEquals(emptyList<String>(), errors)
  }

  @Test
  fun anEditSavesTheTextWithItsRecountedTokensAndKeepsTheFileAsItWas() = runTest {
    val d = draft()
    d.attachTexts(listOf(a), budget = 1_000)
    val id = d.ids().single()
    assertNull(d.editText(id, "abc", budget = 1_000))
    val saved = d.texts.value.single()
    assertEquals(id, saved.id)
    assertEquals("abc", saved.file.text)
    // Name and size stay those of the file; the cost is the new text's own, plus the wrapper.
    assertEquals("f1.txt", saved.file.name)
    assertEquals(1L, saved.file.sizeBytes)
    assertEquals(TextFiles.WRAPPER_TOKENS + 3, saved.tokens)
    assertEquals(saved, files.textStore[id])
    assertEquals(emptyList<String>(), errors)
  }

  @Test
  fun anEditThatNoLongerFitsTheBudgetIsRefusedAndTheFileStaysAsItWas() = runTest {
    val d = draft()
    d.attachTexts(listOf(a), budget = 1_000)
    val id = d.ids().single()
    // 68 characters cost 68 tokens and the wrapper 32: exactly the budget. One more does not fit.
    assertNull(d.editText(id, "x".repeat(68), budget = 100))
    assertEquals("refused: NO_ROOM", d.editText(id, "x".repeat(69), budget = 100))
    assertEquals("x".repeat(68), files.textStore[id]!!.file.text)
    assertEquals("x".repeat(68), d.texts.value.single().file.text)
  }

  @Test
  fun anEditThatOverfillsTheStoredRowIsRefusedAsSuchEvenWithRoomInTheContext() = runTest {
    // Each quote is escaped to two bytes once stored: two such files fit a row, a third does not.
    // (Blank text would be refused as empty, so the text is quotes, not newlines.)
    val d = draft()
    d.attachTexts(listOf(a, b, a), budget = 10_000_000)
    val (one, two, three) = d.ids()
    val big = "\"".repeat(TextFiles.MAX_TEXT_BYTES)
    assertNull(d.editText(one, big, budget = 10_000_000))
    assertNull(d.editText(two, big, budget = 10_000_000))
    assertEquals("refused: MESSAGE_TOO_LARGE", d.editText(three, big, budget = 10_000_000))
    assertEquals("x", files.textStore[three]!!.file.text)
    assertTrue(TextFiles.fitOneMessage(d.texts.value.map { it.file }))
  }

  @Test
  fun anEditOverTheTextCapOrBlankIsRefusedAndNothingIsWritten() = runTest {
    val d = draft()
    d.attachTexts(listOf(a), budget = 1_000)
    val id = d.ids().single()
    assertEquals("refused: TEXT_TOO_LONG", d.editText(id, "x".repeat(TextFiles.MAX_TEXT_BYTES + 1), budget = 1_000_000))
    // Cyrillic letters take two bytes each, so half as many already reach the cap.
    assertEquals("refused: TEXT_TOO_LONG", d.editText(id, "я".repeat(TextFiles.MAX_TEXT_BYTES / 2 + 1), budget = 1_000_000))
    assertEquals("refused: EMPTY", d.editText(id, " \n\t ", budget = 1_000))
    assertEquals("x", files.textStore[id]!!.file.text)
    assertEquals(emptyList<String>(), errors)
  }

  @Test
  fun anEditOfAFileThatIsGoneChangesNothing() = runTest {
    val d = draft()
    assertNull(d.editText("missing", "abc", budget = 100))
    assertEquals(emptyList<String>(), files.counted)
    assertEquals(emptyList<String>(), errors)
  }

  @Test
  fun anEditThatFinishesAfterTheDraftEndedWritesNothing() = runTest {
    val d = draft()
    d.attachTexts(listOf(a), budget = 1_000)
    val id = d.ids().single()
    files.countGate = CompletableDeferred()
    var result: String? = "not yet"
    later { result = d.editText(id, "abc", budget = 1_000) }
    d.clear() // the user opened another chat while the tokenizer ran
    files.countGate!!.complete(Unit)
    assertNull(result)
    assertEquals(emptyList<String>(), d.ids())
    assertEquals(emptySet<String>(), files.textStore.keys)
    assertEquals(emptyList<String>(), errors)
  }

  @Test
  fun anEditFailingToWriteKeepsTheFileAndSaysSo() = runTest {
    val d = draft()
    d.attachTexts(listOf(a), budget = 1_000)
    val id = d.ids().single()
    files.replaceFails = true
    assertEquals("couldn't: disk full", d.editText(id, "abc", budget = 1_000))
    assertEquals("x", d.texts.value.single().file.text)
    assertEquals("x", files.textStore[id]!!.file.text)
  }

  @Test
  fun aFileLandingWhileAnEditIsWrittenStaysWithinTheBudget() = runTest {
    val d = draft()
    d.attachTexts(listOf(a), budget = 100) // 40 tokens
    val id = d.ids().single()
    files.tokensOf = { 58 } // the edit costs 58 + 32 = 90 of the 100
    files.replaceGate = CompletableDeferred()
    var edit: String? = "not yet"
    later { edit = d.editText(id, "edited", budget = 100) } // holds the file lock while it writes
    // A pick arrives meanwhile: it must see the edited file's 90 tokens, not the 40 it replaced.
    later { d.attachTexts(listOf(b), budget = 100) }
    files.replaceGate!!.complete(Unit)
    assertNull(edit)
    assertEquals(listOf(id), d.ids())
    assertEquals(listOf("refused: NO_ROOM"), errors)
    assertEquals(setOf(id), files.textStore.keys)
  }

  @Test
  fun aPickThatLandedMeanwhileCountsAgainstTheBudget() = runTest {
    val d = draft()
    files.textTokens = 60
    files.textGate[a] = CompletableDeferred()
    later { d.attachTexts(listOf(a), budget = 100) }
    d.attachTexts(listOf(b), budget = 100)
    files.textGate.getValue(a).complete(Unit)
    assertEquals(1, d.texts.value.size)
    assertEquals(1, files.textStore.size)
    assertEquals(listOf("refused: NO_ROOM"), errors)
  }

  // ---- Shared text files while no model is loaded ----

  @Test
  fun aSharedFileHeldWithoutAModelIsFittedWhenOneLoadsAndNothingIsSent() = runTest {
    val d = draft()
    d.startShared(SharedDraft("caption"))
    d.holdText(a)
    assertTrue(d.hasHeld())
    assertTrue(d.texts.value.isEmpty())
    d.placeHeld(budget = 100)
    assertFalse(d.hasHeld())
    assertEquals(1, d.texts.value.size)
    assertEquals("caption", d.shared.value?.text)
    assertEquals(emptyList<String>(), errors)
  }

  @Test
  fun aFileOnlyShareKeepsTheEarlierDraftAndAddsToIt() = runTest {
    val d = draft()
    d.attachTexts(listOf(a), budget = 1_000)
    val earlier = d.ids().single()
    d.holdText(b)
    d.placeHeld(budget = 1_000)
    assertEquals(2, d.ids().size)
    assertEquals(earlier, d.ids().first())
    assertEquals(emptyList<String>(), errors)
  }

  @Test
  fun aHeldFileIsDroppedWhenTheDraftEndsBeforeAModelLoads() = runTest {
    val d = draft()
    d.holdText(a)
    d.clear()
    assertFalse(d.hasHeld())
    d.placeHeld(budget = 100)
    assertTrue(d.texts.value.isEmpty())
    assertTrue(files.textStore.isEmpty())
  }

  @Test
  fun aHeldFileThatFinishesReadingAfterTheDraftEndedIsDropped() = runTest {
    val d = draft()
    files.textGate[a] = CompletableDeferred()
    later { d.holdText(a) }
    d.startShared(SharedDraft("next share"))
    files.textGate.getValue(a).complete(Unit)
    assertFalse(d.hasHeld())
    assertEquals(0, d.reading.value)
    assertEquals(emptyList<String>(), errors)
  }

  @Test
  fun aHeldFileThatCannotBeReadSaysSoAndIsNotKept() = runTest {
    val d = draft()
    files.failing += a
    d.holdText(a)
    assertFalse(d.hasHeld())
    assertEquals(listOf("couldn't: unreadable"), errors)
  }
}
