package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.model.DownloadEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The background job ends with the download's real outcome (Change Reviewer item 5). */
class DownloadOutcomeTest {

    @Test fun onlyACompletedDownloadIsASuccessfulJob() {
        assertEquals(JobResult.SUCCESS, jobResultOf(DownloadEvent.Completed(1, 1_000)))
        for (error in listOf(FieldError.Unauthorized, FieldError.Offline, FieldError.NotFound, FieldError.Server(500))) {
            assertEquals(JobResult.FAILURE, jobResultOf(DownloadEvent.Failed(1, error))) // no retry, 401 included
        }
        assertEquals(JobResult.FAILURE, jobResultOf(null)) // job of an ended session
    }

    @Test fun runDownloadReturnsTheSameOutcomeItEmits() = runTest {
        val online = MutableStateFlow(false)
        val repo = FakeFieldRepository(InMemoryLocalStore(), backgroundScope, seedSampleData = false, connection = online)
        repo.awaitReady()
        val failed = repo.runDownload(1)
        assertTrue(failed is DownloadEvent.Failed)
        assertEquals(JobResult.FAILURE, jobResultOf(failed))
    }
}
