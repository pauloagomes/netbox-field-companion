package br.com.fieldcompanion.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Try to reconnect": one check per tap, ignored while one runs, failure shown for a while. */
class ConnectionRetryTest {

    @Test fun aSuccessfulCheckGoesBackToIdle() = runTest {
        var checks = 0
        val retry = ConnectionRetry(appScope(), now = { currentTime }, check = { checks++; true })
        assertTrue(retry.retry())
        runCurrent()
        assertEquals(ConnectionCheck.IDLE, retry.state.value)
        assertEquals(1, checks)
    }

    @Test fun aFailedCheckIsShownForAWhileThenTheButtonComesBack() = runTest {
        val retry = ConnectionRetry(appScope(), now = { currentTime }, check = { false }, failedShownMillis = 4_000)
        retry.retry()
        runCurrent()
        assertEquals(ConnectionCheck.FAILED, retry.state.value)
        advanceTimeBy(3_999)
        assertEquals(ConnectionCheck.FAILED, retry.state.value)
        advanceTimeBy(2)
        assertEquals(ConnectionCheck.IDLE, retry.state.value)
        // An error thrown by the check is a failure too, not a crash.
        val throwing = ConnectionRetry(appScope(), now = { currentTime }, check = { throw java.io.IOException("offline") })
        throwing.retry()
        runCurrent()
        assertEquals(ConnectionCheck.FAILED, throwing.state.value)
    }

    @Test fun tapsWhileCheckingAreIgnored() = runTest {
        val answer = CompletableDeferred<Boolean>()
        var checks = 0
        val retry = ConnectionRetry(appScope(), now = { currentTime }, check = { checks++; answer.await() })
        assertTrue(retry.retry())
        runCurrent()
        assertEquals(ConnectionCheck.CHECKING, retry.state.value)
        assertFalse(retry.retry())
        assertFalse(retry.retry())
        answer.complete(true)
        advanceUntilIdle()
        assertEquals(1, checks)
        assertEquals(ConnectionCheck.IDLE, retry.state.value)
    }

    @Test fun tapsRightAfterACheckSendNothingForTwoSeconds() = runTest {
        var checks = 0
        val retry = ConnectionRetry(appScope(), now = { currentTime }, check = { checks++; false }, minIntervalMillis = 2_000)
        retry.retry()
        runCurrent()
        assertEquals(ConnectionCheck.FAILED, retry.state.value)
        advanceTimeBy(1_999)
        assertFalse(retry.retry())                               // no request inside the interval
        assertEquals(1, checks)
        assertEquals(ConnectionCheck.FAILED, retry.state.value)  // the last answer stays on screen
        advanceTimeBy(2)
        assertTrue(retry.retry())
        runCurrent()
        assertEquals(2, checks)
    }

    @Test fun aNewFailureKeepsItsMessageForTheFullTime() = runTest {
        val retry = ConnectionRetry(appScope(), now = { currentTime }, check = { false }, failedShownMillis = 4_000, minIntervalMillis = 2_000)
        retry.retry()
        runCurrent()
        advanceTimeBy(2_500)          // first failure shown for 2.5 s, then a second tap fails at once
        assertTrue(retry.retry())
        runCurrent()
        assertEquals(ConnectionCheck.FAILED, retry.state.value)
        advanceTimeBy(1_600)          // the first timer would end here (4 s after the first failure)
        assertEquals(ConnectionCheck.FAILED, retry.state.value)
        advanceTimeBy(2_401)          // 4 s after the second failure
        assertEquals(ConnectionCheck.IDLE, retry.state.value)
    }

    @Test fun aCheckThatHangsTimesOutAsAFailure() = runTest {
        val retry = ConnectionRetry(appScope(), now = { currentTime }, check = { awaitCancellation() }, timeoutMillis = 5_000)
        retry.retry()
        advanceTimeBy(4_999)
        assertEquals(ConnectionCheck.CHECKING, retry.state.value)
        advanceTimeBy(2)
        assertEquals(ConnectionCheck.FAILED, retry.state.value)
    }
}
