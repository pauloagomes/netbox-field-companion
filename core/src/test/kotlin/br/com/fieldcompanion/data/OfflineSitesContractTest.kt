package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.fake.FakeData
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.DownloadProgress
import br.com.fieldcompanion.data.model.DownloadStage
import br.com.fieldcompanion.data.model.SiteCounts
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The offline-sites contract (issue #4) on the sample repository the screens are built against. */
class OfflineSitesContractTest {

    @Test fun `the catalog lists every NetBox site with its region and saved copy`() = runTest {
        val r = FakeFieldRepository(appScope = appScope())
        r.awaitReady()
        val all = r.sitesCatalog("", null, limit = 50, offset = 0)
        assertEquals(FakeData.catalogSites.size, all.total)
        assertEquals(all.items.map { it.site.name }.sorted(), all.items.map { it.site.name })
        assertTrue(all.items.first { it.site.id == FakeData.HQ }.isDownloaded) // seeded sample copy
        assertFalse(all.items.first { it.site.name == "DC-East" }.isDownloaded)

        val firstPage = r.sitesCatalog("", null, limit = 2, offset = 0)
        assertEquals(2, firstPage.items.size)
        assertTrue(firstPage.hasMore)

        assertEquals(listOf("DC-East", "DC-West"), r.sitesCatalog("dc-", null, 50, 0).items.map { it.site.name })
        // Region North includes its sub-region North-East.
        val north = r.sitesCatalog("", regionId = 31, limit = 50, offset = 0).items.map { it.site.name }.toSet()
        assertEquals(setOf("HQ", "DC-East", "Downtown Branch", "Branch North"), north)
        assertEquals(listOf("North", "North-East", "South"), r.siteRegions().map { it.name })
    }

    @Test fun `the estimate counts what a full download reads`() = runTest {
        val r = FakeFieldRepository(appScope = appScope())
        r.awaitReady()
        val estimate = r.downloadEstimate(FakeData.HQ)
        assertTrue(estimate.counts.devices > 0 && estimate.counts.interfaces > 0 && estimate.counts.cables > 0)
        assertTrue(estimate.estimatedBytes > 0 && estimate.estimatedMillis > 0 && estimate.requests > 0)
        assertTrue(estimate.fitsInFreeSpace) // memory has no disk limit
        assertEquals(SiteCounts(), r.downloadEstimate(4).counts) // nothing documented yet
    }

    @Test fun `progress goes through the stages and leaves the map at the end`() = runTest {
        val r = FakeFieldRepository(appScope = appScope())
        r.awaitReady()
        val seen = mutableListOf<DownloadProgress>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            r.downloadProgress(FakeData.WAREHOUSE).collect { it?.let(seen::add) }
        }
        r.startDownload(FakeData.WAREHOUSE)
        advanceUntilIdle()
        assertEquals(DownloadStage.entries.toSet(), seen.map { it.stage }.toSet())
        assertEquals(seen.map { it.percent }.sorted(), seen.map { it.percent }) // never goes back
        assertTrue(r.downloadProgress.value.isEmpty())
        assertTrue(FakeData.WAREHOUSE in r.downloads.value)
    }

    @Test fun `cancelling keeps the previous copy and reports it`() = runTest {
        val r = FakeFieldRepository(appScope = appScope())
        r.awaitReady()
        val events = mutableListOf<DownloadEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.downloadEvents.collect { events += it } }
        val before = r.downloads.value.getValue(FakeData.BRANCH)
        advanceTimeBy(1_000)
        r.startDownload(FakeData.BRANCH)
        advanceTimeBy(300)
        runCurrent()
        assertNotNull(r.downloadProgress.value[FakeData.BRANCH])
        r.cancelDownload(FakeData.BRANCH)
        advanceUntilIdle()
        assertEquals(listOf<DownloadEvent>(DownloadEvent.Cancelled(FakeData.BRANCH)), events)
        assertEquals(before, r.downloads.value[FakeData.BRANCH])
        assertTrue(r.downloadsInProgress.value.isEmpty() && r.downloadProgress.value.isEmpty())
    }

    @Test fun `downloaded sites show counts and size, and remove all keeps the work list`() = runTest {
        val r = FakeFieldRepository(appScope = appScope())
        r.awaitReady()
        advanceUntilIdle()
        val work = r.workList.value
        val saved = r.downloadedSites()
        assertEquals(r.downloads.value.keys, saved.map { it.siteId }.toSet())
        assertTrue(saved.all { (it.sizeBytes ?: 0) > 0 && it.counts.devices > 0 })
        r.removeAllDownloads()
        advanceUntilIdle()
        assertTrue(r.downloads.value.isEmpty() && r.downloadedSites().isEmpty())
        assertEquals(work, r.workList.value)
    }
}
