package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.fake.FakeData
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.DeviceFilters
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Find filter uses NetBox device roles (Router, Switch...), passed by id. */
class DeviceRoleTest {

    @Test fun `device roles are unique and sorted by name`() = runTest {
        val roles = FakeFieldRepository().deviceRoles()
        assertEquals(roles.sortedBy { it.name }, roles)
        assertEquals(roles.size, roles.map { it.id }.toSet().size)
        assertEquals(roles.size, roles.map { it.slug }.toSet().size)
        assertTrue(roles.any { it.name == "Router" } && roles.any { it.name == "Switch" })
    }

    @Test fun `every sample device has one of the listed roles`() = runTest {
        val roles = FakeFieldRepository().deviceRoles().toSet()
        assertTrue(FakeData.devices.all { it.role in roles })
    }

    @Test fun `role filter matches by id`() = runTest {
        val r = FakeFieldRepository()
        r.awaitReady()
        val routers = r.searchDevices("", DeviceFilters(roleId = FakeData.ROUTER.id), 100, 0).items
        assertEquals(listOf(FakeData.R100), routers.map { it.device.id })
        val aps = r.searchDevices("", DeviceFilters(roleId = FakeData.ACCESS_POINT.id, siteId = FakeData.HQ), 100, 0)
        assertEquals(5, aps.total)
        assertTrue(aps.items.all { it.device.role == FakeData.ACCESS_POINT })
    }

    @Test fun `role filter combines with the query`() = runTest {
        val r = FakeFieldRepository()
        r.awaitReady()
        val page = r.searchDevices("core", DeviceFilters(roleId = FakeData.SWITCH.id), 100, 0)
        assertEquals(setOf(FakeData.SWC1, FakeData.SWC2), page.items.map { it.device.id }.toSet())
    }

    @Test fun `unplaced count uses the role slug`() = runTest {
        val r = FakeFieldRepository()
        r.awaitReady()
        // AP-2FLOOR-05 is the only HQ access point without a tile; an unknown role counts nothing.
        assertEquals(1, r.unplacedCount(FakeData.HQ, "access-point"))
        assertEquals(0, r.unplacedCount(FakeData.BRANCH, "access-point"))
        assertEquals(0, r.unplacedCount(FakeData.HQ, "no-such-role"))
    }
}
