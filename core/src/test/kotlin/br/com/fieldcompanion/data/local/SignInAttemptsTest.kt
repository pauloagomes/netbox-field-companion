package br.com.fieldcompanion.data.local

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignInAttemptsTest {
    private class Refused : Exception()

    @Test fun aRecreatedScreenCannotSendASecondProvisioningNorSkipTheWait() = runTest {
        var clock = 0L
        val cooldown = SignInCooldown(baseMillis = 2_000)
        val session = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val attempts = SignInAttempts<String>(session, cooldown, { clock }) { it is Refused }
        var provisions = 0
        val reply = CompletableDeferred<String>()

        // First screen starts the sign-in, then it is destroyed (rotation, back) while the POST runs.
        val firstScreen = CoroutineScope(Job())
        assertTrue(attempts.start { provisions++; reply.await() })
        runCurrent()
        firstScreen.cancel()
        // The recreated screen taps again: nothing is sent while the first attempt runs.
        assertFalse(attempts.start { provisions++; "second" })
        assertEquals(SignInAttempts.State.Running, attempts.state.value)
        reply.completeExceptionally(Refused())
        runCurrent()
        assertEquals(1, provisions)

        // The outcome waits for the new screen, and the wait after the refusal holds for it too.
        val finished = attempts.state.value as SignInAttempts.State.Finished
        assertTrue(finished.outcome.exceptionOrNull() is Refused)
        attempts.consume(finished)
        assertEquals(SignInAttempts.State.Idle, attempts.state.value)
        assertEquals(2_000L, attempts.remainingWait())
        assertFalse(attempts.start { provisions++; "too soon" })
        clock = 2_000
        assertTrue(attempts.start { provisions++; "ok" })
        runCurrent()
        assertEquals(2, provisions)
        assertEquals("ok", (attempts.state.value as SignInAttempts.State.Finished).outcome.getOrNull())
        assertEquals(0L, attempts.remainingWait()) // a success resets the wait
        session.cancel()
    }

    @Test fun otherFailuresDoNotStartTheWait() = runTest {
        val session = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val attempts = SignInAttempts<String>(session, SignInCooldown(), { 0L }) { it is Refused }
        assertTrue(attempts.start { throw java.io.IOException("offline") })
        runCurrent()
        assertEquals(0L, attempts.remainingWait())
        session.cancel()
    }
}
