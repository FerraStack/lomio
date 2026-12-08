package dev.lomio.domain

import java.util.concurrent.atomic.AtomicLong

/**
 * Guard for "only the newest request may write its answer".
 *
 * [start] hands out a token and invalidates every earlier one; [cancel] invalidates all of them
 * without starting a new request (the user left the surface). A coroutine checks [isCurrent] with
 * its own token after each suspension, right before it writes into shared state.
 */
class LatestRequest {
  private val latest = AtomicLong(0)

  fun start(): Long = latest.incrementAndGet()

  fun cancel() {
    latest.incrementAndGet()
  }

  fun isCurrent(token: Long): Boolean = latest.get() == token
}
