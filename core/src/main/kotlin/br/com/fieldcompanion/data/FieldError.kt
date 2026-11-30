package br.com.fieldcompanion.data

import kotlinx.coroutines.CancellationException

/**
 * Why a repository call failed. Implementations throw these (or the UI maps other exceptions with
 * [from]), so each screen can show a specific message instead of a raw exception text.
 */
sealed class FieldError(message: String) : Exception(message) {
    /** NetBox can't be reached (no network, DNS, timeout). */
    data object Offline : FieldError("NetBox is unreachable")

    /** HTTP 401/403: the token is missing, expired or lacks read permission. */
    data object Unauthorized : FieldError("NetBox rejected the token")

    /** HTTP 404: the object no longer exists in NetBox. */
    data object NotFound : FieldError("Not found in NetBox")

    /** HTTP 5xx or a response the app can't read. [statusCode] is null when there was no HTTP status. */
    data class Server(val statusCode: Int? = null) : FieldError("NetBox error${statusCode?.let { " $it" } ?: ""}")

    companion object {
        /** Maps any failure to a [FieldError]. Network I/O problems count as [Offline]. */
        fun from(t: Throwable): FieldError = when (t) {
            is FieldError -> t
            is java.io.IOException -> Offline
            else -> Server()
        }
    }
}

/**
 * Runs [block] and wraps its outcome. Failures become [FieldError] (see [FieldError.from]).
 * Cancellation is **not** a failure: a [CancellationException] is rethrown so the caller's
 * coroutine stops (for example when the user leaves the screen).
 */
suspend fun <T> fieldResult(block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(FieldError.from(e))
    }
