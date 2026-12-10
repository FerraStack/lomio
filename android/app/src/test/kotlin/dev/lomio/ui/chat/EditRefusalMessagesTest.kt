package dev.lomio.ui.chat

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A refused save says that the change wasn't saved, in each shipped language. It must not say the file
 * was not attached: the file is attached already, and only the edit failed.
 */
class EditRefusalMessagesTest {
  private val keys = listOf("err_edit_not_saved", "err_edit_no_room", "err_edit_message_too_large")

  private fun text(locale: String, key: String): String {
    val xml = File("src/main/res/$locale/strings.xml").readText()
    val match = Regex("<string name=\"$key\">([^<]*)</string>").find(xml)
    return match?.groupValues?.get(1) ?: error("$key is missing in $locale")
  }

  @Test
  fun everyEditRefusalSaysTheChangeWasNotSavedInEachLanguage() {
    // The wording of "the change wasn't saved" in each locale, and words of "attached" that must not appear.
    val saved = mapOf("values" to "wasn\\'t saved", "values-ru" to "не сохранены", "values-uk" to "не збережено")
    val attached = mapOf("values" to "attach", "values-ru" to "прикреп", "values-uk" to "прикріп")
    for ((locale, phrase) in saved) {
      for (key in keys) {
        val message = text(locale, key)
        assertTrue("$locale $key says the change was not saved", message.contains(phrase))
        assertFalse("$locale $key must not say the file was attached", message.contains(attached.getValue(locale)))
      }
    }
  }
}
