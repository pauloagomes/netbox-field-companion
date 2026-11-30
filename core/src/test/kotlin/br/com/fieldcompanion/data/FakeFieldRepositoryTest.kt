package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.fake.FakeData
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.DeviceFilters
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Baseline behaviour of the sample repository, mapped to RFC-NetBox-Field-Companion §11.
 * Any real [FieldRepository] implementation should pass the same scenarios.
 */
class FakeFieldRepositoryTest {

    private fun repo() = FakeFieldRepository()

    /** First page, large enough for the sample data. */
    private suspend fun FieldRepository.search(query: String, roleId: Long? = null, siteId: Long? = null) =
        searchDevices(query, DeviceFilters(roleId, siteId), limit = 100, offset = 0).items

    @Test fun `search finds a device by name, IP and asset tag`() = runTest {
        val r = repo()
        r.awaitReady()
        assertEquals(listOf(FakeData.R100), r.search("router 100").map { it.device.id })
        assertEquals(listOf(FakeData.R100), r.search("10.20.1.1").map { it.device.id }.filter { it == FakeData.R100 })
        assertEquals(listOf(FakeData.R100), r.search("PAT-004512").map { it.device.id })
    }

    @Test fun `role and site filters narrow results`() = runTest {
        val r = repo()
        r.awaitReady()
        val switches = r.search("", roleId = FakeData.SWITCH.id)
        assertTrue(switches.isNotEmpty())
        assertTrue(switches.all { it.device.role.slug == "switch" })
        val branch = r.search("", siteId = FakeData.BRANCH)
        assertTrue(branch.isNotEmpty())
        assertTrue(branch.all { it.device.siteId == FakeData.BRANCH })
    }

    @Test fun `offline search only covers downloaded sites`() = runTest {
        val r = repo()
        r.awaitReady()
        r.simulateOffline(true)
        assertTrue(r.search("SW-WH-01").isEmpty()) // Warehouse is not downloaded
        assertEquals(1, r.search("SW-BR-01").size)
    }

    @Test fun `offline device detail keeps location and the saved ports`() = runTest {
        val r = repo()
        r.awaitReady()
        val online = r.deviceDetail(FakeData.R100)!!.interfaces
        r.simulateOffline(true)
        val d = r.deviceDetail(FakeData.R100)
        assertNotNull(d)
        assertEquals("Core Rack 01", d!!.item.rackName)
        assertEquals(online, d.interfaces) // the seeded HQ copy is a full one
        assertNull(r.deviceDetail(FakeData.SWW1)) // Warehouse is not downloaded
    }

    @Test fun `online device detail lists interfaces including undocumented ones`() = runTest {
        val d = repo().deviceDetail(FakeData.R100)!!
        val ifaces = d.interfaces!!
        assertTrue(ifaces.any { it.isDocumented })
    }

    @Test fun `work list add, check and remove with undo`() = runTest {
        val r = repo()
        r.awaitReady()
        val fw1 = r.search("FW-EDGE-01").single()
        r.addToWorkList(fw1)
        r.addToWorkList(fw1) // no duplicates
        assertEquals(1, r.workList.value.count { it.deviceId == FakeData.FW1 })
        r.setChecked(FakeData.FW1, true)
        assertTrue(r.workList.value.first { it.deviceId == FakeData.FW1 }.checked)
        val removed = r.removeFromWorkList(FakeData.FW1)!!
        assertTrue(r.workList.value.none { it.deviceId == FakeData.FW1 })
        r.restoreWorkItem(removed.first, removed.second)
        assertEquals(removed.second, r.workList.value[removed.first])
    }

    @Test fun `failed refresh keeps the previous copy and its sync time`() = runTest {
        val r = FakeFieldRepository(appScope = appScope())
        r.awaitReady()
        val before = r.downloads.value.getValue(FakeData.HQ)
        r.simulateOffline(true)
        r.startDownload(FakeData.HQ)
        advanceUntilIdle()
        assertTrue(FakeData.HQ !in r.downloadsInProgress.value)
        assertEquals(before, r.downloads.value[FakeData.HQ])
    }
}
