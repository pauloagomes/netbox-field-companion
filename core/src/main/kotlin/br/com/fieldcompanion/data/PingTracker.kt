package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.model.PingOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the screen shows for one IP. In memory only: never saved, never in the offline copy. */
sealed interface PingState {
    data object Running : PingState
    data class Shown(val outcome: PingOutcome, val receivedAtMillis: Long) : PingState
}

/**
 * The pings of one device's screen, keyed by IP id. It lives as long as that screen and that
 * device, not as long as one load of the detail: a reload (e.g. a site download finishing) keeps
 * the running pings and their results. A tap while that IP is running does nothing, so the server
 * never gets a duplicate. [cancelAll] is for leaving the screen or switching device.
 */
class PingTracker(
    private val scope: CoroutineScope,
    private val send: suspend (Long) -> PingOutcome,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _states = MutableStateFlow<Map<Long, PingState>>(emptyMap())
    val states: StateFlow<Map<Long, PingState>> = _states.asStateFlow()
    private val jobs = mutableMapOf<Long, Job>()

    /** Starts one ping for [ipAddressId], unless one is already running for it. */
    @Synchronized
    fun ping(ipAddressId: Long) {
        if (jobs[ipAddressId]?.isActive == true) return
        _states.update { it + (ipAddressId to PingState.Running) }
        jobs[ipAddressId] = scope.launch {
            val outcome = try {
                send(ipAddressId)
            } catch (e: CancellationException) {
                _states.update { it - ipAddressId }
                throw e
            } catch (e: Exception) {
                PingOutcome.Failed(FieldError.from(e))
            }
            _states.update { it + (ipAddressId to PingState.Shown(outcome, clock())) }
        }
    }

    @Synchronized
    fun cancelAll() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        _states.value = emptyMap()
    }
}
