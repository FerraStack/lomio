package dev.lomio.ui.chat

import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.domain.TextFiles
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The preview and edit of the composer's files: the dialog's save is applied only to the dialog that
 * asked for it, a cancelled save writes nothing, and the editor's text stays out of saved state.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class FileEditorTest {
  private val a = Uri.parse("content://media/external/files/1")
  private val b = Uri.parse("content://media/external/files/2")

  private fun parcelSize(bundle: Bundle): Int {
    val p = Parcel.obtain()
    try {
      bundle.writeToParcel(p, 0)
      return p.dataSize()
    } finally {
      p.recycle()
    }
  }

  @Test
  fun aSaveCancelledWhileItWaitsLeavesTheFileAsItWasInMemoryAndOnDisk() = runTest {
    val files = DraftTest.FakeFiles()
    val draft = Draft(null, files) {}
    draft.attachTexts(listOf(a), budget = 1_000)
    val id = draft.texts.value.single().id
    files.countGate = CompletableDeferred()
    val editor = FileEditor(SavedStateHandle(), draft, this, budget = { 1_000 }, noModel = { "load a model" })
    editor.open(id)
    editor.save(id, "changed")
    runCurrent()
    assertEquals(listOf("changed"), files.counted) // the save reached the tokenizer, and waits there
    editor.close()
    files.countGate!!.complete(Unit)
    advanceUntilIdle()
    assertEquals("x", draft.texts.value.single().file.text)
    assertEquals("x", files.textStore[id]!!.file.text)
    assertEquals(emptyList<String>(), files.replaced)
    assertNull(editor.editingId.value)
    assertNull(editor.error.value)
  }

  @Test
  fun aSaveOfOneFileNeverClosesOrMarksTheDialogOpenedForAnother() = runTest {
    val files = DraftTest.FakeFiles()
    val draft = Draft(null, files) {}
    draft.attachTexts(listOf(a), budget = 1_000)
    draft.attachTexts(listOf(b), budget = 1_000)
    val (one, two) = draft.texts.value.map { it.id }
    files.countGate = CompletableDeferred()
    val editor = FileEditor(SavedStateHandle(), draft, this, budget = { 1_000 }, noModel = { "load a model" })
    editor.open(one)
    editor.save(one, "changed")
    runCurrent()
    editor.open(two) // the user opens the other file while the first save waits
    files.countGate!!.complete(Unit)
    advanceUntilIdle()
    assertEquals(two, editor.editingId.value)
    assertNull(editor.error.value)
    assertEquals("x", draft.texts.value.first { it.id == one }.file.text)
    assertEquals(emptyList<String>(), files.replaced)
  }

  @Test
  fun aSavedEditCloses() = runTest {
    val files = DraftTest.FakeFiles()
    val draft = Draft(null, files) {}
    draft.attachTexts(listOf(a), budget = 1_000)
    val id = draft.texts.value.single().id
    val editor = FileEditor(SavedStateHandle(), draft, this, budget = { 1_000 }, noModel = { "load a model" })
    editor.open(id)
    editor.save(id, "changed")
    advanceUntilIdle()
    assertEquals("changed", draft.texts.value.single().file.text)
    assertNull(editor.editingId.value)
    assertNull(editor.error.value)
  }

  @Test
  fun aSaveWithNoModelLoadedKeepsTheDialogAndSaysSo() = runTest {
    val files = DraftTest.FakeFiles()
    val draft = Draft(null, files) {}
    draft.attachTexts(listOf(a), budget = 1_000)
    val id = draft.texts.value.single().id
    val editor = FileEditor(SavedStateHandle(), draft, this, budget = { null }, noModel = { "load a model" })
    editor.open(id)
    editor.save(id, "changed")
    assertEquals("load a model", editor.error.value)
    assertEquals(id, editor.editingId.value)
    assertEquals(emptyList<String>(), files.counted)
  }

  @Test
  fun theEditorsTextStaysOutOfSavedStateEvenForA256KiBFile() = runTest {
    val files = DraftTest.FakeFiles()
    files.textBody = "word ".repeat(TextFiles.MAX_TEXT_BYTES / 5)
    val draft = Draft(null, files) {}
    draft.attachTexts(listOf(a), budget = 1_000_000)
    val id = draft.texts.value.single().id
    val handle = SavedStateHandle()
    val editor = FileEditor(handle, draft, this, budget = { 1_000_000 }, noModel = { "load a model" })
    editor.open(id)
    val typed = editor.editorFor(id)!!
    assertEquals(files.textBody, typed.text.toString())
    val before = typed.text.length
    typed.edit { replace(0, before, "typed " + files.textBody) }
    // The buffer is kept while the view model lives, so a rotation keeps what was typed.
    assertSame(typed, editor.editorFor(id))
    assertTrue(parcelSize(handle.savedStateProvider().saveState()) < 50_000)
    assertTrue(parcelSize(draft.save()) < 50_000)
  }
}
