package dev.lomio.ui

import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import dev.lomio.R
import dev.lomio.data.hf.TokenCheck
import dev.lomio.data.settings.AppSettings
import dev.lomio.data.settings.ThemeMode
import dev.lomio.ui.settings.SettingsScreen
import dev.lomio.ui.settings.TokenCheckState
import dev.lomio.ui.theme.LomioTheme
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Settings token test result at narrow widths and large fonts: it wraps between words only and
 * shows whole, in every language.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TokenTestRowLayoutTest {
  // The activity, for the view that serves the accessibility tree (see tokenFieldMovesByCharacter).
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val ctx: Context = ApplicationProvider.getApplicationContext()

  private var fontScale by mutableFloatStateOf(1f)
  private var dark by mutableStateOf(false)
  private var check by mutableStateOf<TokenCheckState?>(null)
  private var filled by mutableStateOf(true)

  private val sampleToken = "hf_example"

  /** The obfuscation character of the masked token: what a filled field shows, and only that. */
  private val MASK = '•'

  private val unreachable =
    TokenCheckState.Done(TokenCheck.Unreachable(UnknownHostException("Unable to resolve host \"huggingface.co\"")))

  /** Every result the row can show, with the text it shows. */
  private fun results(): List<Pair<TokenCheckState, String>> =
    listOf(
      unreachable to ctx.getString(R.string.token_unreachable, ctx.getString(R.string.net_no_connection)),
      TokenCheckState.Done(TokenCheck.Rejected(401)) to ctx.getString(R.string.token_rejected),
      TokenCheckState.Done(TokenCheck.Valid("example-user")) to ctx.getString(R.string.token_valid, "example-user"),
      TokenCheckState.Checking to ctx.getString(R.string.token_checking),
    )

  /** What is wrong with the text [shown] as laid out: a line ending inside a word, overflow or a cut. */
  private fun problems(shown: String): List<String> {
    compose.onNodeWithText(shown, useUnmergedTree = true).performScrollTo()
    compose.waitForIdle()
    val node = compose.onNodeWithText(shown, useUnmergedTree = true)
    val results = mutableListOf<TextLayoutResult>()
    node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
    val layout = node.fetchSemanticsNode().drawnLayout(results.single())
    val found = mutableListOf<String>()
    for (line in 0 until layout.lineCount - 1) {
      val end = layout.getLineEnd(line)
      if (!shown[end - 1].isWhitespace() && !shown[end].isWhitespace()) {
        found += "a line breaks inside a word: \"${shown.substring(layout.getLineStart(line), end)}\" | \"${shown.substring(end).take(12)}\""
      }
    }
    // The drawn layout, not the one the semantics action rebuilds: that one is not sized like the node
    // and reports overflow for a short label that shows whole.
    if (layout.hasVisualOverflow || layout.size.height > node.fetchSemanticsNode().size.height) found += "visual overflow"
    runCatching { node.assertWhollyVisible(shown) }.onFailure { found += it.message.orEmpty() }
    // The first break says enough; a column of single letters has dozens.
    return found.take(2).map { "$it (${layout.lineCount} lines, ${layout.size.width}px wide)" }
  }

  private fun checkRow(language: String, width: Int, scales: List<Float>, frameScale: Float? = null) {
    assertEquals(language, ctx.resources.configuration.locales[0].language)
    assertEquals(width, ctx.resources.configuration.screenWidthDp)
    compose.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalInspectionMode provides true, LocalDensity provides Density(density.density, fontScale)) {
        LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) {
          SettingsScreen(AppSettings(hfToken = "hf_example"), {}, {}, tokenCheck = check)
        }
      }
    }
    val button = ctx.getString(R.string.token_test)
    val failures = mutableListOf<String>()
    for (scale in scales) {
      for ((state, text) in results()) {
        fontScale = scale
        check = state
        compose.waitForIdle()
        val at = "$language ${width}dp ${scale}x"
        failures += problems(button).map { "$at button: $it" }
        failures += problems(text).map { "$at \"$text\": $it" }
      }
    }
    if (frameScale != null) {
      val text = results().first().second
      fontScale = frameScale
      check = unreachable
      for (isDark in listOf(false, true)) {
        dark = isDark
        compose.waitForIdle()
        compose.onNodeWithText(text, useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        val mode = if (isDark) "dark" else "light"
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/token_large_font_${language}_${width}dp_${frameScale}x_$mode.png")
      }
    }
    // After the captures, so a failing run still leaves the frames to look at.
    assertTrue(failures.joinToString("\n", prefix = "\n"), failures.isEmpty())
  }

  @Test @Config(qualifiers = "w360dp-h640dp-xhdpi")
  fun en360() = checkRow("en", 360, listOf(1.3f, 2f), frameScale = 2f)

  @Test @Config(qualifiers = "w411dp-h891dp-xhdpi")
  fun en411() = checkRow("en", 411, listOf(1.3f, 2f))

  @Test @Config(qualifiers = "ru-w360dp-h640dp-xhdpi")
  fun ru360() = checkRow("ru", 360, listOf(1.3f, 2f))

  @Test @Config(qualifiers = "ru-w411dp-h891dp-xhdpi")
  fun ru411() = checkRow("ru", 411, listOf(1.3f, 1.5f, 2f), frameScale = 1.5f)

  @Test @Config(qualifiers = "uk-w360dp-h640dp-xhdpi")
  fun uk360() = checkRow("uk", 360, listOf(1.3f, 2f), frameScale = 2f)

  @Test @Config(qualifiers = "uk-w411dp-h891dp-xhdpi")
  fun uk411() = checkRow("uk", 411, listOf(1.3f, 2f))

  // A width and a scale between the ones above.

  @Test @Config(qualifiers = "w385dp-h780dp-xhdpi")
  fun en385() = checkRow("en", 385, listOf(1.3f, 1.5f, 2f))

  @Test @Config(qualifiers = "ru-w385dp-h780dp-xhdpi")
  fun ru385() = checkRow("ru", 385, listOf(1.3f, 1.5f, 2f))

  @Test @Config(qualifiers = "uk-w385dp-h780dp-xhdpi")
  fun uk385() = checkRow("uk", 385, listOf(1.3f, 1.5f, 2f), frameScale = 2f)

  /**
   * The token label, in normal flow above its field: the Downloads header and the label are whole,
   * do not overlap each other or the field's text, and the label sits above the field. The field
   * keeps the label as its name for TalkBack, and the visible label is hidden from it: spoken once.
   */
  private fun checkLabelLayout(language: String, width: Int) {
    assertEquals(language, ctx.resources.configuration.locales[0].language)
    assertEquals(width, ctx.resources.configuration.screenWidthDp)
    val label = ctx.getString(R.string.settings_hf_token)
    val section = ctx.getString(R.string.settings_downloads)
    compose.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalInspectionMode provides true, LocalDensity provides Density(density.density, fontScale)) {
        LomioTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false) {
          // Keyed on the state: the field keeps the text it is first given, so empty and filled are two compositions.
          key(filled) { SettingsScreen(AppSettings(hfToken = if (filled) sampleToken else ""), {}, {}, tokenCheck = null) }
        }
      }
    }
    val failures = mutableListOf<String>()
    for (scale in listOf(1.3f, 1.5f, 2f)) {
      for (isDark in listOf(false, true)) {
        for (isFilled in listOf(true, false)) {
          fontScale = scale
          dark = isDark
          filled = isFilled
          compose.waitForIdle()
          val state = if (isFilled) "filled" else "empty"
          val mode = if (isDark) "dark" else "light"
          failures += labelProblems(label, section, "$language ${width}dp ${scale}x $state $mode", isFilled)
          // After the audit, so a failing run still leaves the frame to look at.
          compose.onRoot().captureRoboImage("build/outputs/roborazzi/token_label_${language}_${width}dp_${scale}x_${state}_$mode.png")
        }
      }
    }
    assertTrue(failures.joinToString("\n", prefix = "\n"), failures.isEmpty())
  }

  /** What is wrong with the token label on screen now (after scrolling the field into view), or nothing. */
  private fun labelProblems(label: String, section: String, at: String, filled: Boolean): List<String> {
    // The token field is the one with a password mask; the Chat prompt field is also an editable text.
    val field = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password), useUnmergedTree = true)
    field.performScrollTo()
    compose.waitForIdle()
    val fieldNode = field.fetchSemanticsNode()
    val headerLines = compose.onNodeWithText(section, useUnmergedTree = true).fetchSemanticsNode().textLines()
    val labelLines = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().textLines()
    // The field's text, for what it shows. Its position is not used: the editable node starts at the label's top,
    // so its text lines are placed too high. The box the text sits in is the tallest shaped child (the outline).
    val fieldLines = fieldNode.textLines()
    val box = fieldNode.children.filter { it.config.contains(SemanticsProperties.Shape) }.maxByOrNull { it.size.height }?.boundsInRoot
    val found = mutableListOf<String>()
    if (headerLines.isEmpty() || labelLines.isEmpty()) found += "$at: no laid-out text for the header or the label"
    if (box == null) found += "$at: no box around the token field"
    (headerLines + labelLines).filter { it.hidden || !it.whole }.forEach { found += "$at: a line is cut or off screen: ${it.describe()}" }
    val groups = listOf("section header" to headerLines, "label" to labelLines)
    for ((i, first) in groups.withIndex()) {
      for ((name, second) in groups.drop(i + 1)) {
        for (a in first.second) {
          for (b in second) {
            if (a.full.overlapsBy(b.full)) found += "$at: ${first.first} \"${a.text}\" overlaps $name \"${b.text}\""
          }
        }
      }
    }
    // The label sits above the box the field text is in, so it cannot overlap the text.
    if (box != null && labelLines.isNotEmpty() && labelLines.any { it.full.overlapsBy(box) || it.full.bottom > box.top + LINE_TOLERANCE_PX }) {
      found += "$at: the label is not above the token field"
    }
    // The text is masked: a filled field shows dots only, an empty one shows nothing.
    val shown = fieldLines.joinToString("") { it.text }
    if (filled && shown.isEmpty()) found += "$at: the filled field shows no text"
    if (filled && !shown.all { it == MASK }) found += "$at: the filled field shows text that is not masked: \"$shown\""
    if (!filled && shown.isNotEmpty()) found += "$at: the empty field shows \"$shown\""
    // The field is editable and named by its own text, not by a content description, which replaces the text for TalkBack.
    if (fieldNode.config.contains(SemanticsProperties.ContentDescription)) found += "$at: the field has a content description"
    if (!fieldNode.config.contains(SemanticsActions.SetText)) found += "$at: the field cannot be edited by accessibility services"
    if (fieldNode.config.contains(SemanticsProperties.HideFromAccessibility)) found += "$at: the field is hidden from accessibility"
    // The label is announced once, as part of the field: the only merged node with that text is the field.
    val announced = compose.onAllNodes(hasText(label)).fetchSemanticsNodes()
    if (announced.size != 1 || !announced.single().config.contains(SemanticsActions.SetText)) {
      found += "$at: the label is not announced once, with the field (${announced.size} nodes)"
    }
    return found
  }

  /** TalkBack moves by character over the token text: from the start, two next-character actions leave the selection at 2. */
  @Test @Config(qualifiers = "w360dp-h640dp-xhdpi")
  fun tokenFieldMovesByCharacter() {
    compose.setContent {
      LomioTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
        SettingsScreen(AppSettings(hfToken = sampleToken), {}, {})
      }
    }
    compose.waitForIdle()
    val matcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)
    val field = compose.onNode(matcher, useUnmergedTree = true)
    field.performSemanticsAction(SemanticsActions.SetSelection) { it(0, 0, true) }
    compose.waitForIdle()
    val mergedField = compose.onNode(matcher).fetchSemanticsNode()
    val view = requireNotNull(compose.activity.window.decorView.findView("androidx.compose.ui.platform.AndroidComposeView")) { "no Compose view in the window" }
    val provider = view.accessibilityNodeProvider
    diagnoseTraversal(view, provider, mergedField, "field")
    val args =
      Bundle().apply {
        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT, AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER)
        putBoolean(AccessibilityNodeInfo.ACTION_ARGUMENT_EXTEND_SELECTION_BOOLEAN, false)
      }
    val results = mutableListOf<Boolean>()
    repeat(2) {
      results += provider.performAction(mergedField.id, AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY, args)
      compose.waitForIdle()
    }
    val afterMerged = compose.onNode(matcher).fetchSemanticsNode()
    println("TOKENDUMP results=$results selection=${afterMerged.config.getOrNull(SemanticsProperties.TextSelectionRange)}")
    assertTrue("next-character actions returned $results", results.all { it })
    assertEquals(2, afterMerged.config[SemanticsProperties.TextSelectionRange].end)
    assertFalse(afterMerged.config.contains(SemanticsProperties.ContentDescription))
  }

  /** Temporary diagnostic: the stages of the delegate's traversal for [node], by reflection, to the test log. */
  private fun diagnoseTraversal(view: View, provider: Any, node: SemanticsNode, tag: String) {
    val hosts = listOf(provider, view)
    println("TOKENDUMP diag $tag provider=${provider.javaClass.name} fields=${provider.javaClass.declaredFields.map { "${it.name}:${it.type.simpleName}" }}")
    val delegate =
      hosts.firstNotNullOfOrNull { host ->
        host.javaClass.declaredFields.onEach { it.isAccessible = true }.map { it.get(host) }
          .firstOrNull { it?.javaClass?.name?.endsWith("AndroidComposeViewAccessibilityDelegateCompat") == true }
      } ?: error("no accessibility delegate on the provider or the view")
    fun method(name: String, vararg types: Class<*>) = delegate.javaClass.getDeclaredMethod(name, *types).apply { isAccessible = true }
    val intType = Int::class.javaPrimitiveType!!
    val boolType = Boolean::class.javaPrimitiveType!!
    val text = runCatching { method("getIterableTextForAccessibility", SemanticsNode::class.java).invoke(delegate, node) }
    val selEnd = runCatching { method("getAccessibilitySelectionEnd", SemanticsNode::class.java).invoke(delegate, node) }
    val iterator = runCatching { method("getIteratorForGranularity", SemanticsNode::class.java, intType).invoke(delegate, node, 1) }
    val segmentIterator = Class.forName("androidx.compose.ui.platform.AccessibilityIterators\$TextSegmentIterator")
    val following = iterator.getOrNull()?.let { runCatching { segmentIterator.getMethod("following", intType).invoke(it, 0) } }
    val cursor = runCatching { delegate.javaClass.getDeclaredField("accessibilityCursorPosition").apply { isAccessible = true }.get(delegate) }
    val setSel = runCatching { method("setAccessibilitySelection", SemanticsNode::class.java, intType, intType, boolType).invoke(delegate, node, 0, 1, false) }
    println("TOKENDUMP diag $tag text=${text.getOrElse { "EXC $it" }} selEnd=${selEnd.getOrElse { "EXC $it" }} iterator=${iterator.getOrElse { "EXC $it" }?.javaClass?.simpleName} following0=${(following?.getOrElse { "EXC $it" } as? IntArray)?.toList() ?: following?.getOrElse { "EXC $it" }} cursor=${cursor.getOrElse { "EXC $it" }} setAccessibilitySelection01=${setSel.getOrElse { "EXC $it" }}")
  }

  /** Temporary control: a plain BasicTextField, no label and no mask, through the same accessibility path. */
  @Test @Config(qualifiers = "w360dp-h640dp-xhdpi")
  fun diagPlainFieldMovesByCharacter() {
    compose.setContent {
      val state = rememberTextFieldState(sampleToken)
      BasicTextField(state = state)
    }
    compose.waitForIdle()
    val matcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText)
    compose.onNode(matcher, useUnmergedTree = true).performSemanticsAction(SemanticsActions.SetSelection) { it(0, 0, true) }
    compose.waitForIdle()
    val node = compose.onNode(matcher).fetchSemanticsNode()
    val view = requireNotNull(compose.activity.window.decorView.findView("androidx.compose.ui.platform.AndroidComposeView")) { "no Compose view in the window" }
    val provider = view.accessibilityNodeProvider
    diagnoseTraversal(view, provider, node, "plain")
    val args =
      Bundle().apply {
        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT, AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER)
        putBoolean(AccessibilityNodeInfo.ACTION_ARGUMENT_EXTEND_SELECTION_BOOLEAN, false)
      }
    val results = mutableListOf<Boolean>()
    repeat(2) {
      results += provider.performAction(node.id, AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY, args)
      compose.waitForIdle()
    }
    println("TOKENDUMP plain results=$results selection=${compose.onNode(matcher).fetchSemanticsNode().config.getOrNull(SemanticsProperties.TextSelectionRange)}")
  }

  /** The view that serves the semantics tree to accessibility services, found by its class. */
  private fun View.findView(className: String): View? {
    if (javaClass.name == className) return this
    if (this is ViewGroup) {
      for (i in 0 until childCount) getChildAt(i).findView(className)?.let { return it }
    }
    return null
  }

  private fun Rect.overlapsBy(other: Rect): Boolean =
    left + LINE_TOLERANCE_PX < other.right && other.left + LINE_TOLERANCE_PX < right &&
      top + LINE_TOLERANCE_PX < other.bottom && other.top + LINE_TOLERANCE_PX < bottom

  // Each width at the fonts and themes the frames cover; a height that fits the scrolled section.

  @Test @Config(qualifiers = "w360dp-h640dp-xhdpi") fun labelEn360() = checkLabelLayout("en", 360)
  @Test @Config(qualifiers = "w372dp-h700dp-xhdpi") fun labelEn372() = checkLabelLayout("en", 372)
  @Test @Config(qualifiers = "w385dp-h780dp-xhdpi") fun labelEn385() = checkLabelLayout("en", 385)
  @Test @Config(qualifiers = "w398dp-h800dp-xhdpi") fun labelEn398() = checkLabelLayout("en", 398)
  @Test @Config(qualifiers = "w411dp-h891dp-xhdpi") fun labelEn411() = checkLabelLayout("en", 411)
  @Test @Config(qualifiers = "ru-w360dp-h640dp-xhdpi") fun labelRu360() = checkLabelLayout("ru", 360)
  @Test @Config(qualifiers = "ru-w372dp-h700dp-xhdpi") fun labelRu372() = checkLabelLayout("ru", 372)
  @Test @Config(qualifiers = "ru-w385dp-h780dp-xhdpi") fun labelRu385() = checkLabelLayout("ru", 385)
  @Test @Config(qualifiers = "ru-w398dp-h800dp-xhdpi") fun labelRu398() = checkLabelLayout("ru", 398)
  @Test @Config(qualifiers = "ru-w411dp-h891dp-xhdpi") fun labelRu411() = checkLabelLayout("ru", 411)
  @Test @Config(qualifiers = "uk-w360dp-h640dp-xhdpi") fun labelUk360() = checkLabelLayout("uk", 360)
  @Test @Config(qualifiers = "uk-w372dp-h700dp-xhdpi") fun labelUk372() = checkLabelLayout("uk", 372)
  @Test @Config(qualifiers = "uk-w385dp-h780dp-xhdpi") fun labelUk385() = checkLabelLayout("uk", 385)
  @Test @Config(qualifiers = "uk-w398dp-h800dp-xhdpi") fun labelUk398() = checkLabelLayout("uk", 398)
  @Test @Config(qualifiers = "uk-w411dp-h891dp-xhdpi") fun labelUk411() = checkLabelLayout("uk", 411)
}
