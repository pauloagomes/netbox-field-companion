package br.com.fieldcompanion.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates the reachability checks of one session: the automatic probes (network changes, the
 * foreground timer) and the manual "Try to reconnect". Every probe is numbered and remembers the
 * network ([N]) it started on; only the most recent one that started on the network still active
 * publishes [reachable]. A late result from the previous Wi-Fi, or one that arrives after the
 * network was lost, is dropped, so it can't put the app back offline (or online) by mistake.
 *
 * The probe task owns its publication and its cleanup, and runs with the HTTP client's own
 * timeouts (no shorter deadline: a healthy NetBox that answers `status/` in a few seconds must
 * still bring the app online). Whoever started or joined it may stop waiting earlier (the
 * "Try to reconnect" button waits 5 s); the task still finishes and publishes, so a late success
 * turns the app online by itself. A network change cancels the running request (OkHttp's call is
 * cancelled with its coroutine), so alternating networks don't pile up calls. A check made while a
 * probe is running joins it; one whose probe was cancelled by a network change waits for the new
 * network's probe instead of reporting a failure.
 */
class ReachabilityProbes<N : Any>(
    private val scope: CoroutineScope,
    private val probe: suspend () -> Boolean,
) {
    private val _reachable = MutableStateFlow(false)
    val reachable: StateFlow<Boolean> = _reachable.asStateFlow()

    private var network: N? = null
    private var latest = 0L
    private var running: Deferred<Boolean>? = null

    /** The default network changed (null: none). The running probe is cancelled; older results are dropped. */
    @Synchronized
    fun networkChanged(current: N?) {
        network = current
        latest++
        running?.cancel()
        running = null
        if (current == null) _reachable.value = false
    }

    /**
     * Checks now, or joins the probe already running on the current network, and returns the
     * published state once it is done. A probe cancelled by a network change is not a failure: the
     * check goes on with the new network (without a network the answer is "not reachable").
     */
    suspend fun check(): Boolean {
        while (true) {
            val task = synchronized(this) {
                if (network == null) return _reachable.value
                running?.takeIf { it.isActive } ?: start()
            }
            try {
                task.await()
                return _reachable.value
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive() // the caller itself was cancelled: stop
                // Otherwise the probe was invalidated by a network change: check the new network.
            }
        }
    }

    /** Called under the lock. The task publishes and clears itself; no caller has to wait for it. */
    private fun start(): Deferred<Boolean> {
        val id = ++latest
        val on = network!!
        lateinit var task: Deferred<Boolean>
        task = scope.async(start = CoroutineStart.LAZY) {
            val result = try {
                probe()
            } catch (e: CancellationException) {
                throw e // a network change: never turned into an answer
            } catch (_: Exception) {
                false
            }
            synchronized(this@ReachabilityProbes) {
                if (id == latest && on == network) _reachable.value = result
                if (running === task) running = null
            }
            result
        }
        running = task
        task.start()
        return task
    }
}
