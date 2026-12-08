package dev.lomio.ui.components

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FormatTest {
  @Test
  fun englishUnitsWithADecimalPoint() {
    assertEquals("2.37\u00A0GB", Format.bytes(2_370_065_536, Locale.US))
    assertEquals("806\u00A0MB", Format.bytes(806_058_240, Locale.US))
    assertEquals("2\u00A0GB", Format.bytes(2_000_000_000, Locale.US))
    assertEquals("512\u00A0B", Format.bytes(512, Locale.US))
  }

  @Test
  fun russianAndUkrainianUnitsWithADecimalComma() {
    assertEquals("2,37\u00A0ГБ", Format.bytes(2_370_065_536, Locale.forLanguageTag("ru")))
    assertEquals("806\u00A0МБ", Format.bytes(806_058_240, Locale.forLanguageTag("uk")))
    assertEquals("2\u00A0ГБ", Format.bytes(2_000_000_000, Locale.forLanguageTag("uk")))
    assertEquals("512\u00A0Б", Format.bytes(512, Locale.forLanguageTag("ru")))
  }

  /** An ordinary space is where a line may break: "2.37" at the end of one line, "GB" on the next. */
  @Test
  fun theNumberAndItsUnitAreNeverSeparatedByABreakableSpace() {
    for (tag in listOf("en", "ru", "uk")) {
      for (bytes in listOf(0L, 512L, 12_500_000L, 806_058_240L, 2_000_000_000L, 2_370_000_000L, 1_500_000_000_000L)) {
        val text = Format.bytes(bytes, Locale.forLanguageTag(tag))
        assertFalse(text, text.contains(' '))
        assertEquals(text, 1, text.count { it == '\u00A0' })
      }
    }
  }
}
