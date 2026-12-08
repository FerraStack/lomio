package dev.lomio.launch

import android.content.ComponentName
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.R
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

/**
 * The static launcher shortcut has to name its package literally, so the debug build, whose
 * applicationId has a suffix, carries its own copy of the file. These tests run the debug variant.
 */
@RunWith(AndroidJUnit4::class)
class ShortcutsXmlTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()

  @Test
  fun theStaticShortcutOpensThisBuildNotTheReleaseInstall() {
    assertEquals("dev.lomio.debug", context.packageName)
    val android = "http://schemas.android.com/apk/res/android"
    val targets = mutableListOf<ComponentName>()
    context.resources.getXml(R.xml.shortcuts).use { xml ->
      while (xml.next() != XmlPullParser.END_DOCUMENT) {
        if (xml.eventType == XmlPullParser.START_TAG && xml.name == "intent") {
          targets += ComponentName(xml.getAttributeValue(android, "targetPackage"), xml.getAttributeValue(android, "targetClass"))
        }
      }
    }
    assertEquals(listOf(ComponentName(context.packageName, "dev.lomio.MainActivity")), targets)
  }

  @Test
  fun theDebugCopyDiffersOnlyInTheTargetPackage() {
    fun shortcuts(variant: String) =
      File("src/$variant/res/xml/shortcuts.xml").readText().replace(Regex("(?s)<!--.*?-->\\s*"), "")
    assertEquals(
      shortcuts("main").replace("android:targetPackage=\"dev.lomio\"", "android:targetPackage=\"dev.lomio.debug\""),
      shortcuts("debug"),
    )
  }
}
