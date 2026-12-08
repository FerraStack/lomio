package dev.lomio.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.llama.GgufProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Every header problem has its own sentence in each language the app ships. */
@RunWith(AndroidJUnit4::class)
class GgufProblemTextTest {
  private val resources get() = ApplicationProvider.getApplicationContext<Context>().resources

  private fun texts() = GgufProblem.entries.map { it.localized(resources) }

  private fun assertTranslated(language: String) {
    assertEquals(language, resources.configuration.locales[0].language)
    GgufProblem.entries.forEach { assertNotEquals(it.name, it.message, it.localized(resources)) }
    assertEquals(GgufProblem.entries.size, texts().distinct().size)
  }

  @Test
  fun theEnglishResourcesSayWhatTheEnumSays() {
    assertEquals(GgufProblem.entries.map { it.message }, texts())
  }

  @Test
  fun theProjectorTextNamesTheImageFileAndKeepsTheReason() {
    assertEquals(
      "The model's image (vision) file can't be used. A setting in the file's header has the wrong value type.",
      GgufProblem.WRONG_VALUE_TYPE.localized(resources, projector = true),
    )
  }

  @Test @Config(qualifiers = "ru") fun russian() = assertTranslated("ru")

  @Test @Config(qualifiers = "uk") fun ukrainian() = assertTranslated("uk")
}
