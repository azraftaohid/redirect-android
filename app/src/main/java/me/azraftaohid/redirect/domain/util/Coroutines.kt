package me.azraftaohid.redirect.domain.util

import kotlin.coroutines.cancellation.CancellationException

/**
 * Like [runCatching], but never swallows cancellation: a [CancellationException] is always rethrown,
 * so a cancelled coroutine stays cancelled. Errors ([Error]) are not caught either.
 */
inline fun <T> runSuspendCatching(block: () -> T): Result<T> = try {
  Result.success(block())
} catch (e: CancellationException) {
  throw e
} catch (e: Exception) {
  Result.failure(e)
}
