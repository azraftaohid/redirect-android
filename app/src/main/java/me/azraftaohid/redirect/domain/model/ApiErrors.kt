package me.azraftaohid.redirect.domain.model

class RedirectApiException(val status: Int, val code: String, override val message: String) : Exception(message)

class AccessSessionExpiredException(
  val status: Int,
  override val message: String =
    "Cloudflare Access intercepted the API response. Check your Zero Trust Service Token headers or reconnect.",
) : Exception(message)

class ImportChunkException(
  override val message: String,
  val partialResponse: ImportLinksResponse,
  val processedCount: Int = partialResponse.summary.total,
  val isCancelled: Boolean = false,
  val causeException: Throwable? = null,
) : Exception(message, causeException)
