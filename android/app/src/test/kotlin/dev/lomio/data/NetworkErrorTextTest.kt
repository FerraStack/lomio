package dev.lomio.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.lomio.data.download.HttpStatusException
import dev.lomio.data.download.ResumableDownloader
import dev.lomio.data.download.ResumeRefusedException
import dev.lomio.data.download.StreamEndedException
import dev.lomio.data.hf.HfApiException
import dev.lomio.data.hf.HfClient
import dev.lomio.data.hf.HfCommitIdException
import dev.lomio.data.hf.HfLimits
import dev.lomio.data.hf.HfListingLimitException
import dev.lomio.data.hf.HfReplyTooDeepException
import dev.lomio.data.hf.HfReplyTooLargeException
import dev.lomio.data.hf.TokenCheck
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Network and Hub failures are worded in each language the app ships; anything else is left alone. */
@RunWith(AndroidJUnit4::class)
class NetworkErrorTextTest {
  @get:Rule val tmp = TemporaryFolder()

  private val resources get() = ApplicationProvider.getApplicationContext<Context>().resources
  private val server = MockWebServer()

  @Before fun setUp() = server.start()

  @After fun tearDown() = server.close()

  private val failures: List<Throwable> =
    listOf(
      HttpStatusException(503),
      StreamEndedException(done = 1_000_000, expected = 3_000_000),
      ResumeRefusedException(),
      HfListingLimitException("o/r"),
      HfApiException("Hugging Face sent a search reply Lomio can't read"),
      UnknownHostException("Unable to resolve host"),
      ConnectException("Failed to connect"),
      SocketTimeoutException("timeout"),
      InterruptedIOException("timeout"),
      SSLHandshakeException("Chain validation failed"),
      SSLException("Read error"),
      SocketException("Connection reset"),
      ProtocolException("unexpected end of stream"),
      IOException("unexpected end of stream on host", EOFException()),
      IOException("stream was reset: CANCEL"),
      HfReplyTooDeepException("revision"),
      HfReplyTooLargeException(),
      HfCommitIdException(),
    )

  private fun texts() = failures.map { checkNotNull(it.networkMessage(resources)) { "no text for $it" } }

  @Test
  fun english() {
    val t = texts()
    assertEquals("The server answered with HTTP 503", t[0])
    assertEquals("The connection closed 2 MB short of 3 MB", t[1])
    assertEquals("Couldn't connect to the server", t[5])
    assertEquals("The server took too long to answer", t[7])
    assertEquals("The server took too long to answer", t[8])
    assertEquals("Couldn't make a secure connection", t[9])
    assertEquals("The connection was lost", t[10])
    assertEquals("o/r lists more than 2000 GGUF files (or 100000 entries): too many to show", t[3])
    assertEquals("Hugging Face sent a reply Lomio can't read", t[4])
  }

  private fun assertTranslated(language: String) {
    assertEquals(language, resources.configuration.locales[0].language)
    val cyrillic = Regex("[а-яіїєґ]", RegexOption.IGNORE_CASE)
    texts().forEach { assertTrue(it, cyrillic.containsMatchIn(it)) }
  }

  @Test @Config(qualifiers = "ru") fun russian() = assertTranslated("ru")

  @Test @Config(qualifiers = "uk") fun ukrainian() = assertTranslated("uk")

  @Test
  fun aFailureThatIsNotTheNetworksKeepsItsOwnText() {
    assertNull(IOException("write failed: ENOSPC (No space left on device)").networkMessage(resources))
    assertNull(InterruptedIOException("interrupted").networkMessage(resources))
    assertNull(IllegalStateException("boom").networkMessage(resources))
  }

  // --- what the client and the downloader really throw ---

  @Test @Config(qualifiers = "uk")
  fun aHubErrorFromTheClientIsTranslated() = runTest {
    val client = HfClient(OkHttpClient(), server.url("/").toString().removeSuffix("/"))
    server.enqueue(MockResponse.Builder().code(503).build())
    try {
      client.search("q")
      fail("no error")
    } catch (e: IOException) {
      assertEquals("Сервер відповів кодом HTTP 503", e.networkMessage(resources))
    }
    server.enqueue(MockResponse.Builder().body("not json").build())
    try {
      client.search("q")
      fail("no error")
    } catch (e: IOException) {
      assertEquals("Hugging Face надіслав відповідь, яку Lomio не може прочитати", e.networkMessage(resources))
    }
    try {
      client.commitSha("not a repo")
      fail("no error")
    } catch (e: IOException) {
      assertEquals("Це не ідентифікатор репозиторію Hugging Face: not a repo", e.networkMessage(resources))
    }
    server.enqueue(MockResponse.Builder().code(503).build())
    val check = client.checkToken("t") as TokenCheck.Unreachable
    assertEquals("Сервер відповів кодом HTTP 503", check.cause.networkMessage(resources))
  }

  @Test
  fun aRefusedReplyFromTheClientSaysWhy() = runTest {
    val client = HfClient(OkHttpClient(), server.url("/").toString().removeSuffix("/"))
    suspend fun refusal(body: String): String? {
      server.enqueue(MockResponse.Builder().body(body).build())
      try {
        client.commitSha("o/r")
      } catch (e: IOException) {
        return e.networkMessage(resources)
      }
      throw AssertionError("no error")
    }
    assertEquals("Hugging Face sent a reply that is nested too deeply", refusal("[".repeat(1_000)))
    assertEquals("Hugging Face sent a reply that is too large", refusal(" ".repeat(HfLimits.MAX_BODY_BYTES.toInt() + 1)))
    assertEquals("Hugging Face sent an invalid commit id", refusal("""{"sha":"../x"}"""))
    assertEquals("Hugging Face sent a reply Lomio can't read", refusal("not json"))
  }

  @Test
  fun aShortStreamFromTheDownloaderSaysHowMuchIsMissing() = runTest {
    server.enqueue(MockResponse.Builder().body(Buffer().write(ByteArray(1_000))).build())
    val downloader = ResumableDownloader(OkHttpClient(), maxRetries = 0, retryDelayMs = 0)
    try {
      downloader.download(server.url("/f").toString(), File(tmp.root, "f"), expectedSize = 3_000)
      fail("no error")
    } catch (e: StreamEndedException) {
      assertEquals("The connection closed 2 KB short of 3 KB", e.networkMessage(resources))
    }
  }
}
