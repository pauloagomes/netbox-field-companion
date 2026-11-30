package br.com.fieldcompanion.data.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The password sign-in in progress, owned by the session instead of the screen. Recreating or
 * closing the screen neither cancels the request nor allows a second provisioning request, and the
 * wait after a refusal ([cooldown]) is applied here, so a new screen cannot skip it. [now] is a
 * monotonic clock; [isRefusal] tells a 401/403 from other failures.
 */
class SignInAttempts<T : Any>(
    private val scope: CoroutineScope,
    private val cooldown: SignInCooldown,
    private val now: () -> Long,
    private val isRefusal: (Throwable) -> Boolean,
) {
    sealed interface State<out T> {
        data object Idle : State<Nothing>
        data object Running : State<Nothing>
        /** Waits until a screen [consume]s it, even if no screen is open when it ends. */
        class Finished<T>(val outcome: Result<T>) : State<T>
    }

    private val current = MutableStateFlow<State<T>>(State.Idle)
    val state: StateFlow<State<T>> = current.asStateFlow()

    /** Milliseconds before another attempt may start. */
    fun remainingWait(): Long = cooldown.remaining(now())

    /** Starts [block] unless an attempt is running or the wait is not over. False when not started. */
    @Synchronized
    fun start(block: suspend () -> T): Boolean {
        if (current.value == State.Running || remainingWait() > 0) return false
        current.value = State.Running
        scope.launch {
            val outcome = try {
                Result.success(block())
            } catch (e: CancellationException) {
                current.value = State.Idle // the session itself ended
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            synchronized(this@SignInAttempts) {
                outcome.onSuccess { cooldown.reset() }
                outcome.onFailure { if (isRefusal(it)) cooldown.refused(now()) }
                current.value = State.Finished(outcome)
            }
        }
        return true
    }

    /** The screen handled [finished]; no screen sees it again. */
    fun consume(finished: State.Finished<T>) {
        current.compareAndSet(finished, State.Idle)
    }
}
