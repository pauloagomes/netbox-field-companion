package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.fake.FakeData
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.DownloadEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** startDownload runs in the repository's scope and reports through downloadEvents. */
class SiteDownloadTest {

    private fun TestScope.collectEvents(r: FieldRepository): List<DownloadEvent> {
        val events = mutableListOf<DownloadEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.downloadEvents.collect { events += it } }
        return events
    }

    @Test fun `download continues after the caller is cancelled`() = runTest {
        val r = FakeFieldRepository(appScope = appScope())
        r.awaitReady()
        val events = collectEvents(r)
        // Like the Download button on a screen that is then closed.
        val screen = CoroutineScope(coroutineContext + kotlinx.coroutines.Job())
        val caller = screen.launch { r.startDownload(FakeData.WAREHOUSE); awaitCancellation() }
        runCurrent()
        assertTrue(FakeData.WAREHOUSE in r.downloadsInProgress.value)
        caller.cancel()
        advanceUntilIdle()
        assertTrue(FakeData.WAREHOUSE in r.downloads.value)
        assertTrue(FakeData.WAREHOUSE !in r.downloadsInProgress.value)
        assertEquals(DownloadEvent.Completed::class, events.single().let { it::class })
        assertEquals(FakeData.WAREHOUSE, events.single().siteId)
    }

    @Test fun `failure keeps the previous copy and reports it`() = runTest {
        val r = FakeFieldRepository(appScope = appScope())
        r.awaitReady()
        val events = collectEvents(r)
        val before = r.downloads.value.getValue(FakeData.BRANCH)
        r.simulateOffline(true)
        r.startDownload(FakeData.BRANCH)
        advanceUntilIdle()
        assertEquals(before, r.downloads.value[FakeData.BRANCH])
        assertTrue(events.single() is DownloadEvent.Failed)
        assertEquals(FakeData.BRANCH, events.single().siteId)
    }

    @Test fun `going offline mid-download does not replace the copy`() = runTest {
        val r = FakeFieldRepository(appScope = appScope())
        r.awaitReady()
        val events = collectEvents(r)
        val before = r.downloads.value.getValue(FakeData.HQ)
        r.startDownload(FakeData.HQ)
        runCurrent()
        r.simulateOffline(true)
        advanceUntilIdle()
        assertEquals(before, r.downloads.value[FakeData.HQ])
        assertTrue(events.single() is DownloadEvent.Failed)
    }

    @Test fun `a second start while in progress is ignored`() = runTest {
        val r = FakeFieldRepository(appScope = appScope())
        r.awaitReady()
        val events = collectEvents(r)
        r.startDownload(FakeData.WAREHOUSE)
        r.startDownload(FakeData.WAREHOUSE)
        advanceUntilIdle()
        assertEquals(1, events.size)
    }

    @Test fun `successful refresh moves the sync time forward`() = runTest {
        val r = FakeFieldRepository(appScope = appScope())
        r.awaitReady()
        val events = collectEvents(r)
        val before = r.downloads.value.getValue(FakeData.BRANCH).syncedAtMillis
        r.startDownload(FakeData.BRANCH)
        advanceUntilIdle()
        val done = events.single() as DownloadEvent.Completed
        assertTrue(done.syncedAtMillis > before)
        assertEquals(done.syncedAtMillis, r.downloads.value.getValue(FakeData.BRANCH).syncedAtMillis)
    }
}

/**
 * Stand-in for the app-wide scope: runs on the test scheduler but is not a child of the test, like
 * the real application scope is not a child of any screen.
 */
internal fun TestScope.appScope(): CoroutineScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
