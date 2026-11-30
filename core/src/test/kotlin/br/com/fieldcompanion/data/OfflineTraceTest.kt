package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.local.CableTermination
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.local.OfflineTrace
import br.com.fieldcompanion.data.local.PortMapping
import br.com.fieldcompanion.data.local.SiteSnapshot
import br.com.fieldcompanion.data.local.StoredCable
import br.com.fieldcompanion.data.local.StoredPort
import br.com.fieldcompanion.data.model.Device
import br.com.fieldcompanion.data.model.DeviceRole
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.model.Site
import br.com.fieldcompanion.data.model.TraceStep
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Offline trace through a saved copy, including where the path splits. Fictitious data only. */
class OfflineTraceTest {
    private val role = DeviceRole(1, "switch", "Switch")
    private fun device(id: Long, name: String) = Device(id, name, role, 1, null, null, primaryIp = null, assetTag = null)
    private val devices = listOf(device(1, "SW-A"), device(2, "PANEL-A"), device(3, "SW-B"), device(4, "SW-C"))

    private suspend fun store(): InMemoryLocalStore {
        val store = InMemoryLocalStore()
        val staging = store.stageSite(1)
        staging.addPorts(listOf(
            StoredPort(10, PortKind.INTERFACE, 1, "Gi0/1", 0, cableId = 100, cableEnd = "A"),
            StoredPort(20, PortKind.FRONT_PORT, 2, "Port 1", 0, cableId = 100, cableEnd = "B"),
            StoredPort(21, PortKind.REAR_PORT, 2, "Rear 1", 0, cableId = 101, cableEnd = "A"),
            StoredPort(22, PortKind.REAR_PORT, 2, "Rear 2", 1),
            StoredPort(30, PortKind.INTERFACE, 3, "Gi0/9", 0, cableId = 101, cableEnd = "B"),
            StoredPort(40, PortKind.INTERFACE, 4, "Gi0/9", 0, cableId = 101, cableEnd = "B"),
        ))
        staging.addCables(
            listOf(StoredCable(100, "C-100", "cat6"), StoredCable(101, "C-101", "smf")),
            listOf(
                CableTermination(100, "A", PortKind.INTERFACE, 10, 1, "SW-A", "Gi0/1"),
                CableTermination(100, "B", PortKind.FRONT_PORT, 20, 2, "PANEL-A", "Port 1"),
                CableTermination(101, "A", PortKind.REAR_PORT, 21, 2, "PANEL-A", "Rear 1"),
                // A cable that ends on two ports at its far side (e.g. a breakout).
                CableTermination(101, "B", PortKind.INTERFACE, 30, 3, "SW-B", "Gi0/9"),
                CableTermination(101, "B", PortKind.INTERFACE, 40, 4, "SW-C", "Gi0/9"),
            ),
        )
        // The front port maps to two rear ports: the path splits there too.
        staging.addPortMappings(listOf(PortMapping(20, 1, 21, 1), PortMapping(20, 1, 22, 1)))
        staging.commit(SiteSnapshot(Site(1, "HQ", ""), 1_000, devices, racks = emptyList(), floorPlans = emptyList(), tiles = emptyList()))
        return store
    }

    @Test fun branchesAreMarkedAndTheFirstPathIsFollowed() = runTest {
        val store = store()
        val trace = OfflineTrace(store, 1) { id -> devices.firstOrNull { it.id == id }?.let { it to null } }.trace(PortKind.INTERFACE, 10)
        assertEquals(
            listOf("SW-A Gi0/1", "Cable C-100", "PANEL-A Port 1 → Rear 1", "Cable C-101", "SW-B Gi0/9"),
            trace.map { if (it is TraceStep.Endpoint) "${it.device.name} ${it.port}" else (it as TraceStep.Cable).label },
        )
        val panel = trace[2] as TraceStep.Endpoint
        assertTrue(panel.branchesAfter)                              // two rear ports for Port 1
        assertTrue((trace[3] as TraceStep.Cable).branchesAfter)      // two far ends of C-101
        assertFalse((trace[1] as TraceStep.Cable).branchesAfter)     // one far end
        assertFalse((trace[0] as TraceStep.Endpoint).branchesAfter)
    }

    /** SW-A Gi1 — PANEL-1 Port 1 → Rear 1 — (rear to rear) — PANEL-2 Rear 1 → Port 1 — SW-D Gi4. */
    private suspend fun rearToRear(): InMemoryLocalStore {
        val store = InMemoryLocalStore()
        val staging = store.stageSite(1)
        staging.addPorts(listOf(
            StoredPort(10, PortKind.INTERFACE, 1, "Gi1", 0, cableId = 100, cableEnd = "A"),
            StoredPort(20, PortKind.FRONT_PORT, 2, "Port 1", 0, cableId = 100, cableEnd = "B"),
            StoredPort(21, PortKind.REAR_PORT, 2, "Rear 1", 0, cableId = 101, cableEnd = "A"),
            StoredPort(31, PortKind.REAR_PORT, 3, "Rear 1", 0, cableId = 101, cableEnd = "B"),
            StoredPort(30, PortKind.FRONT_PORT, 3, "Port 1", 0, cableId = 102, cableEnd = "A"),
            StoredPort(40, PortKind.INTERFACE, 4, "Gi4", 0, cableId = 102, cableEnd = "B"),
        ))
        staging.addCables(
            listOf(StoredCable(100, "C-100"), StoredCable(101, "C-101", "smf"), StoredCable(102, "C-102")),
            listOf(
                CableTermination(100, "A", PortKind.INTERFACE, 10, 1, "SW-A", "Gi1"),
                CableTermination(100, "B", PortKind.FRONT_PORT, 20, 2, "PANEL-1", "Port 1"),
                CableTermination(101, "A", PortKind.REAR_PORT, 21, 2, "PANEL-1", "Rear 1"),
                CableTermination(101, "B", PortKind.REAR_PORT, 31, 3, "PANEL-2", "Rear 1"),
                CableTermination(102, "A", PortKind.FRONT_PORT, 30, 3, "PANEL-2", "Port 1"),
                CableTermination(102, "B", PortKind.INTERFACE, 40, 4, "SW-D", "Gi4"),
            ),
        )
        staging.addPortMappings(listOf(PortMapping(20, 1, 21, 1), PortMapping(30, 1, 31, 1)))
        val panels = listOf(device(1, "SW-A"), device(2, "PANEL-1"), device(3, "PANEL-2"), device(4, "SW-D"))
        staging.commit(SiteSnapshot(Site(1, "HQ", ""), 1_000, panels, racks = emptyList(), floorPlans = emptyList(), tiles = emptyList()))
        return store
    }

    private fun text(trace: List<TraceStep>) =
        trace.map { if (it is TraceStep.Endpoint) "${it.device.name} ${it.port}" else (it as TraceStep.Cable).label }

    @Test fun rearToRearPanelsGiveTheWholePathFromEveryPort() = runTest {
        val store = rearToRear()
        val names = mapOf(1L to "SW-A", 2L to "PANEL-1", 3L to "PANEL-2", 4L to "SW-D")
        val trace = OfflineTrace(store, 1) { id -> names[id]?.let { device(id, it) to null } }
        val whole = listOf("SW-A Gi1", "Cable C-100", "PANEL-1 Port 1 → Rear 1", "Cable C-101", "PANEL-2 Rear 1 → Port 1", "Cable C-102", "SW-D Gi4")
        assertEquals(whole, text(trace.trace(PortKind.INTERFACE, 10)))
        // From any pass-through port: the same path, from the same origin (as NetBox's paths/).
        for ((kind, id) in listOf(PortKind.FRONT_PORT to 20L, PortKind.REAR_PORT to 21L, PortKind.REAR_PORT to 31L, PortKind.FRONT_PORT to 30L)) {
            assertEquals("$kind $id", whole, text(trace.trace(kind, id)))
        }
        // From the far interface: NetBox's trace/ starts at the port asked, so the same path reversed.
        assertEquals(
            listOf("SW-D Gi4", "Cable C-102", "PANEL-2 Port 1 → Rear 1", "Cable C-101", "PANEL-1 Rear 1 → Port 1", "Cable C-100", "SW-A Gi1"),
            text(trace.trace(PortKind.INTERFACE, 40)),
        )
    }

    @Test fun aLoopOfPassThroughPortsEndsInsteadOfRunningForever() = runTest {
        val store = InMemoryLocalStore()
        val staging = store.stageSite(1)
        // Two panels whose rear ports are cabled to each other and whose front ports are too: no interface at all.
        staging.addPorts(listOf(
            StoredPort(20, PortKind.FRONT_PORT, 2, "Port 1", 0, cableId = 200, cableEnd = "A"),
            StoredPort(21, PortKind.REAR_PORT, 2, "Rear 1", 0, cableId = 201, cableEnd = "A"),
            StoredPort(30, PortKind.FRONT_PORT, 3, "Port 1", 0, cableId = 200, cableEnd = "B"),
            StoredPort(31, PortKind.REAR_PORT, 3, "Rear 1", 0, cableId = 201, cableEnd = "B"),
        ))
        staging.addCables(
            listOf(StoredCable(200, "C-200"), StoredCable(201, "C-201")),
            listOf(
                CableTermination(200, "A", PortKind.FRONT_PORT, 20, 2, "PANEL-1", "Port 1"),
                CableTermination(200, "B", PortKind.FRONT_PORT, 30, 3, "PANEL-2", "Port 1"),
                CableTermination(201, "A", PortKind.REAR_PORT, 21, 2, "PANEL-1", "Rear 1"),
                CableTermination(201, "B", PortKind.REAR_PORT, 31, 3, "PANEL-2", "Rear 1"),
            ),
        )
        staging.addPortMappings(listOf(PortMapping(20, 1, 21, 1), PortMapping(30, 1, 31, 1)))
        staging.commit(SiteSnapshot(Site(1, "HQ", ""), 1_000, listOf(device(2, "PANEL-1"), device(3, "PANEL-2")),
            racks = emptyList(), floorPlans = emptyList(), tiles = emptyList()))
        val names = mapOf(2L to "PANEL-1", 3L to "PANEL-2")
        val trace = OfflineTrace(store, 1) { id -> names[id]?.let { device(id, it) to null } }.trace(PortKind.FRONT_PORT, 20)
        assertTrue(trace.size <= 2 * OfflineTrace.MAX_HOPS) // it ends
    }

    @Test fun aBranchedCableTracedFromEitherFrontPortKeepsThatPort() = runTest {
        // SW-A Gi1 — cable C-100 — two front ports on the far side (PANEL-1 Port 1, PANEL-3 Port 1).
        val store = InMemoryLocalStore()
        val staging = store.stageSite(1)
        staging.addPorts(listOf(
            StoredPort(10, PortKind.INTERFACE, 1, "Gi1", 0, cableId = 100, cableEnd = "A"),
            StoredPort(20, PortKind.FRONT_PORT, 2, "Port 1", 0, cableId = 100, cableEnd = "B"),
            StoredPort(21, PortKind.REAR_PORT, 2, "Rear 1", 0),
            StoredPort(50, PortKind.FRONT_PORT, 5, "Port 1", 0, cableId = 100, cableEnd = "B"),
            StoredPort(51, PortKind.REAR_PORT, 5, "Rear 1", 0),
        ))
        staging.addCables(
            listOf(StoredCable(100, "C-100")),
            listOf(
                CableTermination(100, "A", PortKind.INTERFACE, 10, 1, "SW-A", "Gi1"),
                CableTermination(100, "B", PortKind.FRONT_PORT, 20, 2, "PANEL-1", "Port 1"),
                CableTermination(100, "B", PortKind.FRONT_PORT, 50, 5, "PANEL-3", "Port 1"),
            ),
        )
        staging.addPortMappings(listOf(PortMapping(20, 1, 21, 1), PortMapping(50, 1, 51, 1)))
        val names = mapOf(1L to "SW-A", 2L to "PANEL-1", 5L to "PANEL-3")
        staging.commit(SiteSnapshot(Site(1, "HQ", ""), 1_000, names.map { (id, n) -> device(id, n) },
            racks = emptyList(), floorPlans = emptyList(), tiles = emptyList()))
        val trace = OfflineTrace(store, 1) { id -> names[id]?.let { device(id, it) to null } }

        val viaFirst = trace.trace(PortKind.FRONT_PORT, 20)
        assertEquals(listOf("SW-A Gi1", "Cable C-100", "PANEL-1 Port 1 → Rear 1"), text(viaFirst))
        val viaSecond = trace.trace(PortKind.FRONT_PORT, 50)
        assertEquals(listOf("SW-A Gi1", "Cable C-100", "PANEL-3 Port 1 → Rear 1"), text(viaSecond)) // the port asked for stays
        // The other branch is still announced.
        assertTrue((viaFirst[1] as TraceStep.Cable).branchesAfter)
        assertTrue((viaSecond[1] as TraceStep.Cable).branchesAfter)
    }
}
