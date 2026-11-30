package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.fake.FakeData
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.model.DownloadEvent
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * With a DownloadScheduler (WorkManager in the app), startDownload only hands the site over; the
 * background job later calls runDownload. Contract startDownload/downloadEvents is unchanged.
 */
class DownloadSchedulerTest {

    @Test fun `startDownload hands the site to the scheduler once`() = runTest {
        val scheduled = mutableListOf<Long>()
        val r = FakeFieldRepository(InMemoryLocalStore(), appScope = appScope(), scheduler = { scheduled += it })
        r.awaitReady()
        r.startDownload(FakeData.WAREHOUSE)
        r.startDownload(FakeData.WAREHOUSE) // already pending: ignored
        advanceUntilIdle()
        assertEquals(listOf(FakeData.WAREHOUSE), scheduled)
        assertTrue(FakeData.WAREHOUSE in r.downloadsInProgress.value) // until the job runs
    }

    @Test fun `refresh all sends the saved sites as one batch`() = runTest {
        val batches = mutableListOf<List<Long>>()
        val scheduler = object : DownloadScheduler {
            override fun schedule(siteId: Long) = error("Refresh all must not schedule each site separately")
            override fun scheduleAll(siteIds: List<Long>) {
                batches += siteIds
            }
        }
        val r = FakeFieldRepository(InMemoryLocalStore(), appScope = appScope(), scheduler = scheduler)
        r.awaitReady()
        r.refreshAll()
        assertEquals(listOf(r.downloads.value.keys.sorted()), batches)
    }

    @Test fun `the background job runs the download and reports it`() = runTest {
        val store = InMemoryLocalStore()
        val r = FakeFieldRepository(store, appScope = appScope(), scheduler = { })
        r.awaitReady()
        val events = mutableListOf<DownloadEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.downloadEvents.collect { events += it } }
        r.startDownload(FakeData.WAREHOUSE)
        val job = launch { r.runDownload(FakeData.WAREHOUSE) } // what SiteDownloadWorker does
        advanceUntilIdle()
        job.join()
        assertEquals(FakeData.WAREHOUSE, (events.single() as DownloadEvent.Completed).siteId)
        assertTrue(store.site(FakeData.WAREHOUSE) != null)
        assertTrue(r.downloadsInProgress.value.isEmpty())
    }

    @Test fun `a job started in a new process shows progress too`() = runTest {
        val r = FakeFieldRepository(InMemoryLocalStore(), appScope = appScope(), scheduler = { })
        r.awaitReady()
        val job = launch { r.runDownload(FakeData.WAREHOUSE) } // no startDownload in this process
        runCurrent()
        assertTrue(FakeData.WAREHOUSE in r.downloadsInProgress.value)
        advanceUntilIdle()
        job.join()
        assertTrue(r.downloadsInProgress.value.isEmpty())
        assertTrue(FakeData.WAREHOUSE in r.downloads.value)
    }

    @Test fun `onStarted runs only once the job holds the download lock`() = runTest {
        val r = FakeFieldRepository(InMemoryLocalStore(), appScope = appScope(), scheduler = { })
        r.awaitReady()
        val started = mutableListOf<Long>()
        var firstSavedWhenSecondStarted = false
        val first = launch { r.runDownload(FakeData.WAREHOUSE) { started += FakeData.WAREHOUSE } }
        runCurrent()
        val second = launch {
            r.runDownload(FakeData.BRANCH) {
                started += FakeData.BRANCH
                firstSavedWhenSecondStarted = FakeData.WAREHOUSE in r.downloads.value
            }
        }
        runCurrent()
        assertEquals(listOf(FakeData.WAREHOUSE), started) // the second waits behind the lock
        advanceUntilIdle()
        first.join()
        second.join()
        assertEquals(listOf(FakeData.WAREHOUSE, FakeData.BRANCH), started)
        assertTrue(firstSavedWhenSecondStarted)
    }

    @Test fun `an unknown site fails without touching the store`() = runTest {
        val store = InMemoryLocalStore()
        val r = FakeFieldRepository(store, appScope = appScope(), scheduler = { })
        r.awaitReady()
        val events = mutableListOf<DownloadEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.downloadEvents.collect { events += it } }
        val before = store.downloads()
        val job = launch { r.runDownload(999L) }
        advanceUntilIdle()
        job.join()
        assertEquals(FieldError.NotFound, (events.single() as DownloadEvent.Failed).error)
        assertEquals(before, store.downloads())
    }
}
