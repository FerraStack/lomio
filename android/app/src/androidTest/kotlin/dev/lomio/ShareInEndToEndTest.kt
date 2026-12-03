package dev.lomio

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Content shared from another app, on a real device. The intents are fired the way other apps
 * (and `adb`) fire them: `am start -a android.intent.action.SEND ...` and the text-selection
 * menu's PROCESS_TEXT. The text must land as a draft in a new chat, with the chips above it, and
 * nothing may be sent or stored as a chat until the user presses Send. Hostile intents (sent
 * straight at the activity, bypassing the manifest filters) must change nothing.
 */
@RunWith(AndroidJUnit4::class)
class ShareInEndToEndTest {
  @get:Rule val compose = createAndroidComposeRule<MainActivity>()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val app
    get() = instrumentation.targetContext.applicationContext as LomioApp

  /**
   * Runs [script] in a shell, like `adb shell` does. (`executeShellCommand(String)` splits on
   * whitespace and ignores quotes, so a multi-word extra would arrive in pieces.) `am` reports
   * a refused or unresolvable start as "Error:"; that fails the test rather than pass by doing nothing.
   */
  private fun sh(script: String): String {
    val (stdout, stdin) = instrumentation.uiAutomation.executeShellCommandRw("sh")
    ParcelFileDescriptor.AutoCloseOutputStream(stdin).use { it.write("$script\n".toByteArray()) }
    val out = ParcelFileDescriptor.AutoCloseInputStream(stdout).use { it.readBytes().decodeToString() }
    assertTrue("am failed: $out", !out.contains("Error") && !out.contains("Exception"))
    return out
  }

  private var chatsBefore = 0

  @Before
  fun noFirstRunScreens() {
    runBlocking {
      // With no model, first-run screens would cover the chat.
      app.container.settings.update { it.copy(onboardingDone = true) }
      chatsBefore = app.container.chats.observeHistory("").first().size
    }
    compose.waitForIdle()
  }

  private fun draftShown(text: String, substring: Boolean = false) =
    compose.onAllNodes(hasSetTextAction() and hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty()

  private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

  private fun noChatWasCreated() = assertEquals(chatsBefore, runBlocking { app.container.chats.observeHistory("").first().size })

  @Test
  fun sharedTextLandsAsADraftWithChips() {
    sh("am start -W -a android.intent.action.SEND -t text/plain -p dev.lomio --es android.intent.extra.TEXT '$LINK_TEXT'")
    compose.waitUntil(15_000) { draftShown(LINK_TEXT) }
    compose.waitUntil(5_000) { shown("Summarize") && shown("Translate") && shown("Explain") }
    Thread.sleep(500)
    E2eShots.capture("e2e_share_1_text")

    // A chip adds its instruction in front of the text; it doesn't send anything.
    compose.onNodeWithText("Summarize").performClick()
    compose.waitUntil(5_000) { draftShown("Summarize this briefly.\n\n$LINK_TEXT") }
    noChatWasCreated()
  }

  @Test
  fun selectedTextFromAskLomioLandsAsADraft() {
    sh("am start -W -a android.intent.action.PROCESS_TEXT -t text/plain -p dev.lomio --es android.intent.extra.PROCESS_TEXT '$SELECTION'")
    compose.waitUntil(15_000) { draftShown(SELECTION) }
    compose.waitUntil(5_000) { shown("Explain") }
    Thread.sleep(500)
    E2eShots.capture("e2e_share_2_ask_selection")
    noChatWasCreated()
  }

  @Test
  fun oversizedTextIsCutWithAVisibleNote() {
    val big = "lorem ipsum ".repeat(600) // 7,199 characters once trimmed
    sh("am start -W -a android.intent.action.SEND -t text/plain -p dev.lomio --es android.intent.extra.TEXT '$big'")
    compose.waitUntil(15_000) { draftShown("[Shortened: showing the first ", substring = true) }
    assertTrue(draftShown("of 7199 characters.]", substring = true))
    // The text itself is cut: it is far shorter than what was sent.
    assertTrue(!draftShown("lorem ipsum ".repeat(590), substring = true))
    noChatWasCreated()
  }

  @Test
  fun intentsThatBypassTheFiltersChangeNothing() {
    // Straight at the activity, so the manifest's filters can't help: the parser alone refuses them.
    sh("am start -W -n dev.lomio/.MainActivity -a android.intent.action.SEND -t application/pdf --es android.intent.extra.TEXT 'wrong type'")
    sh("am start -W -n dev.lomio/.MainActivity -a android.intent.action.SEND -t image/png --eu android.intent.extra.STREAM file:///data/local/tmp/e2e-model.gguf")
    sh("am start -W -n dev.lomio/.MainActivity -a android.intent.action.SEND -t image/png --eu android.intent.extra.STREAM http://example.org/a.png")
    sh("am start -W -n dev.lomio/.MainActivity -a android.intent.action.SEND -t text/plain --ei android.intent.extra.TEXT 42")
    sh("am start -W -n dev.lomio/.MainActivity -a android.intent.action.PROCESS_TEXT")
    Thread.sleep(2_000)
    compose.waitForIdle()
    assertTrue(!draftShown("wrong type"))
    assertTrue(!shown("Summarize"))
    assertEquals(0, compose.onAllNodesWithContentDescription("Attached image 1").fetchSemanticsNodes().size)
    noChatWasCreated()
  }

  @Test
  fun aSharedImageIsAttachedAndAFakeOneIsRefused() {
    val resolver = instrumentation.targetContext.contentResolver
    val image = insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "lomio-share-test.png", "image/png") { out ->
      val bmp = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 90, 40)) }
      bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
    }
    // Declared as an image, but the provider says it's text.
    val fake = insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "lomio-share-test.txt", "text/plain") { it.write("not an image".toByteArray()) }
    try {
      share(image)
      compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Attached image 1").fetchSemanticsNodes().isNotEmpty() }
      compose.waitUntil(5_000) { shown("Summarize") }
      Thread.sleep(500)
      E2eShots.capture("e2e_share_3_image")

      share(fake)
      compose.waitUntil(15_000) { shown("That file isn't an image, so it wasn't attached") }
      noChatWasCreated()
    } finally {
      resolver.delete(image, null, null)
      resolver.delete(fake, null, null)
    }
  }

  private fun share(uri: Uri) {
    val intent =
      Intent(Intent.ACTION_SEND)
        .setType("image/png")
        .setPackage(app.packageName)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    instrumentation.runOnMainSync { compose.activity.startActivity(intent) }
  }

  private fun insert(collection: Uri, name: String, mime: String, write: (java.io.OutputStream) -> Unit): Uri {
    val resolver = instrumentation.targetContext.contentResolver
    val values =
      ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
      }
    val uri = checkNotNull(resolver.insert(collection, values)) { "MediaStore refused $name" }
    resolver.openOutputStream(uri)!!.use(write)
    return uri
  }

  private companion object {
    const val LINK_TEXT = "Worth reading: https://example.org/lviv-guide?lang=en"
    const val SELECTION = "The quick brown fox jumps over the lazy dog"
  }
}
