package dev.lomio.data

import android.content.res.Resources
import dev.lomio.R
import dev.lomio.data.download.HttpStatusException
import dev.lomio.data.download.ResumeRefusedException
import dev.lomio.data.download.StreamEndedException
import dev.lomio.data.hf.HfApiException
import dev.lomio.data.hf.HfCommitIdException
import dev.lomio.data.hf.HfLimits
import dev.lomio.data.hf.HfListingLimitException
import dev.lomio.data.hf.HfReplyTooDeepException
import dev.lomio.data.hf.HfReplyTooLargeException
import dev.lomio.data.hf.HfRepoIdException
import dev.lomio.data.hf.HubStatusException
import dev.lomio.ui.components.Format
import java.io.EOFException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * A network or Hugging Face failure in the app's language, without a final period. Null for anything
 * else (a full disk, say): the caller then keeps the error's own text rather than blame the network.
 */
fun Throwable.networkMessage(resources: Resources): String? =
  when (this) {
    is HttpStatusException -> resources.getString(R.string.net_http, code)
    is HubStatusException -> resources.getString(R.string.net_http, code)
    // The shortfall, not the size received: two close sizes would round to the same text.
    is StreamEndedException -> resources.getString(R.string.net_stream_ended, Format.bytes(expected - done), Format.bytes(expected))
    is ResumeRefusedException -> resources.getString(R.string.net_resume_refused)
    is HfListingLimitException ->
      resources.getString(R.string.net_too_many_files, repo, HfLimits.MAX_FILES, HfLimits.MAX_TREE_ENTRIES)
    is HfRepoIdException -> resources.getString(R.string.net_bad_repo_id, repo)
    is HfReplyTooDeepException -> resources.getString(R.string.net_reply_too_deep)
    is HfReplyTooLargeException -> resources.getString(R.string.net_reply_too_large)
    is HfCommitIdException -> resources.getString(R.string.net_bad_commit)
    is HfApiException -> resources.getString(R.string.net_bad_reply)
    is UnknownHostException, is ConnectException, is NoRouteToHostException -> resources.getString(R.string.net_no_connection)
    is SocketTimeoutException -> resources.getString(R.string.net_timeout)
    // OkHttp's whole-call timeout; any other interrupted I/O is not a timeout.
    is InterruptedIOException -> if (message == "timeout") resources.getString(R.string.net_timeout) else null
    is SSLHandshakeException, is SSLPeerUnverifiedException -> resources.getString(R.string.net_insecure)
    // Any other TLS error happens on an open connection, like a reset.
    is SSLException, is SocketException, is EOFException, is ProtocolException -> resources.getString(R.string.net_lost)
    else ->
      // OkHttp wraps an early end of stream, and an HTTP/2 reset is a class of its own (matched by
      // its message: release builds rename classes).
      if (cause is EOFException || message?.startsWith("stream was reset") == true) resources.getString(R.string.net_lost) else null
  }
