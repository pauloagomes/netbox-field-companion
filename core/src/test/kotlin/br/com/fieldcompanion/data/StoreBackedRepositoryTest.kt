package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.fake.FakeData
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.local.SiteSnapshot
import br.com.fieldcompanion.data.model.Device
import br.com.fieldcompanion.data.model.DeviceFilters
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.Site
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sample repository keeps the work list and downloads in a LocalStore and reads it offline. */
class StoreBackedRepositoryTest {

    @Test fun `refresh that fails midway keeps the stored copy and its sync time`() = runTest {
        val store = InMemoryLocalStore()
        val r = FakeFieldRepository(store, appScope = appScope())
        r.awaitReady()
        val events = mutableListOf<DownloadEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.downloadEvents.collect { events += it } }
        val before = store.site(FakeData.HQ)!!

        r.startDownload(FakeData.HQ)
        advanceTimeBy(500) // past the first of the four fetch steps
        runCurrent()
        assertTrue(FakeData.HQ in r.downloadsInProgress.value)
        r.simulateOffline(true)
        advanceUntilIdle()

        assertTrue(events.single() is DownloadEvent.Failed)
        assertEquals(before, store.site(FakeData.HQ))
        assertEquals(before.syncedAtMillis, store.downloads().single { it.siteId == FakeData.HQ }.syncedAtMillis)
        assertEquals(before.syncedAtMillis, r.downloads.value.getValue(FakeData.HQ).syncedAtMillis)
    }

    @Test fun `completed download is written to the store`() = runTest {
        val store = InMemoryLocalStore()
        val r = FakeFieldRepository(store, appScope = appScope())
        r.awaitReady()
        r.startDownload(FakeData.WAREHOUSE)
        advanceUntilIdle()
        val saved = store.site(FakeData.WAREHOUSE)
        assertNotNull(saved)
        assertTrue(saved!!.devices.any { it.id == FakeData.SWW1 })
    }

    @Test fun `work list survives a new repository on the same store`() = runTest {
        val store = InMemoryLocalStore()
        val first = FakeFieldRepository(store, appScope = appScope())
        first.awaitReady()
        val fw1 = first.searchDevices("FW-EDGE-01", DeviceFilters(), 10, 0).items.single()
        first.addToWorkList(fw1)
        first.setChecked(FakeData.R100, true)
        advanceUntilIdle()

        val second = FakeFieldRepository(store, appScope = appScope())
        second.awaitReady()
        assertEquals(first.workList.value, second.workList.value)
        assertTrue(second.workList.value.any { it.deviceId == FakeData.FW1 && it.snapshot.deviceName == "FW-EDGE-01" })
        assertTrue(second.workList.value.single { it.deviceId == FakeData.R100 }.checked)
        // Downloads survive too.
        assertEquals(first.downloads.value, second.downloads.value)
    }

    @Test fun `edits made before the store loads are kept`() = runTest {
        val store = InMemoryLocalStore()
        val seeded = FakeFieldRepository(store, appScope = appScope())
        seeded.awaitReady()
        advanceUntilIdle()

        val r = FakeFieldRepository(store, appScope = appScope()) // load not run yet
        r.setChecked(FakeData.AP4, true)
        r.awaitReady()
        advanceUntilIdle()
        assertTrue(r.workList.value.single { it.deviceId == FakeData.AP4 }.checked)
        assertEquals(seeded.workList.value.size, r.workList.value.size)
        assertTrue(store.workList().single { it.deviceId == FakeData.AP4 }.checked)
    }

    @Test fun `offline search by name, IP and asset tag reads the stored snapshot`() = runTest {
        val store = InMemoryLocalStore()
        // A copy that differs from the sample "NetBox": the repository must answer from it.
        val custom = SiteSnapshot(
            site = Site(FakeData.WAREHOUSE, "Warehouse", "Dock"),
            syncedAtMillis = 1_000,
            devices = listOf(Device(9001, "SNAP-ONLY-01", FakeData.SWITCH, FakeData.WAREHOUSE, null, null, primaryIp = "192.0.2.77", assetTag = "SNAP-TAG-9")),
            searchIps = mapOf(9001L to listOf("198.51.100.99")),
            racks = emptyList(), floorPlans = emptyList(), tiles = emptyList(),
        )
        store.replaceSite(custom)
        val r = FakeFieldRepository(store, appScope = appScope(), seedSampleData = false)
        r.awaitReady()
        r.simulateOffline(true)
        suspend fun ids(q: String) = r.searchDevices(q, DeviceFilters(), 25, 0).items.map { it.device.id }
        assertEquals(listOf(9001L), ids("snap-only"))
        assertEquals(listOf(9001L), ids("192.0.2.77"))
        assertEquals(listOf(9001L), ids("198.51.100.99"))
        assertEquals(listOf(9001L), ids("snap-tag-9"))
        assertTrue(ids("SW-WH-01").isEmpty())   // in the sample data, not in the snapshot
        assertTrue(ids("Router 100").isEmpty()) // site not downloaded
        // Device detail and racks come from the snapshot as well.
        assertEquals("SNAP-ONLY-01", r.deviceDetail(9001)!!.device.name)
        assertNull(r.deviceDetail(FakeData.SWW1))
    }

    @Test fun `clearAll empties the store for the next start`() = runTest {
        val store = InMemoryLocalStore()
        val r = FakeFieldRepository(store, appScope = appScope())
        r.awaitReady()
        advanceUntilIdle()
        assertTrue(store.workList().isNotEmpty() && store.downloads().isNotEmpty())

        store.clearAll()
        assertTrue(store.workList().isEmpty())
        assertTrue(store.downloads().isEmpty())
        assertTrue(store.searchDevices("", DeviceFilters(siteId = FakeData.HQ), 50, 0).items.isEmpty())

        val afterSignOut = FakeFieldRepository(store, appScope = appScope(), seedSampleData = false)
        afterSignOut.awaitReady()
        afterSignOut.simulateOffline(true)
        assertTrue(afterSignOut.workList.value.isEmpty())
        assertTrue(afterSignOut.downloads.value.isEmpty())
        assertTrue(afterSignOut.searchDevices("Router", DeviceFilters(), 25, 0).items.isEmpty())
    }
}
