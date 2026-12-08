package dev.lomio.data

import dev.lomio.data.hf.HfApiException
import dev.lomio.data.hf.HfClient
import dev.lomio.data.hf.HfListingLimitException
import dev.lomio.data.hf.HfLimits
import dev.lomio.data.hf.TokenCheck
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * Hugging Face replies are untrusted input: oversized, truncated, wrongly typed or carrying unsafe
 * paths and ids must end in a clear [HfApiException] (an `IOException`, which the screens already
 * show as an error), never a crash, a hang or a huge allocation.
 */
class HfClientHardeningTest {
  private val server = MockWebServer()

  @Before fun setUp() = server.start()

  @After fun tearDown() = server.close()

  private fun client() = HfClient(OkHttpClient(), server.url("/").toString().removeSuffix("/"))

  private fun reply(body: String, code: Int = 200) = server.enqueue(MockResponse.Builder().code(code).body(body).build())

  private val sha = "0123456789abcdef0123456789abcdef01234567"

  /** The two replies `ggufFiles` reads: the revision, then the tree. */
  private fun tree(body: String) {
    reply("""{"id":"o/r","sha":"$sha"}""")
    reply(body)
  }

  private suspend fun assertHfError(block: suspend () -> Unit) {
    try {
      block()
      fail("expected an HfApiException")
    } catch (e: HfApiException) {
      assertTrue("a clear message", e.message!!.isNotBlank())
    }
  }

  // --- oversized replies ---

  @Test
  fun aReplyOverTheLimitIsRefusedWhetherOrNotItAnnouncesItsLength() = runTest {
    val big = "[" + "x".repeat((HfLimits.MAX_BODY_BYTES + 10).toInt()) + "]"
    reply(big) // Content-Length is set
    assertHfError { client().search("q") }
    server.enqueue(MockResponse.Builder().chunkedBody(big, 64 * 1024).build()) // no length announced
    assertHfError { client().search("q") }
    reply(big)
    assertHfError { client().commitSha("o/r") }
    tree(big)
    assertHfError { client().ggufFiles("o/r") }
  }

  @Test
  fun aReplyJustUnderTheLimitIsStillRead() = runTest {
    val pad = " ".repeat((HfLimits.MAX_BODY_BYTES - 2).toInt())
    reply("[$pad]")
    assertEquals(emptyList<Any>(), client().search("q"))
  }

  @Test
  fun anOversizedWhoAmIIsReportedAsUnreachableNotThrown() = runTest {
    reply("x".repeat((HfLimits.MAX_BODY_BYTES + 1).toInt()))
    assertTrue(client().checkToken("t") is TokenCheck.Unreachable)
  }

  // --- not the JSON we expect ---

  private val garbage =
    listOf(
      "",
      "   ",
      "null",
      "42",
      "\"just a string\"",
      "{}",
      "[",
      "[{",
      """[{"id":""",
      """[{"id":"a/b"""",
      "<html><body>Rate limited</body></html>",
      """{"error":"Invalid username or password."}""",
      """[{"id":5}]""",
      """[{"id":"a/b","downloads":"many"}]""",
      """[{"id":"a/b","likes":99999999999999999999999}]""",
      """[null]""",
      """[[]]""",
      "\u0000\u0001\u0002",
      "[" + "[".repeat(100_000),
      "{\"a\":".repeat(50_000),
    )

  @Test
  fun everyKindOfWrongReplyBecomesAnHfApiException() = runTest {
    for (text in garbage) {
      reply(text)
      assertHfError { client().search("q") }
      reply(text)
      assertHfError { client().commitSha("o/r") }
      tree(text)
      assertHfError { client().ggufFiles("o/r") }
    }
  }

  @Test
  fun deeplyNestedJsonIsRefusedBeforeItIsParsed() = runTest {
    reply("[".repeat(2_000_000) + "]".repeat(2_000_000))
    assertHfError { client().search("q") }
    // Brackets inside strings are not nesting.
    reply("""[{"id":"a/b","lastModified":"${"[".repeat(5000)}"}]""")
    assertEquals(1, client().search("q").size)
  }

  @Test
  fun whoAmIWithWrongJsonIsUnreachableNotAnException() = runTest {
    for (text in garbage) {
      reply(text)
      assertTrue("for <$text>", client().checkToken("t") is TokenCheck.Unreachable)
    }
  }

  @Test
  fun aServerErrorKeepsItsOwnMessage() = runTest {
    reply("", code = 503)
    try {
      client().search("q")
      fail()
    } catch (e: IOException) {
      assertEquals("Hugging Face returned HTTP 503", e.message)
    }
  }

  // --- unsafe values inside well-formed JSON ---

  @Test
  fun searchDropsIdsThatWouldEscapeTheUrlPath() = runTest {
    val ids = listOf("../../etc/passwd", "a/b/c", "a/b?x=1", "a/b#frag", "a/%2e%2e", "/a/b", "a/", "/", "", "a b/c", "a/b\u0000", "a/..", "../b", "a" + "x".repeat(200) + "/b")
    val items = (ids.map { """{"id":${jsonString(it)}}""" } + """{"id":"good/repo"}""").joinToString(",")
    reply("[$items]")
    assertEquals(listOf("good/repo"), client().search("q").map { it.id })
  }

  @Test
  fun searchCapsTheNumberOfModelsAndTidiesNumbersAndFields() = runTest {
    val many = (1..1_000).joinToString(",") { """{"id":"o/m$it","downloads":-5,"likes":-1}""" }
    reply("[$many]")
    val models = client().search("q")
    assertEquals(HfLimits.MAX_MODELS, models.size)
    assertTrue(models.all { it.downloads == 0L && it.likes == 0L })

    val long = "x".repeat(10_000)
    reply("""[{"id":"o/m","author":"$long","lastModified":"$long"}]""")
    val m = client().search("q").single()
    assertEquals("o", m.author)
    assertEquals(null, m.lastModified)
  }

  @Test
  fun searchStopsDecodingAtItsCapSoNothingAfterItIsBuilt() = runTest {
    // Entries a full decode would choke on, right after the last one that is kept.
    val kept = (1..HfLimits.MAX_MODELS).joinToString(",") { """{"id":"o/m$it"}""" }
    reply("""[$kept,{"id":5},null,"not an entry"""")
    val models = client().search("q")
    assertEquals(HfLimits.MAX_MODELS, models.size)
    assertEquals("o/m${HfLimits.MAX_MODELS}", models.last().id)
    // The same junk one entry earlier is inside the cap, and the reply is refused.
    val one = (1 until HfLimits.MAX_MODELS).joinToString(",") { """{"id":"o/m$it"}""" }
    reply("""[$one,{"id":5}]""")
    assertHfError { client().search("q") }
  }

  @Test
  fun listingDropsPathsThatEscapeTheRepoOrThePhone() = runTest {
    val paths =
      listOf(
        "../evil.gguf",
        "a/../../evil.gguf",
        "/abs/evil.gguf",
        "a//b.gguf",
        "./x.gguf",
        "a/./x.gguf",
        "dir\\evil.gguf",
        "ctrl\u0007.gguf",
        "nul\u0000.gguf",
        "x".repeat(600) + ".gguf",
        ".gguf/",
      )
    val entries = paths.joinToString(",") { """{"type":"file","path":${jsonString(it)},"size":5}""" }
    tree("""[$entries,{"type":"file","path":"sub/ok.gguf","size":7}]""")
    assertEquals(listOf("sub/ok.gguf"), client().ggufFiles("o/r").map { it.path })
  }

  @Test
  fun listingDropsCorruptSizesAndHashes() = runTest {
    tree(
      """[{"type":"file","path":"neg.gguf","size":-1},
         {"type":"file","path":"huge.gguf","size":9223372036854775807},
         {"type":"file","path":"lfsneg.gguf","size":10,"lfs":{"oid":"a","size":-4}},
         {"type":"file","path":"lfshuge.gguf","size":10,"lfs":{"oid":"a","size":4611686018427387904}},
         {"type":"file","path":"badoid.gguf","size":10,"lfs":{"oid":"${"f".repeat(500)}","size":10}},
         {"type":"file","path":"ctrloid.gguf","size":10,"lfs":{"oid":"ab\ncd","size":10}},
         {"type":"file","path":"fine.gguf","size":10,"lfs":{"oid":"abc","size":99}}]"""
    )
    val files = client().ggufFiles("o/r")
    assertEquals(listOf("fine.gguf"), files.map { it.path })
    assertEquals(99, files.single().sizeBytes)
  }

  private fun gguf(name: String, size: Long = 100) = """{"type":"file","path":"$name","size":$size}"""

  @Test
  fun aListingOverTheLimitIsRefusedWithAMessageNotCutOff() = runTest {
    tree("[" + (1..HfLimits.MAX_FILES + 1).joinToString(",") { gguf("m$it.gguf", it.toLong()) } + "]")
    try {
      client().ggufFiles("o/r")
      fail("a listing over the limit was cut off silently")
    } catch (e: HfListingLimitException) {
      assertTrue(e.message!!.contains("${HfLimits.MAX_FILES}"))
    }
    // Exactly at the limit is fine.
    tree("[" + (1..HfLimits.MAX_FILES).joinToString(",") { gguf("m$it.gguf", it.toLong()) } + "]")
    assertEquals(HfLimits.MAX_FILES, client().ggufFiles("o/r").size)
  }

  @Test
  fun aProjectorListedAfterTwoThousandWeightsIsNotSilentlyDropped() = runTest {
    // 1,999 weights, then the projector last (and largest): with the old cut-off of 2,000 files taken
    // before anything else looked at the list, the projector fell off the end and the model lost vision.
    val weights = (1..HfLimits.MAX_FILES - 1).joinToString(",") { gguf("w$it-Q4_K_M.gguf", it.toLong()) }
    tree("[$weights,${gguf("mmproj-F16.gguf", 999_999)}]")
    val files = client().ggufFiles("o/r")
    assertEquals(HfLimits.MAX_FILES, files.size)
    assertEquals("mmproj-F16.gguf", dev.lomio.data.hf.Projectors.pick(files)?.path)
    // One more file and the listing is refused rather than the projector being the one to go.
    tree("[$weights,${gguf("w-extra-Q4_K_M.gguf", 5)},${gguf("mmproj-F16.gguf", 999_999)}]")
    try {
      client().ggufFiles("o/r")
      fail("the late projector was dropped without a word")
    } catch (e: HfListingLimitException) {
      // explicit
    }
  }

  @Test
  fun theShardsOfASplitModelAreNeverSplitAtTheLimit() = runTest {
    val singles = { n: Int -> (1..n).joinToString(",") { gguf("s$it-Q4_K_M.gguf", it.toLong()) } }
    fun parts(n: Int) = (1..n).joinToString(",") { gguf("big-Q8_0-%05d-of-%05d.gguf".format(it, n), 1_000_000L + it) }
    // A group that fits entirely inside the limit comes out whole.
    tree("[${singles(HfLimits.MAX_FILES - 3)},${parts(3)}]")
    val whole = dev.lomio.data.hf.Shards.group(client().ggufFiles("o/r")).single { it.isSplit }
    assertEquals(3, whole.parts.size)
    // A group that straddles the limit is refused as a listing, not delivered as a first part whose
    // other parts are "missing".
    tree("[${singles(HfLimits.MAX_FILES - 2)},${parts(3)}]")
    try {
      client().ggufFiles("o/r")
      fail("a shard group was split at the limit")
    } catch (e: HfListingLimitException) {
      // explicit
    }
  }

  @Test(timeout = 60_000)
  fun aDenseReplyUnderTheByteLimitIsStillBoundedByEntriesAndNotMaterialised() = runTest {
    // About 5.5 MB of tiny entries: under the 8 MiB reply limit, yet 150,000 entries.
    val dense = (1..150_000).joinToString(",") { """{"type":"file","path":"d$it.txt"}""" }
    assertTrue(dense.length < HfLimits.MAX_BODY_BYTES)
    tree("[$dense,${gguf("a.gguf")}]")
    try {
      client().ggufFiles("o/r")
      fail("a listing of 150,000 entries was accepted")
    } catch (e: HfListingLimitException) {
      assertTrue(e.message!!.contains("${HfLimits.MAX_TREE_ENTRIES}"))
    }
    // A dense reply under the entry limit is read, and what it holds is kept.
    val under = (1..HfLimits.MAX_TREE_ENTRIES - 2).joinToString(",") { """{"type":"directory","path":"d$it"}""" }
    tree("[$under,${gguf("a.gguf", 7)},${gguf("b.gguf", 5)}]")
    assertEquals(listOf("b.gguf", "a.gguf"), client().ggufFiles("o/r").map { it.path })
  }

  @Test
  fun aFileWithoutAUsableSizeIsNotOfferedForDownload() = runTest {
    // No size at all, zero, and an lfs record whose size is zero: nothing to check a download against.
    tree(
      """[{"type":"file","path":"nosize.gguf"},
         {"type":"file","path":"zero.gguf","size":0},
         {"type":"file","path":"lfszero.gguf","size":134,"lfs":{"oid":"abc","size":0}},
         {"type":"file","path":"ok.gguf","size":134,"lfs":{"oid":"abc","size":4096}}]"""
    )
    assertEquals(listOf("ok.gguf"), client().ggufFiles("o/r").map { it.path })
  }

  @Test
  fun aCommitIdThatIsNotACommitIsRefusedAndTheListingFallsBack() = runTest {
    for (bad in listOf("", "main", "../../x", "abc", "g".repeat(40), "a".repeat(65), "ab/cd12")) {
      reply("""{"sha":${jsonString(bad)}}""")
      assertHfError { client().commitSha("o/r") }
    }
    reply("""{"sha":"../../x"}""")
    reply("""[{"type":"file","path":"a.gguf","size":5}]""")
    val files = client().ggufFiles("o/r")
    assertEquals(1, files.size)
    assertEquals("the unsafe sha is not used as a revision", null, files[0].revision)
    // The tree was requested at the plain revision name, not at the hostile "sha".
    repeat(7) { server.takeRequest() } // the seven refused commit ids above
    server.takeRequest() // the revision lookup of the listing
    assertEquals("/api/models/o/r/tree/main", server.takeRequest().url.encodedPath)
  }

  @Test
  fun aRepositoryIdThatIsNotOwnerSlashNameNeverReachesTheNetwork() = runTest {
    val before = server.requestCount
    for (bad in listOf("../x", "a/b/c", "a", "", "a/b?x", "a/..", "%2e%2e/x")) {
      assertHfError { client().ggufFiles(bad) }
      assertHfError { client().commitSha(bad) }
    }
    assertEquals(before, server.requestCount)
  }

  @Test
  fun theValidators() {
    assertTrue(HfLimits.isRepoId("unsloth/Qwen3-1.7B-GGUF"))
    assertTrue(HfLimits.isRepoId("o/r"))
    assertFalse(HfLimits.isRepoId("o/r/x"))
    assertTrue(HfLimits.isCommitSha(sha))
    assertTrue(HfLimits.isCommitSha(sha + "0123456789abcdef01234567")) // sha256 repositories
    assertTrue(HfLimits.isCommitSha("abc123"))
    assertFalse(HfLimits.isCommitSha("main"))
    assertTrue(HfLimits.isSafeRepoPath("a/b-c_1.2/Model-Q4_K_M.gguf"))
    assertFalse(HfLimits.isSafeRepoPath(""))
  }

  // --- fuzzing with fixed seeds ---

  private val seedTree =
    """[{"type":"file","path":"A-Q4_K_M.gguf","size":134,"lfs":{"oid":"${"a".repeat(64)}","size":1000,"pointerSize":134}},
        {"type":"directory","path":"sub"},{"type":"file","path":"sub/mmproj-F16.gguf","size":4}]"""
  private val seedSearch = """[{"id":"unsloth/Qwen3-1.7B-GGUF","downloads":1234,"likes":56,"gated":false,"lastModified":"2026-10-01"},{"id":"meta/g","author":"meta","gated":"manual"}]"""

  /** Flips, drops and inserts bytes. */
  private fun mutate(text: String, rnd: Random): String {
    val b = text.toByteArray().toMutableList()
    repeat(1 + rnd.nextInt(5)) {
      if (b.isEmpty()) return@repeat
      val i = rnd.nextInt(b.size)
      when (rnd.nextInt(4)) {
        0 -> b[i] = rnd.nextInt(256).toByte()
        1 -> b.removeAt(i)
        2 -> b.add(i, "{}[]\",:0-".random(rnd).code.toByte())
        else -> while (b.size > i) b.removeAt(b.size - 1) // truncate
      }
    }
    return String(b.toByteArray())
  }

  @Test(timeout = 120_000)
  fun mutatedRepliesEndInAResultOrAnHfApiExceptionAndNothingElse() = runTest {
    for (seed in 0 until 150) {
      val rnd = Random(seed)
      reply(mutate(seedSearch, rnd))
      try {
        client().search("q")
      } catch (e: HfApiException) {
        // fine
      }
      tree(mutate(seedTree, rnd))
      try {
        client().ggufFiles("o/r")
      } catch (e: HfApiException) {
        // fine
      }
      reply(mutate("""{"name":"someone"}""", rnd))
      client().checkToken("t") // never throws
    }
  }

  private fun jsonString(s: String): String = kotlinx.serialization.json.JsonPrimitive(s).toString()
}
