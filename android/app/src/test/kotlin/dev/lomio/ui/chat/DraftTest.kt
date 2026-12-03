package dev.lomio.ui.chat

import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.domain.ShareAction
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
  private class FakeFiles : DraftFiles {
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

}
