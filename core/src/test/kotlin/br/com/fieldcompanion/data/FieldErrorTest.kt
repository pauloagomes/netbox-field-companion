package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.fake.FakeData
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.PortKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Typed errors and cancellation handling used by the UI's rememberLoad. */
class FieldErrorTest {

    @Test fun `failures map to typed errors`() {
        assertSame(FieldError.Offline, FieldError.from(java.net.SocketTimeoutException()))
        assertSame(FieldError.Offline, FieldError.from(java.net.UnknownHostException()))
        assertSame(FieldError.Unauthorized, FieldError.from(FieldError.Unauthorized))
        assertSame(FieldError.NotFound, FieldError.from(FieldError.NotFound))
        assertEquals(FieldError.Server(503), FieldError.from(FieldError.Server(503)))
        assertEquals(FieldError.Server(), FieldError.from(IllegalStateException("bad JSON")))
    }

    @Test fun `fieldResult wraps success and failure`() = runTest {
        assertEquals(42, fieldResult { 42 }.getOrThrow())
        val failed = fieldResult<Int> { throw FieldError.Unauthorized }
        assertSame(FieldError.Unauthorized, failed.exceptionOrNull())
        assertSame(FieldError.Offline, fieldResult<Int> { throw java.io.IOException("reset") }.exceptionOrNull())
    }

    @Test fun `fieldResult rethrows cancellation instead of reporting it`() = runTest {
        try {
            fieldResult<Int> { throw CancellationException("left the screen") }
            fail("cancellation must not become a result")
        } catch (e: CancellationException) {
            assertEquals("left the screen", e.message)
        }
    }

    @Test fun `a cancelled load stops and produces no error`() = runTest {
        val gate = CompletableDeferred<Int>()
        var outcome: Result<Int>? = null
        val job = launch { outcome = fieldResult { gate.await() } }
        runCurrent()
        job.cancel()
        advanceUntilIdle()
        assertTrue(job.isCancelled)
        assertEquals(null, outcome)
    }

    @Test fun `trace while offline throws Offline`() = runTest {
        val r = FakeFieldRepository()
        r.awaitReady()
        // A device of a site that is not downloaded (HQ's full copy traces offline).
        val port = r.deviceDetail(FakeData.SWW1)!!.interfaces!!.first()
        r.simulateOffline(true)
        val result = fieldResult { r.trace(port.id, PortKind.INTERFACE) }
        assertSame(FieldError.Offline, result.exceptionOrNull())
    }

    @Test fun `failed download reports a typed error`() = runTest {
        val r = FakeFieldRepository(appScope = appScope())
        r.awaitReady()
        val events = mutableListOf<DownloadEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.downloadEvents.collect { events += it } }
        r.simulateOffline(true)
        r.startDownload(FakeData.HQ)
        advanceUntilIdle()
        val failed = events.single() as DownloadEvent.Failed
        assertSame(FieldError.Offline, failed.error)
        assertFalse(FakeData.HQ in r.downloadsInProgress.value)
    }

    @Test fun `server error keeps its status code`() {
        assertEquals(502, FieldError.Server(502).statusCode)
        assertTrue(FieldError.Server(502) != FieldError.Server(503))
    }
}
