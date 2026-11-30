package br.com.fieldcompanion.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What the offline notices show next to their "Try to reconnect" button. */
enum class ConnectionCheck {
    /** Nothing running: the button is shown. */
    IDLE,

    /** A check is running: a progress indicator replaces the button, taps are ignored. */
    CHECKING,

    /** The last check failed: "Still can't reach NetBox" for [ConnectionRetry.failedShownMillis]. */
    FAILED,
}

/**
 * One reachability check when the technician taps "Try to reconnect" (never on its own: no new
 * polling). [check] asks NetBox once (a light GET such as `status/`, with the session's client,
 * pin and token) and returns whether it answered; it publishes the result to the session's online
 * state itself, so screens reload as when the network comes back. After [timeoutMillis] the button
 * shows the failure, but the check is not cancelled: if it succeeds later it still publishes, and
 * the offline notices go away by themselves. Taps while a check runs, or within [minIntervalMillis] of
 * the last one, are ignored.
 */
class ConnectionRetry(
    private val scope: CoroutineScope,
    private val check: suspend () -> Boolean,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    val failedShownMillis: Long = DEFAULT_FAILED_SHOWN_MILLIS,
    /** After a check ends, taps within this time send nothing (the last answer stays on screen). */
    private val minIntervalMillis: Long = DEFAULT_MIN_INTERVAL_MILLIS,
    /** Monotonic milliseconds; tests pass the virtual clock. */
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val _state = MutableStateFlow(ConnectionCheck.IDLE)
    val state: StateFlow<ConnectionCheck> = _state.asStateFlow()

    /** The last attempt, including the wait that clears its failure message. */
    private var attempt: Job? = null
    private var finishedAt: Long? = null

    /** Starts a check unless one is running or the last one just ended. False when ignored. */
    @Synchronized
    fun retry(): Boolean {
        if (_state.value == ConnectionCheck.CHECKING) return false
        val last = finishedAt
        if (last != null && now() - last < minIntervalMillis) return false
        // A new attempt owns the message: the previous one's timer must not clear it early.
        attempt?.cancel()
        _state.value = ConnectionCheck.CHECKING
        attempt = scope.launch {
            val reached = try {
                withTimeoutOrNull(timeoutMillis) { check() } == true
            } catch (e: CancellationException) {
                finish(ConnectionCheck.IDLE)
                throw e
            } catch (_: Exception) {
                false
            }
            if (reached) {
                finish(ConnectionCheck.IDLE)
            } else {
                finish(ConnectionCheck.FAILED)
                delay(failedShownMillis)
                _state.compareAndSet(ConnectionCheck.FAILED, ConnectionCheck.IDLE)
            }
        }
        return true
    }

    @Synchronized
    private fun finish(state: ConnectionCheck) {
        finishedAt = now()
        _state.value = state
    }

    companion object {
        /**
         * How long the button waits before saying "Still can't reach NetBox". The check itself
         * goes on with the HTTP client's timeouts and publishes a late success on its own.
         */
        const val DEFAULT_TIMEOUT_MILLIS = 5_000L
        const val DEFAULT_FAILED_SHOWN_MILLIS = 4_000L
        const val DEFAULT_MIN_INTERVAL_MILLIS = 2_000L
    }
}
