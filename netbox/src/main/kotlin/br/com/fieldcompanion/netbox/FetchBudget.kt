package br.com.fieldcompanion.netbox

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** What one repository operation (a screen read or a whole site download) may consume. */
data class FetchLimits(
    /** Response bytes summed over every request of the operation. */
    val maxBytes: Long,
    /** Objects (list results) summed over every page of the operation. */
    val maxItems: Int,
    val maxRequests: Int,
    /** Wall time from the first request; each request also has the client's own timeouts. */
    val maxMillis: Long,
    /**
     * Whether reads wait out HTTP 429/503 ([RetryPolicy]). Only downloads do: a screen shows the
     * error at once instead of waiting.
     */
    val retryThrottled: Boolean = false,
) {
    companion object {
        /** One screen: device detail, rack, search page, trace. */
        val READ = FetchLimits(maxBytes = 16L * 1024 * 1024, maxItems = 20_000, maxRequests = 200, maxMillis = 2 * 60_000L)
        /**
         * A whole site download (issue #4): every page of locations, racks, devices, interfaces,
         * front and rear ports, cables, IPs, plans, tiles and backgrounds. Sized for a large site
         * (about 2,000 devices × 48 ports ≈ 100,000 ports, 1,000 per page with `?fields=`): about
         * 400 MB of JSON and 1.2 million objects at most, 6,000 requests, one hour.
         */
        val DOWNLOAD = FetchLimits(maxBytes = 400L * 1024 * 1024, maxItems = 1_200_000, maxRequests = 6_000, maxMillis = 60 * 60_000L, retryThrottled = true)
    }
}

/**
 * Running totals for one operation, carried in the coroutine context so every request and page of
 * the operation counts against the same budget. Going over any limit throws [BudgetExceeded]
 * before more data is kept. It is not a [FieldError], so no step can mistake it for one missing
 * object (e.g. a plan image) and go on; the operation turns it into [FieldError.Server] at its end,
 * and a download then fails without touching the saved copy.
 */
internal class FetchBudget(private val limits: FetchLimits, private val clock: () -> Long) :
    AbstractCoroutineContextElement(Key) {

    companion object Key : CoroutineContext.Key<FetchBudget>

    val retryThrottled: Boolean get() = limits.retryThrottled

    private val startedAt = clock()
    private val startedNanos = System.nanoTime()
    private val bytes = AtomicLong()
    private val items = AtomicInteger()
    private val requests = AtomicInteger()

    /** Before each request. */
    fun beforeRequest() {
        if (requests.incrementAndGet() > limits.maxRequests) throw BudgetExceeded()
        if (remainingMillis() <= 0) throw BudgetExceeded()
    }

    /**
     * Time left for the operation, by the repository clock and by the monotonic clock (whichever has
     * run longer). The client caps each call's timeout to it, so the deadline also holds while a
     * response body is still arriving.
     */
    fun remainingMillis(): Long {
        val elapsed = maxOf(clock() - startedAt, (System.nanoTime() - startedNanos) / 1_000_000)
        return limits.maxMillis - elapsed
    }

    /** Bytes still allowed for the next response (the client stops reading beyond it). */
    fun remainingBytes(): Long = (limits.maxBytes - bytes.get()).coerceAtLeast(0)

    fun addBytes(n: Long) {
        if (bytes.addAndGet(n) > limits.maxBytes) throw BudgetExceeded()
    }

    /** Counts bytes already read without throwing (used in `finally`); [check] reports the overrun. */
    fun addConsumed(n: Long) {
        bytes.addAndGet(n)
    }

    fun check() {
        if (bytes.get() > limits.maxBytes) throw BudgetExceeded()
    }

    /** Before a page's results are decoded or kept. */
    fun addItems(n: Int) {
        if (items.addAndGet(n) > limits.maxItems) throw BudgetExceeded()
    }
}

/** An operation went over its [FetchLimits]. Reported to callers as [br.com.fieldcompanion.data.FieldError.Server]. */
internal class BudgetExceeded : RuntimeException("Operation budget exceeded")
