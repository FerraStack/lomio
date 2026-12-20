package dev.lomio.data

import dev.lomio.data.transfer.HubModel
import dev.lomio.data.transfer.PocketPalModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PocketPalModelsTest {
  private fun models(json: String) = json.byteInputStream().use(PocketPalModels::read)

  @Test fun onlyPocketPalExportNamesGetSpecialHandlingOnShare() {
    val file = "pal_my_local_1_v2.0_2026-12-11_01-04-59.json"
    assertEquals(true, PocketPalModels.isExportName(file))
    assertEquals(true, PocketPalModels.isExportName(file.replace(".json", " (1).json")))
    for (name in listOf(null, "pal_backup.json", "../$file", "chat_$file", file + ".txt", file + "\n", "pal_" + "_".repeat(300) + file)) {
      assertEquals(false, PocketPalModels.isExportName(name))
    }
  }

  @Test fun readsBothModelFieldsAndKeepsQuantAndSubfolder() {
    val ref = "demo/mini-GGUF"
    val export = """{"version":"2.0","systemPrompt":"private","thumbnail_url":"https://example.org",
      "defaultModel":{"id":"$ref/quants/a.Q4_0.gguf","hfUrl":"https://huggingface.co/$ref"},
      "promptGenerationModel":{"author":"demo","repo":"mini-GGUF","filename":"b.Q8_0.gguf"}}"""
    assertEquals(
      listOf(HubModel(ref, "quants/a.Q4_0.gguf"), HubModel(ref, "b.Q8_0.gguf")),
      models("[$export,$export]"),
    )
  }

  @Test fun excludesRemoteApisAndProjectorsEvenWhenTheirIdsLookLikeModels() {
    val pal = """{"version":"2.0","defaultModel":{"origin":"remote","id":"org/api"},
      "promptGenerationModel":{"origin":"hf","id":"org/gguf","hfModelFile":{"rfilename":"model.gguf"}}}"""
    assertEquals(listOf(HubModel("org/gguf", "model.gguf")), models(pal))
    assertEquals(emptyList<HubModel>(), models("""{"defaultModel":{"serverId":"custom","id":"org/api"}}"""))
    assertEquals(emptyList<HubModel>(), models("""{"defaultModel":{"modelType":"projection","id":"org/model/a.gguf"}}"""))
  }

  @Test fun neverOpensAPathInAnotherAppOrImportsAChatAsAModel() {
    assertEquals(emptyList<HubModel>(), models("""{"defaultModel":{"isLocal":true,"id":"xx/yy/a.gguf","fullPath":"/private/a.gguf"}}"""))
    assertEquals(emptyList<HubModel>(), models("""[{"messages":[{"text":"test/model/model.gguf"}]}]"""))
  }

  @Test fun acceptsHubLinksAndRejectsUntrustedDestinationsAndTraversal() {
    assertEquals(HubModel("foo/bar", "sub/a b.gguf"), PocketPalModels.reference("https://huggingface.co/foo/bar/resolve/main/sub/a%20b.gguf?download=true"))
    assertEquals(HubModel("foo/bar"), PocketPalModels.reference("foo/bar"))
    for (invalid in listOf(
      "https://huggingface.co.evil.org/u/r", "https://huggingface.co@other.example/u/r",
      "https://huggingface.co/u/r/blob/wrong-rev/a.gguf", "file:///u/r/a.gguf",
      "https://huggingface.co/u/r/resolve/main/%2e%2e/test.gguf", "u/r/../../a.gguf", "u/r/mmproj-F16.gguf",
    )) assertNull(invalid, PocketPalModels.reference(invalid))
  }

  @Test fun boundedParserRejectsOverlargeAndDeepDocuments() {
    assertThrows(IllegalArgumentException::class.java) { models("[".repeat(40) + "]".repeat(40)) }
    assertThrows(IllegalArgumentException::class.java) { models(" ".repeat(4 * 1024 * 1024 + 1)) }
  }
}
