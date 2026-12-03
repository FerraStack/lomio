package dev.lomio.ui.chat

import dev.lomio.domain.ShareAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The chips over a shared draft, as the draft itself sees them (no screen, no language involved). */
class SharedDraftTest {
  private val enTranslate = "Translate this. Target language: English."
  private val enSummarize = "Summarize this briefly."
  private val ukExplain = "Поясни це простими словами."
  private val ukTranslate = "Переклади це. Мова перекладу: українська."

  private fun count(text: String, part: String) = text.windowed(part.length).count { it == part }

  @Test
  fun aChipSelectsAndTheSameChipAgainDeselectsKeepingTheSharedText() {
    val d = SharedDraft("Shared text")
    d.toggle(ShareAction.SUMMARIZE, enSummarize)
    assertEquals(ShareAction.SUMMARIZE, d.selected)
    assertEquals("$enSummarize\n\nShared text", d.text)
    d.toggle(ShareAction.SUMMARIZE, enSummarize)
    assertNull(d.selected)
    assertEquals("Shared text", d.text)
  }

  @Test
  fun anInstructionFromAnotherLanguageIsReplacedNotStacked() {
    // English Translate, then the app language becomes Ukrainian, then Explain.
    val d = SharedDraft("Shared text")
    d.toggle(ShareAction.TRANSLATE, enTranslate)
    assertEquals("$enTranslate\n\nShared text", d.text)

    d.toggle(ShareAction.EXPLAIN, ukExplain)

    assertEquals("$ukExplain\n\nShared text", d.text)
    assertEquals(ShareAction.EXPLAIN, d.selected)
    assertEquals(1, count(d.text, "Shared text"))
    assertEquals(0, count(d.text, "Translate"))
  }

  @Test
  fun deselectingAfterALanguageChangeStillTakesTheOriginalInstructionOff() {
    val d = SharedDraft("Shared text")
    d.toggle(ShareAction.TRANSLATE, enTranslate)
    // The same chip in the new language: it is still the selected one, and a tap takes it off.
    d.toggle(ShareAction.TRANSLATE, ukTranslate)
    assertNull(d.selected)
    assertEquals("Shared text", d.text)
  }

  @Test
  fun theUsersOwnEditsSurviveChipChanges() {
    val d = SharedDraft("Shared text")
    d.toggle(ShareAction.SUMMARIZE, enSummarize)
    d.text = d.text + "\n\nAlso: keep it under 50 words."
    d.toggle(ShareAction.TRANSLATE, enTranslate)
    d.toggle(ShareAction.EXPLAIN, ukExplain)
    assertEquals("$ukExplain\n\nShared text\n\nAlso: keep it under 50 words.", d.text)
    d.toggle(ShareAction.EXPLAIN, ukExplain)
    assertEquals("Shared text\n\nAlso: keep it under 50 words.", d.text)
  }

  @Test
  fun editingTheInstructionAwayDeselectsItAndNeverDeletesTheEdit() {
    val d = SharedDraft("Shared text")
    d.toggle(ShareAction.SUMMARIZE, enSummarize)
    d.text = "My own opening.\n\nShared text"
    assertNull(d.selected)
    d.toggle(ShareAction.EXPLAIN, ukExplain)
    assertEquals("$ukExplain\n\nMy own opening.\n\nShared text", d.text)
  }

  @Test
  fun anImageOnlyShareStillTakesAnInstruction() {
    val d = SharedDraft("")
    d.toggle(ShareAction.EXPLAIN, ukExplain)
    assertEquals(ukExplain, d.text)
    d.toggle(ShareAction.EXPLAIN, ukExplain)
    assertEquals("", d.text)
  }
}
