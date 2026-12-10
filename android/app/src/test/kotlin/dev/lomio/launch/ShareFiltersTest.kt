package dev.lomio.launch

import dev.lomio.domain.TextFiles
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The MIME types the manifest offers for sharing into Lomio are read from the manifest itself: each
 * one that is not an image must be a text type the app reads, so a share the filter admits is never
 * one the app refuses for its type. A filter that names a wider type fails here.
 */
class ShareFiltersTest {
  @Test
  fun everyNamedShareTypeIsATextTypeTheAppReads() {
    // Unit tests run from the module directory.
    val manifest = File("src/main/AndroidManifest.xml").readText()
    val types = Regex("android:mimeType=\"([^\"]+)\"").findAll(manifest).map { it.groupValues[1] }.toList()
    val text = types.filterNot { it.startsWith("image/") }
    assertTrue("the manifest names the text types it shares: ${text.size}", text.size >= 17)
    text.forEach { mime -> assertTrue(mime, TextFiles.isSupportedType("", mime)) }
    // Images stay as they were: the exact image wildcard, nothing wider.
    assertTrue(types.filter { it.startsWith("image/") }.all { it == "image/*" })
  }
}
