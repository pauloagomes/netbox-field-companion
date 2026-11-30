package br.com.fieldcompanion.data.local

/**
 * A short, growing wait between sign-in attempts after NetBox refused the user name or password
 * (401/403): 2 s, 4 s, 8 s… up to [maxMillis]. A successful sign-in resets it. Kept in memory only; [now] is a monotonic clock (elapsedRealtime on Android).
 */
class SignInCooldown(
    private val baseMillis: Long = 2_000,
    private val maxMillis: Long = 30_000,
) {
    private var refusals = 0
    private var until = 0L

    /** Milliseconds left before the next attempt may be sent; 0 when it may go now. */
    fun remaining(now: Long): Long = (until - now).coerceAtLeast(0)

    fun refused(now: Long) {
        refusals = (refusals + 1).coerceAtMost(11)
        val wait = (baseMillis shl (refusals - 1)).coerceAtMost(maxMillis)
        until = now + wait
    }

    fun reset() {
        refusals = 0
        until = 0
    }
}
