package dev.lomio.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class ShareDraftTest {
  private val sum = "Summarize this briefly."
  private val tr = "Translate this. Target language: English."

  @Test
  fun anInstructionGoesInFrontOfTheTextAndReplacesTheLastOne() {
    val withSum = ShareDraft.replaceInstruction("the text", previous = null, next = sum)
    assertEquals("$sum\n\nthe text", withSum)
    // Another chip replaces the instruction; it never stacks.
    assertEquals("$tr\n\nthe text", ShareDraft.replaceInstruction(withSum, previous = sum, next = tr))
    // Tapping the chosen chip again takes it off.
    assertEquals("the text", ShareDraft.replaceInstruction(withSum, previous = sum, next = null))
    // The user's own edits to the text survive a chip change.
    assertEquals("$tr\n\nthe edited text", ShareDraft.replaceInstruction("$sum\n\nthe edited text", sum, tr))
  }

  @Test
  fun anInstructionTheUserEditedAwayIsNotStripped() {
    // The user rewrote the instruction: it's now ordinary text, and the new one goes in front.
    assertEquals("Explain.\n\nSummarize it please\n\nbody", ShareDraft.replaceInstruction("Summarize it please\n\nbody", sum, "Explain."))
    assertEquals("Summarize it please", ShareDraft.replaceInstruction("Summarize it please", sum, null))
  }

  @Test
  fun aBlankFieldGetsJustTheInstruction() {
    assertEquals("Explain.", ShareDraft.replaceInstruction("", null, "Explain."))
    assertEquals("Explain.", ShareDraft.replaceInstruction("Summarize.\n\n", "Summarize.", "Explain."))
    assertEquals("", ShareDraft.replaceInstruction("Summarize.", "Summarize.", null))
  }

  @Test
  fun anInstructionInAnotherLanguageIsFoundByWhatWasInserted() {
    // English was inserted, the app is Ukrainian now: the English text is what gets replaced.
    val inEnglish = ShareDraft.replaceInstruction("shared", null, tr)
    val inUkrainian = ShareDraft.replaceInstruction(inEnglish, previous = tr, next = "Поясни це простими словами.")
    assertEquals("Поясни це простими словами.\n\nshared", inUkrainian)
  }
}
