package dev.lomio.ui.models

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import dev.lomio.domain.Fit
import dev.lomio.domain.MemoryFit
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecommendedCatalogTest {
  private val sha = "a".repeat(64)
  private val rev = "b".repeat(40)

  private fun entry(
    name: String = "M",
    file: String = "m-Q4_0.gguf",
    revision: String = rev,
    sizeBytes: Long = 1000,
    sha256: String = sha,
    tier: String = "tiny",
    minRamGb: Int = 4,
    projector: String = "",
    description: String = """{"en": "Fine."}""",
  ) =
    """{"name":"$name","repo":"o/r","revision":"$revision","file":"$file","sizeBytes":$sizeBytes,"sha256":"$sha256",
      "quant":"Q4_0","tier":"$tier","minRamGb":$minRamGb$projector,"description":$description}"""

  private fun catalog(vararg entries: String, version: Int = 1) = """{"version":$version,"models":[${entries.joinToString(",")}]}"""

  private val bundled = File("src/main/assets/${RecommendedCatalog.ASSET}").readText()

  @Test
  fun bundledFileParsesWithEveryRequiredField() {
    val models = RecommendedCatalog.parse(bundled)
    assertTrue("4-8 entries expected, got ${models.size}", models.size in 4..8)
    models.forEach { m ->
      assertTrue(m.title, m.title.isNotBlank() && m.repo.contains('/') && m.file.endsWith(".gguf") && m.quant.isNotBlank())
      assertTrue(m.title, m.sizeBytes > 0 && m.minRamGb > 0 && m.revision.length == 40 && m.sha256.length == 64)
      // Every locale the app ships has a note, so no language falls back to English by accident.
      assertEquals(m.title, setOf("en", "ru", "uk"), m.descriptions.keys)
      m.projector?.let { assertTrue(m.title, it.file.contains("mmproj") && it.sizeBytes > 0) }
      assertEquals(m.sizeBytes + (m.projector?.sizeBytes ?: 0), m.totalBytes)
    }
    // The three tiers and at least one vision model are covered.
    assertEquals(ModelTier.entries.toSet(), models.map { it.tier }.toSet())
    assertTrue(models.any { it.vision })
    // Listed small to large, which is the order the Models screen shows.
    assertEquals(models.sortedBy { it.tier }, models)
  }

  @Test
  fun bundledAssetIsPackagedInTheApp() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals(bundled, context.assets.open(RecommendedCatalog.ASSET).bufferedReader().use { it.readText() })
    assertEquals(RecommendedCatalog.parse(bundled), RecommendedCatalog.load(context))
  }

  @Test
  fun downloadFilesArePinnedToTheRevision() {
    RecommendedCatalog.parse(bundled).filter { it.vision }.forEach { m ->
      val weights = m.toHfFile()
      val projector = m.toProjectorFile()!!
      assertEquals(m.revision, weights.revision)
      assertEquals(m.revision, projector.revision)
      assertEquals(m.repo, projector.repo)
      assertEquals(m.projector!!.file, projector.path)
      assertEquals(m.totalBytes, weights.sizeBytes + projector.sizeBytes)
      assertFalse(weights.isProjector)
    }
  }

  @Test
  fun ramTargetsFitTheSamePreDownloadEstimateUsedByTheApp() {
    RecommendedCatalog.parse(bundled).forEach { m ->
      val nominalRam = m.minRamGb * (1L shl 30)
      val estimate = m.memoryEstimate(ModelsViewModel.DEFAULT_CTX)
      assertEquals(m.title, Fit.FITS, MemoryFit.verdict(estimate, nominalRam, nominalRam))
      val smallerRam = listOf(2, 3, 4, 6, 8, 12, 16).last { it < m.minRamGb } * (1L shl 30)
      assertTrue(m.title, MemoryFit.verdict(estimate, smallerRam, smallerRam) != Fit.FITS)
      // Available RAM can still be lower than the nominal target.
      assertEquals(m.title, Fit.WONT_FIT, MemoryFit.verdict(estimate, estimate.totalBytes - 1, nominalRam))
    }
  }

  @Test
  fun noteFallsBackToEnglish() {
    val m = RecommendedCatalog.parse(catalog(entry(description = """{"en": "Hello", "uk": "Привіт"}"""))).single()
    assertEquals("Привіт", m.note("uk"))
    assertEquals("Hello", m.note("ru"))
    assertEquals("Hello", m.note("de"))
  }

  @Test
  fun parsesOptionalProjectorAndTier() {
    val p = ""","projector":{"file":"m-mmproj-F16.gguf","sizeBytes":50,"sha256":"$sha"}"""
    val m = RecommendedCatalog.parse(catalog(entry(tier = "Medium", projector = p))).single()
    assertEquals(ModelTier.MEDIUM, m.tier)
    assertEquals(1050, m.totalBytes)
    assertNotNull(m.projector)
  }

  @Test
  fun rejectsSplitWeightsAndProjectors() {
    val splitWeights = entry(file = "weights-00001-of-00002.gguf")
    val splitProjector = entry(
      projector = ""","projector":{"file":"mmproj-00002-of-00002.gguf","sizeBytes":50,"sha256":"$sha"}""",
    )
    assertTrue(assertThrows(IllegalArgumentException::class.java) {
      RecommendedCatalog.parse(catalog(splitWeights))
    }.message.orEmpty().contains("weights must be a single GGUF"))
    assertTrue(assertThrows(IllegalArgumentException::class.java) {
      RecommendedCatalog.parse(catalog(splitProjector))
    }.message.orEmpty().contains("projector must be a single GGUF"))
  }

  @Test
  fun rejectsMalformedEntries() {
    fun bad(vararg e: String, version: Int = 1) {
      assertThrows(Exception::class.java) { RecommendedCatalog.parse(catalog(*e, version = version)) }
    }
    bad(entry(), version = 2)
    bad(entry(name = " "))
    bad(entry(file = "m.bin"))
    bad(entry(revision = "main"))
    bad(entry(sizeBytes = 0))
    bad(entry(sha256 = "xyz"))
    bad(entry(sha256 = "A".repeat(64)))
    bad(entry(tier = "huge"))
    bad(entry(minRamGb = 0))
    bad(entry(description = """{"uk": "Лише українська"}"""))
    bad(entry(description = """{"en": "ok", "ru": " "}"""))
    bad(entry(projector = ""","projector":{"file":"other.gguf","sizeBytes":5,"sha256":"$sha"}"""))
    bad(entry(projector = ""","projector":{"file":"mmproj-F16.gguf","sizeBytes":0,"sha256":"$sha"}"""))
    bad(entry(), entry()) // duplicate repo + file
    assertThrows(Exception::class.java) { RecommendedCatalog.parse("not json") }
    assertThrows(Exception::class.java) { RecommendedCatalog.parse("""{"version":1,"models":[{"name":"x"}]}""") }
  }
}
