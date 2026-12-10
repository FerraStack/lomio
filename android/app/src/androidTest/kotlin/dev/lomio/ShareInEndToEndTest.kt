package dev.lomio

import android.app.Activity
import android.app.Application
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lomio.data.db.ModelSource
import dev.lomio.data.db.ModelState
import dev.lomio.ui.chat.ChatViewModel
import dev.lomio.ui.chat.SharedDraft
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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
 * straight at the activity, bypassing the manifest filters) must change nothing. The draft must
 * survive first-run onboarding, a rotation and the system recreating the app from its saved state.
 */
@RunWith(AndroidJUnit4::class)
class ShareInEndToEndTest {
  @get:Rule val compose = createAndroidComposeRule<MainActivity>()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val app
    get() = instrumentation.targetContext.applicationContext as LomioApp

  private class Shell(val output: String, val exit: Int)

  /**
   * Runs [script] in a shell, like `adb shell` does, and returns everything it printed (stdout and
   * stderr together) with its exit status. (`executeShellCommand(String)` splits on whitespace and
   * ignores quotes, so a multi-word extra would arrive in pieces.)
   */
  private fun shell(script: String): Shell {
    val (stdout, stdin) = instrumentation.uiAutomation.executeShellCommandRw("sh")
    ParcelFileDescriptor.AutoCloseOutputStream(stdin).use { it.write("($script) 2>&1\necho EXIT=$?\n".toByteArray()) }
    val out = ParcelFileDescriptor.AutoCloseInputStream(stdout).use { it.readBytes().decodeToString() }
    val exit = Regex("EXIT=(\\d+)").findAll(out).lastOrNull()?.groupValues?.get(1)?.toInt()
    assertTrue("the shell never reported an exit status: $out", exit != null)
    return Shell(out, exit!!)
  }

  /**
   * `am start -W [args]`, which must have delivered the intent: exit status 0, no error on either
   * stream, and the activity manager's own "Status: ok". A refused or unresolvable start fails
   * here, so a test can never pass by sending nothing.
   */
  private fun start(args: String): String {
    val r = shell("am start -W $args")
    assertEquals("am start failed (exit ${r.exit}): ${r.output}", 0, r.exit)
    assertFalse("am start reported an error: ${r.output}", r.output.contains("Error") || r.output.contains("Exception"))
    assertTrue("am start did not deliver the intent: ${r.output}", r.output.contains("Status: ok"))
    return r.output
  }

  private var chatsBefore = 0
  private var previousOnboardingDone = true
  private val unloadedModels = mutableListOf<String>()

  @Before
  fun noFirstRunScreens() {
    runBlocking {
      previousOnboardingDone = app.container.settings.settings.first().onboardingDone
      // With no model, first-run screens would cover the chat.
      app.container.settings.update { it.copy(onboardingDone = true) }
      chatsBefore = app.container.chats.observeHistory("").first().size
    }
    compose.waitForIdle()
  }

  @After
  fun restoreSettings() {
    runBlocking { app.container.settings.update { it.copy(onboardingDone = previousOnboardingDone) } }
  }

  private fun draftShown(text: String, substring: Boolean = false) =
    compose.onAllNodes(hasSetTextAction() and hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty()

  /** The message field: the drawer's search box (off screen, but in the tree) is a text field too. */
  private fun field() = compose.onNode(hasSetTextAction() and !hasTestTag("drawer_search_input"))

  private fun draftText(): String =
    field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text

  private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

  private fun attachedImages() = compose.onAllNodesWithContentDescription("Attached image 1").fetchSemanticsNodes().size

  /** A refused image-only share leaves no draft: no note, no instruction chips, nothing in the field. */
  private fun assertNoPhantomDraft() {
    assertFalse("a draft note was shown for a share that landed nothing", shown(DRAFT_KEPT))
    assertFalse("instruction chips were shown over an empty draft", shown("Summarize") || shown("Translate") || shown("Explain"))
  }

  private fun noChatWasCreated() = assertEquals(chatsBefore, runBlocking { app.container.chats.observeHistory("").first().size })

  private fun storedImages() = File(app.filesDir, "attachments").walkTopDown().filter { it.isFile }.count()

  @Test
  fun aFailedStartFailsTheTest() {
    // The helper itself: an activity that doesn't exist must not look like a delivered share.
    assertThrows(AssertionError::class.java) { start("-n ${app.packageName}/dev.lomio.NoSuchActivity -a android.intent.action.SEND") }
  }

  @Test
  fun sharedTextLandsAsADraftWithChips() {
    start("-a android.intent.action.SEND -t text/plain -p ${app.packageName} --es android.intent.extra.TEXT '$LINK_TEXT'")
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
    start("-a android.intent.action.PROCESS_TEXT -t text/plain -p ${app.packageName} --es android.intent.extra.PROCESS_TEXT '$SELECTION'")
    compose.waitUntil(15_000) { draftShown(SELECTION) }
    compose.waitUntil(5_000) { shown("Explain") }
    Thread.sleep(500)
    E2eShots.capture("e2e_share_2_ask_selection")
    noChatWasCreated()
  }

  @Test
  fun oversizedTextIsCutWithAStatusOnTheFirstScreen() {
    val big = "lorem ipsum ".repeat(600) // 7,199 characters once trimmed
    start("-a android.intent.action.SEND -t text/plain -p ${app.packageName} --es android.intent.extra.TEXT '$big'")
    compose.waitUntil(15_000) { draftShown("lorem ipsum", substring = true) }
    // The status is a line of its own above the draft, on the first screen: displayed, not just present.
    compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("share_truncated")).fetchSemanticsNodes().isNotEmpty() }
    val status = compose.onNodeWithTag("share_truncated")
    status.assertIsDisplayed()
    val window = compose.onRoot().fetchSemanticsNode().boundsInRoot
    val at = status.fetchSemanticsNode().boundsInRoot
    assertTrue("the status ($at) is outside the window ($window)", at.top >= window.top && at.bottom <= window.bottom && at.left >= window.left && at.right <= window.right)
    assertTrue("the status ($at) sits below the message field", at.bottom <= field().fetchSemanticsNode().boundsInRoot.top)
    // The text itself is cut and carries no marker.
    val text = draftText()
    assertTrue("the draft is far shorter than what was sent: ${text.length}", text.length < 6_100)
    assertFalse(text.contains("Shortened"))
    Thread.sleep(500)
    E2eShots.capture("e2e_share_4_cut_status")
    noChatWasCreated()
  }

  @Test
  fun intentsThatBypassTheFiltersChangeNothing() {
    // A draft that hostile intents must not replace.
    start("-a android.intent.action.SEND -t text/plain -p ${app.packageName} --es android.intent.extra.TEXT '$BASELINE'")
    compose.waitUntil(15_000) { draftShown(BASELINE) }
    val imagesBefore = storedImages()

    // Straight at the activity, so the manifest's filters can't help: the parser alone refuses them.
    // Each start is checked to have been delivered (exit status, "Status: ok"), and after each one the
    // draft is still the baseline.
    val hostile =
      listOf(
        "-a android.intent.action.SEND -t application/pdf --es android.intent.extra.TEXT 'wrong type'",
        "-a android.intent.action.SEND -t image/png --eu android.intent.extra.STREAM file:///data/local/tmp/e2e-model.gguf",
        "-a android.intent.action.SEND -t image/png --eu android.intent.extra.STREAM http://example.org/a.png",
        "-a android.intent.action.SEND -t text/plain --ei android.intent.extra.TEXT 42",
        "-a android.intent.action.PROCESS_TEXT",
      )
    var leaked = false
    for (args in hostile) {
      start("-n ${app.packageName}/dev.lomio.MainActivity $args")
      compose.waitForIdle()
      leaked = leaked || draftShown("wrong type") || attachedImages() > 0
      assertTrue("a hostile intent replaced the draft: $args", draftShown(BASELINE))
    }

    // The observable end: intents reach the activity in the order they were sent, so once a valid
    // share that came after them is on screen, every hostile one has been handled. (The wait polls
    // for anything the hostile ones may have shown on the way.)
    start("-a android.intent.action.SEND -t text/plain -p ${app.packageName} --es android.intent.extra.TEXT '$CANARY'")
    compose.waitUntil(15_000) {
      leaked = leaked || draftShown("wrong type") || attachedImages() > 0
      draftShown(CANARY)
    }
    assertFalse("a hostile intent showed its content", leaked)
    assertEquals("a hostile intent copied an image", imagesBefore, storedImages())
    assertEquals(0, attachedImages())
    noChatWasCreated()
  }

  @Test
  fun aSharedImageIsAttachedAndAFakeOneIsRefused() {
    val resolver = instrumentation.targetContext.contentResolver
    val image = pngImage("lomio-share-test.png", 64, 48)
    // Declared as an image, but the provider says it's text.
    val fake = insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "lomio-share-test.txt", "text/plain") { it.write("not an image".toByteArray()) }
    try {
      share(image)
      compose.waitUntil(15_000) { attachedImages() > 0 }
      compose.waitUntil(5_000) { shown("Summarize") }
      Thread.sleep(500)
      E2eShots.capture("e2e_share_3_image")

      share(fake)
      compose.waitUntil(15_000) { shown(NOT_AN_IMAGE) }
      // Nothing landed, so there is no draft: the refusal stands alone (an earlier draft was replaced
      // by this share). Wait for the message to finish fading in; this is the frame of it.
      Thread.sleep(600)
      assertTrue("the refusal is still shown", shown(NOT_AN_IMAGE))
      assertNoPhantomDraft()
      E2eShots.capture("e2e_share_5_image_rejected")
      assertEquals("the refused file must not leave an attachment", 0, attachedImages())
      noChatWasCreated()
    } finally {
      resolver.delete(image, null, null)
      resolver.delete(fake, null, null)
    }
  }

  @Test
  fun anImageWithTooManyPixelsIsRefusedAndLeavesNoCopy() {
    val resolver = instrumentation.targetContext.contentResolver
    // A tiny file with a huge header: 16,385 x 1 pixels, over the side limit.
    val wide = pngImage("lomio-share-wide.png", 16_385, 1)
    val before = storedImages()
    try {
      share(wide)
      compose.waitUntil(15_000) { shown("The resolution of that image is too high to attach") }
      Thread.sleep(600)
      assertNoPhantomDraft()
      assertEquals(0, attachedImages())
      assertEquals("no stored image, thumbnail or partial copy", before, storedImages())
      assertEquals("no temporary import file is left", emptyList<String>(), File(app.filesDir, "attachments").listFiles().orEmpty().map { it.name }.filter { it.startsWith("import-") })
      noChatWasCreated()
    } finally {
      resolver.delete(wide, null, null)
    }
  }

  // ---- First run: the share outlives onboarding ----

  private fun withoutModels() {
    runBlocking {
      app.container.modelManager.unload()
      for (m in app.container.models.observeModels().first()) app.container.models.delete(m.id)
    }
  }

  @Test
  fun aShareThatOpenedTheAppBeforeOnboardingIsStillThereOnceAfterSkipping() {
    withoutModels()
    runBlocking { app.container.settings.update { it.copy(onboardingDone = false) } }
    compose.waitUntil(15_000) { shown("Get started") }

    start("-a android.intent.action.SEND -t text/plain -p ${app.packageName} --es android.intent.extra.TEXT '$LINK_TEXT'")
    // Still on the welcome screen: nothing of the share is shown, and nothing was lost.
    compose.waitForIdle()
    assertTrue(shown("Get started"))
    compose.onNodeWithText("Get started").performClick()
    compose.waitUntil(15_000) { shown("Skip for now") }
    compose.onNodeWithText("Skip for now").performClick()

    // The chat opens on the original share: exactly once, unsent, Send off without a model.
    compose.waitUntil(15_000) { draftShown(LINK_TEXT) }
    assertEquals(LINK_TEXT, draftText())
    compose.waitUntil(5_000) { shown("Summarize") && shown("Translate") && shown("Explain") }
    compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
    assertTrue(shown(DRAFT_KEPT))
    Thread.sleep(500)
    E2eShots.capture("e2e_share_6_after_onboarding")
    noChatWasCreated()
  }

  @Test
  fun aShareThatOpenedTheAppBeforeOnboardingIsStillThereOnceAfterStartChat() {
    withoutModels()
    // The notification permission dialog would cover the screen when Download is tapped.
    shell("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
    val local = File(app.filesDir, "models/local/e2e-share-model.gguf")
    runBlocking { app.container.settings.update { it.copy(onboardingDone = false) } }
    compose.waitUntil(15_000) { shown("Get started") }
    var starterId: String? = null
    try {
      start("-a android.intent.action.SEND -t text/plain -p ${app.packageName} --es android.intent.extra.TEXT '$LINK_TEXT'")
      compose.waitForIdle()
      assertTrue(shown("Get started"))
      compose.onNodeWithText("Get started").performClick()
      compose.waitUntil(15_000) { compose.onAllNodes(hasText("Download · ", substring = true)).fetchSemanticsNodes().isNotEmpty() }
      compose.onNode(hasText("Download · ", substring = true)).performClick()

      // The starter's download is a real queued row; a 2 GB download is no use here, so it is stopped
      // and the row is made a finished download of the tiny model pushed for the other tests.
      compose.waitUntil(30_000) { runBlocking { app.container.models.all() }.any { it.source == ModelSource.HF } }
      val row = runBlocking { app.container.models.all() }.first { it.source == ModelSource.HF }
      starterId = row.id
      runBlocking { app.container.models.pause(row.id) }
      local.parentFile!!.mkdirs()
      ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/e2e-model.gguf")).use { input ->
        local.outputStream().use { input.copyTo(it) }
      }
      assertTrue("model was not pushed to /data/local/tmp/e2e-model.gguf", local.length() > 1_000_000)
      // A stopped job may still write once after the stop: the row is set to ready again until the button is there.
      compose.waitUntil(30_000) {
        runBlocking {
          app.container.db.models().upsert(
            row.copy(
              state = ModelState.READY,
              filePath = local.absolutePath,
              sizeBytes = local.length(),
              bytesDone = local.length(),
              errorMessage = null,
              shards = null,
              mmprojFile = null,
              mmprojPath = null,
              mmprojSize = null,
              mmprojSha256 = null,
            ),
          )
        }
        shown("Start chatting")
      }
      compose.onNodeWithText("Start chatting").performClick()

      // The chat opens on the original share: exactly once, unsent.
      compose.waitUntil(30_000) { draftShown(LINK_TEXT) }
      assertEquals(LINK_TEXT, draftText())
      compose.waitUntil(5_000) { shown("Summarize") && shown("Translate") && shown("Explain") }
      assertFalse("onboarding is still up", shown("Start chatting"))
      Thread.sleep(500)
      E2eShots.capture("e2e_share_8_after_start_chat")
      noChatWasCreated()
    } finally {
      runBlocking {
        app.container.modelManager.unload()
        starterId?.let { app.container.models.delete(it) }
      }
      local.delete()
    }
  }

  // ---- Recreation: rotation, and the system recreating the app from its saved state ----

  /** What a process death does to the view models: gone, after the activity state was saved. */
  private val killViewModels =
    object : Application.ActivityLifecycleCallbacks {
      @Volatile var armed = false

      override fun onActivityPostSaveInstanceState(activity: Activity, outState: Bundle) {
        if (armed) (activity as ComponentActivity).viewModelStore.clear()
      }

      override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

      override fun onActivityStarted(activity: Activity) = Unit

      override fun onActivityResumed(activity: Activity) = Unit

      override fun onActivityPaused(activity: Activity) = Unit

      override fun onActivityStopped(activity: Activity) = Unit

      override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

      override fun onActivityDestroyed(activity: Activity) = Unit
    }

  private fun recreate(processDeath: Boolean) {
    killViewModels.armed = processDeath
    app.registerActivityLifecycleCallbacks(killViewModels)
    try {
      compose.activityRule.scenario.recreate()
    } finally {
      killViewModels.armed = false
      app.unregisterActivityLifecycleCallbacks(killViewModels)
    }
    compose.waitForIdle()
  }

  /** A shared image with a caption, a chip chosen and an edit at the end: the whole draft. */
  private fun makeADraft(image: Uri, caption: String = "Caption: $LINK_TEXT"): String {
    val intent =
      Intent(Intent.ACTION_SEND)
        .setType("image/png")
        .setPackage(app.packageName)
        .putExtra(Intent.EXTRA_STREAM, image)
        .putExtra(Intent.EXTRA_TEXT, caption)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    instrumentation.runOnMainSync { compose.activity.startActivity(intent) }
    compose.waitUntil(15_000) { draftShown(caption) && attachedImages() > 0 }
    compose.onNodeWithText("Translate").performClick()
    compose.waitUntil(5_000) { draftShown("Translate this.", substring = true) }
    val field = field()
    field.performTextInputSelection(TextRange(draftText().length))
    field.performTextInput("\n\nmy own edit")
    compose.waitUntil(5_000) { draftShown("my own edit", substring = true) }
    return draftText()
  }

  private fun assertTheWholeDraft(expected: String) {
    compose.waitUntil(15_000) { draftShown(expected) }
    assertEquals("text, with the chosen instruction and the edit", expected, draftText())
    compose.onNodeWithText("Translate").assertIsSelected()
    assertEquals("the copied image", 1, attachedImages())
    compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
    noChatWasCreated()
  }

  @Test
  fun theDraftSurvivesRotationAndSavedStateRecreationFromTheChat() {
    withoutModels()
    val image = pngImage("lomio-share-restore.png", 64, 48)
    try {
      val draft = makeADraft(image)

      recreate(processDeath = false) // rotation: the same view model
      assertTheWholeDraft(draft)

      recreate(processDeath = true) // saved state only: a new view model
      assertTheWholeDraft(draft)
      Thread.sleep(500)
      E2eShots.capture("e2e_share_7_restored")

      // A fresh share after the restoration is not suppressed: it replaces the restored draft.
      start("-a android.intent.action.SEND -t text/plain -p ${app.packageName} --es android.intent.extra.TEXT '$CANARY'")
      compose.waitUntil(15_000) { draftShown(CANARY) }
      assertEquals(CANARY, draftText())
      assertEquals("the image belonged to the first share", 0, attachedImages())
    } finally {
      instrumentation.targetContext.contentResolver.delete(image, null, null)
    }
  }

  // ---- PROBE (investigation only; not for merge): what the screen shows right after a recreation ----

  private fun probe(message: String) = Log.i("lomio-probe", message)

  /** One reading of the screen as text; an error while the screen is changing is the reading. */
  private fun sample(read: () -> Any): String = try { read().toString() } catch (e: Throwable) { "error(${e.javaClass.simpleName})" }

  /** The view model's draft, the object the screen reads, read on the main thread. */
  private fun vmDraft(): SharedDraft? {
    var out: SharedDraft? = null
    instrumentation.runOnMainSync {
      out = ViewModelProvider(compose.activity).get(ChatViewModel::class.java).state.value.sharedDraft
    }
    return out
  }

  /** The Selected semantics of the Translate chip, read now, with no wait for Compose to settle. */
  private fun chipState(): String {
    val nodes = compose.onAllNodesWithText("Translate").fetchSemanticsNodes()
    if (nodes.isEmpty()) return "absent"
    val config = nodes.first().config
    val selected = try { config[SemanticsProperties.Selected] } catch (e: Exception) { "no-property" }
    return "selected=$selected"
  }

  /** Polls for [windowMs] and logs only the moments the screen or the view model changed. */
  private fun timeline(label: String, expected: String, before: SharedDraft?, windowMs: Long) {
    val start = SystemClock.uptimeMillis()
    var last = ""
    while (SystemClock.uptimeMillis() - start < windowMs) {
      // A sample can land while the activity is between destroy and create: logged, not fatal.
      val d = try { vmDraft() } catch (e: Throwable) { null }
      val vm = if (d == null) "none" else if (d === before) "same" else "new"
      val line =
        "text=${sample { draftShown(expected) }} chip=${sample { chipState() }} vm=$vm " +
          "applied=${d?.applied?.action} vmText=${d?.text == expected}"
      if (line != last) {
        probe("$label +${SystemClock.uptimeMillis() - start}ms $line")
        last = line
      }
      Thread.sleep(16)
    }
    probe("$label done last=$last")
  }

  /** The recreation alone, with no Compose wait after it, so the first frames stay visible. */
  private fun recreateNoWait(processDeath: Boolean) {
    killViewModels.armed = processDeath
    app.registerActivityLifecycleCallbacks(killViewModels)
    try {
      compose.activityRule.scenario.recreate()
    } finally {
      killViewModels.armed = false
      app.unregisterActivityLifecycleCallbacks(killViewModels)
    }
  }

  /** The keys of the draft bundle the view model saved, found anywhere in [outState]. */
  private fun dumpDraft(outState: Bundle): String {
    fun find(b: Bundle, depth: Int): Bundle? {
      if (depth > 4) return null
      for (key in b.keySet()) {
        val nested = try { b.getBundle(key) } catch (e: RuntimeException) { null } ?: continue
        if (key == "draft") return nested
        find(nested, depth + 1)?.let { return it }
      }
      return null
    }
    val draft = find(outState, 0) ?: return "no draft bundle"
    val shared =
      draft.getBundle("shared")?.let { s ->
        "keys=${s.keySet().sorted()} textLen=${s.getString("text")?.length} action=${s.getString("action")} instruction=${s.getString("instruction")?.take(30)}"
      }
    return "draftKeys=${draft.keySet().sorted()} shared=${shared ?: "none"}"
  }

  private fun outcome(check: () -> Unit): String =
    try {
      check()
      "pass"
    } catch (e: Throwable) {
      "FAIL ${e.javaClass.simpleName}: ${e.message.orEmpty().lineSequence().take(4).joinToString(" | ")}".take(400)
    }

  @Test
  fun probeRotationAndRestoreTimeline() {
    withoutModels()
    val image = pngImage("lomio-share-probe.png", 64, 48)
    var savedDump = "none"
    val dumper =
      object : Application.ActivityLifecycleCallbacks {
        override fun onActivityPostSaveInstanceState(activity: Activity, outState: Bundle) {
          savedDump = try { dumpDraft(outState) } catch (e: Exception) { "dump failed ${e.javaClass.simpleName}" }
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

        override fun onActivityStarted(activity: Activity) = Unit

        override fun onActivityResumed(activity: Activity) = Unit

        override fun onActivityPaused(activity: Activity) = Unit

        override fun onActivityStopped(activity: Activity) = Unit

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(activity: Activity) = Unit
      }
    app.registerActivityLifecycleCallbacks(dumper)
    try {
      repeat(6) { i ->
        val draft = makeADraft(image, "Probe $i: $LINK_TEXT")
        compose.waitForIdle()
        val pre = vmDraft()
        probe("cycle=$i pre chip=${chipState()} applied=${pre?.applied?.action} vmText=${pre?.text == draft}")

        recreateNoWait(processDeath = false)
        probe("cycle=$i rotation saved=$savedDump")
        timeline("cycle=$i rotation", draft, pre, 1500)
        compose.waitForIdle()
        probe("cycle=$i rotation assert=${outcome { assertTheWholeDraft(draft) }}")

        val beforeRestore = vmDraft()
        recreateNoWait(processDeath = true)
        probe("cycle=$i restore saved=$savedDump")
        timeline("cycle=$i restore", draft, beforeRestore, 1500)
        compose.waitForIdle()
        probe("cycle=$i restore assert=${outcome { assertTheWholeDraft(draft) }}")
      }
    } finally {
      app.unregisterActivityLifecycleCallbacks(dumper)
      instrumentation.targetContext.contentResolver.delete(image, null, null)
    }
  }

  @Test
  fun theDraftSurvivesSavedStateRecreationWhileOnTheModelsScreen() {
    withoutModels()
    val image = pngImage("lomio-share-models.png", 64, 48)
    try {
      val draft = makeADraft(image)
      // Straight to the button's click action: the keyboard of the edit above may still cover the button.
      compose.onNodeWithText("Browse models").performSemanticsAction(SemanticsActions.OnClick)
      onModels()

      recreate(processDeath = true)
      // Still on Models; back to the chat, and the draft is whole.
      onModels()
      instrumentation.runOnMainSync { compose.activity.onBackPressedDispatcher.onBackPressed() }
      assertTheWholeDraft(draft)
    } finally {
      instrumentation.targetContext.contentResolver.delete(image, null, null)
    }
  }

  /** Waits for the Models screen (its Add model button); a frame is kept if it never comes. */
  private fun onModels() {
    try {
      compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("models-add")).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: ComposeTimeoutException) {
      E2eShots.capture("e2e_share_debug_models")
      throw e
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

  private fun pngImage(name: String, width: Int, height: Int): Uri =
    insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, name, "image/png") { out ->
      Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 90, 40)) }.compress(Bitmap.CompressFormat.PNG, 100, out)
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
    const val NOT_AN_IMAGE = "That file isn't an image, so it wasn't attached"
    const val DRAFT_KEPT = "What you shared is saved as a draft. Choose a model to send it."
    const val LINK_TEXT = "Worth reading: https://example.org/lviv-guide?lang=en"
    const val SELECTION = "The quick brown fox jumps over the lazy dog"
    const val BASELINE = "Baseline draft that hostile intents must not replace"
    const val CANARY = "Canary share sent after the hostile intents"
  }
}
