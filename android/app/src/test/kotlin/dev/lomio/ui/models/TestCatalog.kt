package dev.lomio.ui.models

import java.io.File

/** The bundled starter list for screenshot and UI tests (read straight from the asset file). */
val RECOMMENDED: List<RecommendedModel> by lazy {
  RecommendedCatalog.parse(File("src/main/assets/${RecommendedCatalog.ASSET}").readText())
}
