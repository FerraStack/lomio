package dev.lomio.ui

import android.content.Context
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithText
import dev.lomio.R
import dev.lomio.ui.components.Format
import dev.lomio.ui.models.RecommendedModel
import dev.lomio.ui.onboarding.OnboardingUiState

/** The texts one starter card shows on the picker: title, note and the "size · quant" line. */
private fun RecommendedModel.pickerTexts(language: String) = listOf(title, note(language), "${Format.bytes(totalBytes)} · $quant")

/**
 * The picker's phone-size frames: the heading with the first cards, then the end of the list. Each
 * frame is scrolled to an offset where no text line is half in view, so every card shows whole in
 * one of the two, and has passed [assertFrameIsClean] (with the pinned note and buttons) before
 * [capture] is called: with "" for the first frame and "_end" for the second.
 */
fun ComposeContentTestRule.capturePickerPhoneFrames(context: Context, language: String, state: OnboardingUiState, capture: (String) -> Unit) {
  val models = state.options.map { it.model }
  val heading = context.getString(R.string.onboarding_pick_title)
  val ram = context.getString(R.string.onboarding_pick_ram, context.getString(R.string.onboarding_ram_gb, state.ramGb))
  val pinned =
    listOf(
      context.getString(R.string.onboarding_pick_note),
      context.getString(R.string.onboarding_download_size, Format.bytes(models[state.selected].totalBytes)),
      context.getString(R.string.onboarding_skip),
    )

  fun frame(name: String, mustShow: List<String>, preferEnd: Boolean) {
    val label = "$language picker $name"
    scrollToCleanFrame(label, verticalScroll, mustShow, preferEnd)
    (mustShow + pinned).forEach { onNodeWithText(it).assertWhollyVisible("$label: $it") }
    assertFrameIsClean(label)
  }

  frame("top", listOf(heading, ram) + models.take(4).flatMap { it.pickerTexts(language) }, preferEnd = false)
  capture("")
  frame("end", models.takeLast(2).flatMap { it.pickerTexts(language) }, preferEnd = true)
  capture("_end")
}
