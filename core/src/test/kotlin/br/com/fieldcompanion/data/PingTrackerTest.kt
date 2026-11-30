package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.model.PingOutcome
import br.com.fieldcompanion.data.model.PingResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PingTrackerTest {
    private val done = PingOutcome.Done(PingResult(true, 1.0, 1_000))

    @Test fun aRunningPingSurvivesReloadsAndIgnoresRepeatedTaps() = runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val tracker = PingTracker(backgroundScope, { calls++; gate.await(); done }, clock = { 5_000 })
        tracker.ping(2)
        runCurrent()
        tracker.ping(2) // tapped again while running (e.g. after the detail reloaded)
        tracker.ping(2)
        runCurrent()
        assertEquals(1, calls) // one request to the server, never a duplicate
        assertEquals(PingState.Running, tracker.states.value[2])
        gate.complete(Unit)
        runCurrent()
        assertEquals(PingState.Shown(done, 5_000), tracker.states.value[2]) // the result stays for the screen
        tracker.ping(2) // a new tap after it finished is a new attempt
        runCurrent()
        assertEquals(2, calls)
    }

    @Test fun ipsAreIndependentAndLeavingCancelsEverything() = runTest {
        val never = CompletableDeferred<PingOutcome>()
        val started = mutableListOf<Long>()
        val tracker = PingTracker(backgroundScope, { started += it; never.await() })
        tracker.ping(2)
        tracker.ping(3)
        runCurrent()
        assertEquals(listOf(2L, 3L), started)
        tracker.cancelAll() // left the screen or switched device
        runCurrent()
        assertTrue(tracker.states.value.isEmpty())
        assertTrue(!never.isCompleted)
    }

    @Test fun anUnexpectedErrorBecomesAFailedOutcome() = runTest {
        val tracker = PingTracker(backgroundScope, { throw java.io.IOException("reset") }, clock = { 1 })
        tracker.ping(2)
        runCurrent()
        assertEquals(PingState.Shown(PingOutcome.Failed(FieldError.Offline), 1), tracker.states.value[2])
    }
}
