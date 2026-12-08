package dev.lomio.domain

import dev.lomio.llama.CacheChoice
import dev.lomio.llama.CacheLimit
import dev.lomio.llama.CacheRules
import dev.lomio.llama.FlashAttention
import dev.lomio.llama.KvCacheType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContextCacheSettingsTest {
  @Test
  fun everyCombinationResolves() {
    for (fa in FlashAttention.entries) {
      for (kv in KvCacheType.entries) {
        for (allows in listOf(true, false)) {
          val cpu = CacheRules.resolve(fa, kv, gpu = false, modelAllowsQuantized = allows)
          val expected =
            when {
              kv == KvCacheType.F16 -> CacheChoice(fa, KvCacheType.F16)
              fa == FlashAttention.OFF -> CacheChoice(fa, KvCacheType.F16, CacheLimit.FLASH_ATTENTION_OFF)
              !allows -> CacheChoice(fa, KvCacheType.F16, CacheLimit.MODEL)
              else -> CacheChoice(fa, kv)
            }
          assertEquals("$fa $kv allows=$allows", expected, cpu)
          assertEquals(
            "gpu $fa $kv",
            CacheChoice(FlashAttention.AUTO, KvCacheType.F16, CacheLimit.GPU),
            CacheRules.resolve(fa, kv, gpu = true, modelAllowsQuantized = allows),
          )
        }
      }
    }
  }

  @Test
  fun nothingSetMeansLlamaCppsDefaults() {
    val p = LoadSettings().toLoadParams()
    assertEquals(FlashAttention.AUTO, p.flashAttention)
    assertEquals(KvCacheType.F16, p.kvCacheType)
  }

  @Test
  fun storedValuesRoundTripAndLayer() {
    for (fa in FlashAttention.entries) {
      for (kv in KvCacheType.entries) {
        val stored = SettingsJson.encodeLoad(LoadSettings(flashAttention = fa.id, kvCacheType = kv.id))
        val read = SettingsJson.decodeLoad(stored)!!.toLoadParams()
        assertEquals(fa, read.flashAttention)
        assertEquals(kv, read.kvCacheType)
      }
    }
    val global = LoadSettings(flashAttention = "on", kvCacheType = "q8_0")
    // A model that says nothing inherits; what it sets wins field by field.
    assertEquals(global, SettingsResolver.load(global, LoadSettings()))
    val model = SettingsResolver.load(global, LoadSettings(flashAttention = "off")).toLoadParams()
    assertEquals(FlashAttention.OFF, model.flashAttention)
    assertEquals(KvCacheType.Q8_0, model.kvCacheType)
  }

  @Test
  fun anUnknownStoredValueKeepsTheRestOfTheRecord() {
    // Written by a newer version, or damaged: the context length must survive.
    val read = SettingsJson.decodeLoad("""{"nCtx":8192,"flashAttention":"sideways","kvCacheType":"q2_0"}""")!!
    assertEquals(8192, read.nCtx)
    assertEquals(FlashAttention.AUTO, read.toLoadParams().flashAttention)
    assertEquals(KvCacheType.F16, read.toLoadParams().kvCacheType)
    // A record from before these settings.
    val old = SettingsJson.decodeLoad("""{"nCtx":2048}""")!!
    assertNull(old.flashAttention)
    assertNull(old.kvCacheType)
  }
}
