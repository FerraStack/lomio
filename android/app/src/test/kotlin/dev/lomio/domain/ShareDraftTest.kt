package dev.lomio.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class ShareDraftTest {
  @Test
  fun aShareKeepsWhatTheUserAlreadyTyped() {
    assertEquals("shared", ShareDraft.merge("", "shared"))
    assertEquals("shared", ShareDraft.merge("  \n", "shared"))
    assertEquals("mine\n\nshared", ShareDraft.merge("mine  ", "shared"))
    // An image-only share has no text: the field stays as it is.
    assertEquals("mine", ShareDraft.merge("mine", ""))
    assertEquals("", ShareDraft.merge("", ""))
  }

  @Test
  fun anInstructionGoesInFrontOfTheTextAndReplacesTheLastOne() {
    val sum = "Summarize this briefly."
    val tr = "Translate this. Target language: English."
    val withSum = ShareDraft.withPrompt("the text", previous = null, prompt = sum)
    assertEquals("$sum\n\nthe text", withSum)
    // Another chip replaces the instruction; it never stacks.
    assertEquals("$tr\n\nthe text", ShareDraft.withPrompt(withSum, previous = sum, prompt = tr))
    // Tapping the chosen chip again takes it off.
    assertEquals("the text", ShareDraft.withoutPrompt(withSum, previous = sum))
    // The user's own edits to the text survive a chip change.
    assertEquals("$tr\n\nthe edited text", ShareDraft.withPrompt("$sum\n\nthe edited text", sum, tr))
  }

  @Test
  fun anInstructionTheUserEditedAwayIsNotStripped() {
    val sum = "Summarize this briefly."
    // The user rewrote the instruction: it's now ordinary text, and the new one goes in front.
    assertEquals("Explain.\n\nSummarize it please\n\nbody", ShareDraft.withPrompt("Summarize it please\n\nbody", sum, "Explain."))
    assertEquals("Summarize it please", ShareDraft.withoutPrompt("Summarize it please", sum))
  }

  @Test
  fun aBlankFieldGetsJustTheInstruction() {
    assertEquals("Explain.", ShareDraft.withPrompt("", null, "Explain."))
    assertEquals("Explain.", ShareDraft.withPrompt("Summarize.\n\n", "Summarize.", "Explain."))
    assertEquals("", ShareDraft.withoutPrompt("Summarize.", "Summarize."))
  }
}
