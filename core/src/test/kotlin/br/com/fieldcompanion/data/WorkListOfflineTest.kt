package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.fake.FakeData
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.DeviceFilters
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RFC FR-13: a work-list entry never disappears, even when its site download was removed offline. */
class WorkListOfflineTest {

    private suspend fun FakeFieldRepository.find(name: String) =
        searchDevices(name, DeviceFilters(), 10, 0).items.single { it.device.name == name }

    @Test fun `adding keeps a copy of name, site, rack and position`() = runTest {
        val r = FakeFieldRepository()
        r.awaitReady()
        r.addToWorkList(r.find("SRV-VIRT-01"))
        val snap = r.workList.value.single { it.deviceId == FakeData.SRV1 }.snapshot
        assertEquals("SRV-VIRT-01", snap.deviceName)
        assertEquals(FakeData.HQ, snap.siteId)
        assertEquals("HQ", snap.siteName)
        assertEquals("Core Rack 01", snap.rackName)
        assertEquals(32, snap.position)
        assertEquals(2, snap.uHeight)
    }

    @Test fun `entry stays visible after removing its site download while offline`() = runTest {
        val r = FakeFieldRepository()
        r.awaitReady()
        r.addToWorkList(r.find("SW-BR-01")) // Downtown Branch, downloaded
        r.simulateOffline(true)
        r.removeDownload(FakeData.BRANCH)

        val ids = r.workList.value.map { it.deviceId }
        val found = r.workListItems(ids).associateBy { it.device.id }
        assertFalse(FakeData.SWB1 in found) // the repository can no longer resolve it

        val row = workListRows(r.workList.value, found).single { it.deviceId == FakeData.SWB1 }
        assertEquals("SW-BR-01", row.name)
        assertEquals("Downtown Branch", row.siteName)
        assertTrue(row.locationUnavailable)
        assertNull(row.live)
        assertEquals("Rack 02", row.item.snapshot.rackName)
        // Every entry produces a row.
        assertEquals(ids.size, workListRows(r.workList.value, found).size)
    }

    @Test fun `entry can still be checked offline without its site`() = runTest {
        val r = FakeFieldRepository()
        r.awaitReady()
        r.addToWorkList(r.find("SW-BR-01"))
        r.simulateOffline(true)
        r.removeDownload(FakeData.BRANCH)
        r.setChecked(FakeData.SWB1, true)
        val item = r.workList.value.single { it.deviceId == FakeData.SWB1 }
        assertTrue(item.checked)
        assertEquals("SW-BR-01", item.snapshot.deviceName)
    }

    @Test fun `found devices use live data and rows keep unchecked first`() = runTest {
        val r = FakeFieldRepository()
        r.awaitReady()
        val found = r.workListItems(r.workList.value.map { it.deviceId }).associateBy { it.device.id }
        val rows = workListRows(r.workList.value, found)
        assertTrue(rows.all { !it.locationUnavailable })
        assertEquals(rows.map { it.item.checked }.sorted(), rows.map { it.item.checked })
    }

    @Test fun `undo restores the entry with its copy`() = runTest {
        val r = FakeFieldRepository()
        r.awaitReady()
        val removed = r.removeFromWorkList(FakeData.R100)!!
        r.restoreWorkItem(removed.first, removed.second)
        assertEquals("Router 100", r.workList.value[removed.first].snapshot.deviceName)
    }
}
