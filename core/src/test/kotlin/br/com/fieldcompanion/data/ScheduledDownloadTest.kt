package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.fake.FakeData
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.model.DownloadEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * After a process restart the repository's in-memory queue is empty, but the scheduler still holds
 * the job (WorkManager in the app). Cancel and Delete must reach that job.
 */
class ScheduledDownloadTest {

    private class DurableScheduler(vararg jobs: Pair<Long, DownloadJobState>) : DownloadScheduler {
        val jobsFlow = MutableStateFlow<Map<Long, DownloadJobState>?>(mapOf(*jobs))
        override val activeJobs: StateFlow<Map<Long, DownloadJobState>?> = jobsFlow
        val cancelled = mutableListOf<Long>()
        override fun schedule(siteId: Long) = jobsFlow.update { it.orEmpty() + (siteId to DownloadJobState.QUEUED) }
        override suspend fun cancel(siteId: Long) {
            cancelled += siteId
            jobsFlow.update { it.orEmpty() - siteId }
        }
    }

    @Test fun `cancel reaches a job that only the scheduler knows`() = runTest {
        val scheduler = DurableScheduler(FakeData.WAREHOUSE to DownloadJobState.WAITING_FOR_WIFI)
        val r = FakeFieldRepository(InMemoryLocalStore(), appScope = appScope(), scheduler = scheduler)
        r.awaitReady()
        val events = mutableListOf<DownloadEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.downloadEvents.collect { events += it } }
        assertTrue(r.downloadsInProgress.value.isEmpty())
        assertEquals(DownloadJobState.WAITING_FOR_WIFI, r.scheduledDownloads.value?.get(FakeData.WAREHOUSE))

        r.cancelDownload(FakeData.WAREHOUSE)
        advanceUntilIdle()

        assertEquals(listOf(FakeData.WAREHOUSE), scheduler.cancelled)
        assertEquals(listOf<DownloadEvent>(DownloadEvent.Cancelled(FakeData.WAREHOUSE)), events)
        assertTrue(r.scheduledDownloads.value.orEmpty().isEmpty())
    }

    @Test fun `delete cancels the pending job first and keeps the work list`() = runTest {
        val store = InMemoryLocalStore()
        val scheduler = DurableScheduler(FakeData.HQ to DownloadJobState.QUEUED)
        val r = FakeFieldRepository(store, appScope = appScope(), scheduler = scheduler)
        r.awaitReady()
        val work = store.workList()
        assertTrue(store.site(FakeData.HQ) != null)

        r.removeDownload(FakeData.HQ)
        advanceUntilIdle()

        assertEquals(listOf(FakeData.HQ), scheduler.cancelled)
        assertNull(store.site(FakeData.HQ))
        assertTrue(FakeData.HQ !in r.downloads.value)
        assertEquals(work, store.workList())
    }
}
