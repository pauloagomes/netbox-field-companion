package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.fake.FakeData
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.model.TraceStep
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Trace is addressed by port id and kind (NetBox interfaces, front ports and rear ports). */
class PortTraceTest {

    @Test fun `interfaces carry a unique id and their kind`() = runTest {
        val ifaces = FakeFieldRepository().deviceDetail(FakeData.R100)!!.interfaces!!
        assertEquals(ifaces.size, ifaces.map { it.kind to it.id }.toSet().size)
        assertTrue(ifaces.all { it.kind == PortKind.INTERFACE })
        val patch = FakeFieldRepository().deviceDetail(FakeData.PPA3)!!.interfaces!!.single()
        assertEquals(PortKind.FRONT_PORT, patch.kind)
    }

    @Test fun `trace by interface id follows the documented path`() = runTest {
        val r = FakeFieldRepository()
        r.awaitReady()
        val gi00 = r.deviceDetail(FakeData.R100)!!.interfaces!!.first { it.name == "Gi0/0" }
        val ends = r.trace(gi00.id, gi00.kind).filterIsInstance<TraceStep.Endpoint>()
        assertEquals(listOf(FakeData.R100, FakeData.PPA3, FakeData.SWC1), ends.map { it.device.id })
        assertTrue(ends.first().isStart)
    }

    @Test fun `trace from a front port uses the front-port kind`() = runTest {
        val r = FakeFieldRepository()
        r.awaitReady()
        val port = r.deviceDetail(FakeData.PPA3)!!.interfaces!!.single()
        assertTrue(r.trace(port.id, PortKind.FRONT_PORT).isNotEmpty())
        // Same id under another kind is a different NetBox object: no path.
        assertTrue(r.trace(port.id, PortKind.INTERFACE).isEmpty())
        assertTrue(r.trace(port.id, PortKind.REAR_PORT).isEmpty())
    }

    @Test fun `undocumented or unknown ports have no path`() = runTest {
        val r = FakeFieldRepository()
        r.awaitReady()
        val gi02 = r.deviceDetail(FakeData.R100)!!.interfaces!!.first { it.name == "Gi0/2" }
        assertTrue(r.trace(gi02.id, gi02.kind).isEmpty())
        assertTrue(r.trace(999_999L, PortKind.INTERFACE).isEmpty())
    }

    @Test fun `kinds map to the NetBox trace endpoints`() {
        assertEquals(listOf("interfaces", "front-ports", "rear-ports"), PortKind.entries.map { it.apiPath })
    }
}
