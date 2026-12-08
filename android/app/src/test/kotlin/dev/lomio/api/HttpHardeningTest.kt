package dev.lomio.api

import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The local API server reads requests from any app on the phone (and, if the user exposes it, from
 * the network): hostile framing and bodies must end in an HTTP error status, never an exception that
 * escapes the handler, a negative array size, or an allocation larger than the body limit.
 */
class HttpHardeningTest {
  private fun parse(raw: String) = Http.readRequest(ByteArrayInputStream(raw.toByteArray(Charsets.ISO_8859_1)))

  private fun statusOf(raw: String): Int {
    try {
      parse(raw)
    } catch (e: ApiError) {
      return e.status
    }
    return 200
  }

  private fun chunked(body: String) = "POST /v1/chat/completions HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n$body"

  private fun post(length: String, body: String = "") =
    "POST /v1/chat/completions HTTP/1.1\r\nContent-Length: $length\r\n\r\n$body"

  // --- chunked bodies ---

  @Test
  fun aNegativeChunkSizeIsABadRequestNotAnException() {
    assertEquals(400, statusOf(chunked("-5\r\nhello\r\n0\r\n\r\n")))
    assertEquals(400, statusOf(chunked("-80000000\r\n")))
  }

  @Test
  fun chunkSizesThatAreNotNumbersOrDontFitAreBadRequests() {
    for (size in listOf("", "zz", "ffffffff", "100000000", "000100000000", "00000000ffffffff", "0x10", "00x1", "1 2", "+", "-")) {
      assertEquals("size <$size>", 400, statusOf(chunked("$size\r\nxx\r\n0\r\n\r\n")))
    }
  }

  @Test
  fun chunkSizesWithLeadingZerosAreValidHoweverManyDigitsThatMakes() {
    val zeros = "0".repeat(500)
    for (size in listOf("000000005", "0000000000000005", "${zeros}5", "000000005;ext=1")) {
      val req = parse(chunked("$size\r\nhello\r\n000000000\r\n\r\n"))!!
      assertEquals("size <${size.take(20)}>", "hello", req.body.decodeToString())
    }
    // Zeros don't widen the bound on what the size may be.
    assertEquals(413, statusOf(chunked("00000000007fffffff\r\n")))
  }

  @Test
  fun chunksThatAddUpToMoreThanTheLimitAreRefusedWithoutOverflowing() {
    assertEquals(413, statusOf(chunked("7fffffff\r\n")))
    // 5 bytes, then another 0x7fffffff: the Int sum 5 + 2147483647 wraps negative and used to pass.
    assertEquals(413, statusOf(chunked("5\r\nhello\r\n7fffffff\r\n")))
    assertEquals(413, statusOf(chunked("800001\r\n")))
  }

  @Test
  fun aChunkedBodyThatEndsEarlyIsABadRequest() {
    assertEquals(400, statusOf(chunked("")))
    assertEquals(400, statusOf(chunked("10\r\nshort")))
  }

  @Test
  fun framingThatIsNotCompleteIsABadRequest() {
    // Ends right after the zero chunk: the empty line that terminates the body never came.
    assertEquals(400, statusOf(chunked("5\r\nhello\r\n0\r\n")))
    assertEquals(400, statusOf(chunked("5\r\nhello\r\n0")))
    assertEquals(400, statusOf(chunked("5\r\nhello\r\n0\r\nX-T: v\r\n")))
    // Ends inside or before the CRLF that follows a chunk's data.
    assertEquals(400, statusOf(chunked("5\r\nhello")))
    assertEquals(400, statusOf(chunked("5\r\nhello\r")))
    assertEquals(400, statusOf(chunked("5\r\nhello\r\n")))
  }

  @Test
  fun bytesWhereTheLineBreakAfterAChunkBelongsAreABadRequest() {
    assertEquals(400, statusOf(chunked("5\r\nhelloXX0\r\n\r\n")))
    assertEquals(400, statusOf(chunked("5\r\nhello\rX0\r\n\r\n")))
    assertEquals(400, statusOf(chunked("5\r\nhello0\r\n\r\n")))
  }

  @Test
  fun endlessTrailersAreCutOffLikeEndlessHeaders() {
    val trailers = "X-T: v\r\n".repeat(20_000)
    assertEquals(431, statusOf(chunked("0\r\n$trailers\r\n")))
  }

  @Test
  fun aWellFormedChunkedBodyStillParses() {
    val req = parse(chunked("5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n"))!!
    assertEquals("hello world", req.body.decodeToString())
  }

  // --- content length ---

  @Test
  fun contentLengthThatIsNegativeHugeOrNotANumber() {
    for (len in listOf("-1", "abc", "", "1.5", "99999999999999999999", "9223372036854775807")) {
      val status = statusOf(post(len))
      assertTrue("length <$len> gave $status", status == 400 || status == 413)
    }
    assertEquals(413, statusOf(post((Http.MAX_BODY_BYTES + 1).toString())))
  }

  @Test
  fun aBodyShorterThanItsContentLengthIsABadRequest() {
    assertEquals(400, statusOf(post("100", "only ten b")))
  }

  @Test
  fun aBodyAtTheLimitIsAcceptedAndOneMoreByteIsNot() {
    assertEquals(Http.MAX_BODY_BYTES, parse(post(Http.MAX_BODY_BYTES.toString(), "x".repeat(Http.MAX_BODY_BYTES)))!!.body.size)
    assertEquals(413, statusOf(post((Http.MAX_BODY_BYTES + 1).toString(), "x")))
  }

  // --- framing ---

  @Test
  fun malformedRequestLinesAndHeaders() {
    assertEquals(400, statusOf("GET\r\n\r\n"))
    assertEquals(400, statusOf("GET / HTTP/2.0\r\n\r\n"))
    assertEquals(400, statusOf("GET / HTTP/1.1 extra\r\n\r\n"))
    assertEquals(400, statusOf("GET / HTTP/1.1\r\nno colon here\r\n\r\n"))
    assertEquals(400, statusOf("GET / HTTP/1.1\r\n: empty-name\r\n\r\n"))
    assertEquals(400, statusOf("GET / HTTP/1.1\r\nHost: a\r\n")) // closed inside the headers
  }

  @Test
  fun headerFloodsAreRefused() {
    assertEquals(431, statusOf("GET / HTTP/1.1\r\n" + "X-A: b\r\n".repeat(50_000) + "\r\n"))
    assertEquals(431, statusOf("GET /" + "a".repeat(100_000) + " HTTP/1.1\r\n\r\n"))
    assertEquals(431, statusOf("GET / HTTP/1.1\r\nX: " + "a".repeat(100_000) + "\r\n\r\n"))
  }

  @Test
  fun nothingAtAllIsNotARequest() {
    assertEquals(null, parse(""))
  }

  // --- fuzzing with fixed seeds: only ApiError or an IOException may come out ---

  private val valid =
    "POST /v1/chat/completions?x=1 HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\nContent-Length: 27\r\n\r\n" +
      """{"messages":[{"role":"u"}]}"""
  private val validChunked = chunked("5\r\nhello\r\n3\r\nabc\r\n0\r\n\r\n")

  private fun mustEndCleanly(raw: ByteArray) {
    try {
      Http.readRequest(ByteArrayInputStream(raw))
    } catch (e: ApiError) {
      // an HTTP error status
    } catch (e: IOException) {
      // a connection that ended mid-request
    }
  }

  @Test(timeout = 60_000)
  fun mutatedRequestsEndInARequestOrAnHttpError() {
    for (seed in 0 until 3_000) {
      val rnd = Random(seed)
      for (base in listOf(valid, validChunked)) {
        val b = base.toByteArray(Charsets.ISO_8859_1)
        repeat(1 + rnd.nextInt(5)) { b[rnd.nextInt(b.size)] = rnd.nextInt(256).toByte() }
        mustEndCleanly(if (rnd.nextBoolean()) b else b.copyOf(rnd.nextInt(b.size + 1)))
      }
    }
  }

  @Test(timeout = 60_000)
  fun randomBytesNeverEscape() {
    for (seed in 0 until 2_000) {
      val rnd = Random(50_000L + seed)
      mustEndCleanly(ByteArray(rnd.nextInt(0, 600)).also { rnd.nextBytes(it) })
    }
  }

  // --- the JSON inside the body ---

  @Test
  fun chatRequestsThatAreNotChatRequestsAre400() {
    val bad =
      listOf(
        "",
        "null",
        "[]",
        "{}",
        """{"messages":"hi"}""",
        """{"messages":[]}""",
        """{"messages":[null]}""",
        """{"messages":[{"role":5,"content":"x"}]}""",
        """{"messages":[{"role":"user","content":{}}]}""",
        """{"messages":[{"role":"user","content":[1]}]}""",
        """{"messages":[{"role":"tool","content":"x"}]}""",
        """{"messages":[{"role":"user","content":"x"}],"max_tokens":-3}""",
        """{"messages":[{"role":"user","content":"x"}],"n":2}""",
        """{"messages":[{"role":"user","content":"x"}],"stop":{}}""",
        "[".repeat(1_000_000),
        """{"messages":[{"role":"user","content":"x"}],"x":""" + "[".repeat(100_000) + "}",
      )
    for (body in bad) {
      try {
        OpenAiApi.parseChatRequest(body)
        fail("accepted <${body.take(60)}>")
      } catch (e: ApiError) {
        assertEquals(400, e.status)
      }
    }
  }

  @Test(timeout = 60_000)
  fun mutatedChatRequestsAreParsedOrAnApiError() {
    val base = """{"model":"m","messages":[{"role":"system","content":"s"},{"role":"user","content":[{"type":"text","text":"hi"}]}],"stream":true,"temperature":0.5,"stop":["a","b"],"max_tokens":16}"""
    var refused = 0
    for (seed in 0 until 3_000) {
      val rnd = Random(seed)
      val chars = base.toCharArray()
      repeat(1 + rnd.nextInt(4)) { chars[rnd.nextInt(chars.size)] = "{}[]\",:0-9xé".random(rnd) }
      try {
        assertNotNull(OpenAiApi.parseChatRequest(String(chars)))
      } catch (e: ApiError) {
        refused++
      }
    }
    assertTrue("only $refused refused", refused > 300)
  }
}
