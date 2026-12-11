package me.azraftaohid.redirect.domain.model

import kotlin.coroutines.cancellation.CancellationException

class RedirectApiException(val status: Int, val code: String, override val message: String) : Exception(message)

class AccessSessionExpiredException(
  val status: Int,
  override val message: String =
    "Cloudflare Access intercepted the API response. Check your Zero Trust Service Token headers or reconnect.",
) : Exception(message)

/**
 * An import stopped before every item was sent: by a failure, a cancellation, or the end of the session.
 * [partial] covers the first [processedCount] items, all confirmed by the server. [uncertainChunk] holds the item
 * indices that were in flight: the server may or may not have applied them, so a retry re-sends them with the same
 * slugs (idempotent, §6.2).
 */
class ImportInterruptedException(
  override val message: String,
  val partial: ImportLinksResponse,
  val processedCount: Int,
  val uncertainChunk: IntRange,
  cause: Throwable? = null,
) : Exception(message, cause) {
  val isCancelled: Boolean
    get() = cause is CancellationException
}
