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
}
