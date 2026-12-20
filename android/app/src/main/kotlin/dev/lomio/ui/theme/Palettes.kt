package dev.lomio.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import dev.lomio.data.settings.Palette

/** Each accent has light and dark foregrounds, a pair of containers and a tinted surface ramp. */
private fun colors(dark: Boolean, ink: Color, deep: Color, soft: Color, accent: Color, night: Color, paper: Color): ColorScheme {
  val base = if (dark) DarkScheme else LightScheme
  val surface = if (dark) night else paper
  val primary = if (dark) accent else deep
  val container = if (dark) deep else soft
  val text = if (dark) soft else ink
  fun raised(amount: Float) = lerp(surface, if (dark) soft else ink, amount)
  return base.copy(
    primary = primary, onPrimary = if (dark) ink else Color.White,
    primaryContainer = container, onPrimaryContainer = text,
    secondary = primary, onSecondary = if (dark) ink else Color.White,
    secondaryContainer = lerp(surface, container, .72f), onSecondaryContainer = text,
    surfaceTint = primary, inversePrimary = if (dark) deep else accent,
    surface = surface, background = surface, surfaceVariant = raised(.13f),
    surfaceContainerLowest = if (dark) lerp(night, Color.Black, .34f) else Color.White,
    surfaceContainerLow = raised(.04f), surfaceContainer = raised(.07f),
    surfaceContainerHigh = raised(.10f), surfaceContainerHighest = raised(.14f),
    surfaceBright = if (dark) raised(.18f) else paper,
    surfaceDim = if (dark) night else raised(.16f),
    outlineVariant = raised(.23f),
  )
}

private fun makeScheme(palette: Palette, dark: Boolean): ColorScheme =
  when (palette) {
    Palette.LAGOON -> if (dark) DarkScheme else LightScheme
    Palette.IRIS -> colors(
      dark, Color(0xFF281548), Color(0xFF53398E), Color(0xFFEEE5FF),
      Color(0xFFD1B7FF), Color(0xFF15121F), Color(0xFFFBF8FF),
    )
    Palette.EMBER -> colors(
      dark, Color(0xFF381600), Color(0xFF873B09), Color(0xFFFFE6D1),
      Color(0xFFFFB681), Color(0xFF1C1512), Color(0xFFFFF9F4),
    )
    Palette.GROVE -> colors(
      dark, Color(0xFF0E2A18), Color(0xFF235B37), Color(0xFFD9F6DF),
      Color(0xFF97DEAD), Color(0xFF101915), Color(0xFFF5FBF5),
    )
  }

private val schemes = Palette.entries.associateWith { makeScheme(it, false) to makeScheme(it, true) }

internal fun Palette.scheme(dark: Boolean): ColorScheme = schemes.getValue(this).let { if (dark) it.second else it.first }

internal fun ColorScheme.withBlackBackground(enabled: Boolean): ColorScheme =
  if (!enabled) this
  else copy(
    surface = Color.Black, background = Color.Black,
    surfaceContainerLowest = Color.Black, surfaceDim = Color.Black,
  )
