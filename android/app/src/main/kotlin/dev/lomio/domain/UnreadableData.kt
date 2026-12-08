package dev.lomio.domain

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Logger
import kotlinx.serialization.SerializationException

/**
 * Stored data that could not be read and was left out: each time is logged and counted, so a file
 * that is gone from a chat has a reason on record. Only what was being read and the kind of error
 * are taken, never the data or an error message, which can quote it.
 */
object UnreadableData {
  /** On Android, java.util.logging ends up in logcat. */
  val log: Logger = Logger.getLogger("UnreadableData")

  private val failures = AtomicInteger()

  /** Failed reads since the process started. */
  val count: Int
    get() = failures.get()

  /** The type of [e] by a name that survives code shrinking for the usual ones. */
  fun typeOf(e: Throwable): String =
    when (e) {
      is SerializationException -> "SerializationException"
      is IOException -> "IOException"
      else -> e.javaClass.simpleName
    }

  fun record(what: String, errorType: String) {
    val n = failures.incrementAndGet()
    log.warning("$what could not be read: $errorType (failure $n)")
  }
}
