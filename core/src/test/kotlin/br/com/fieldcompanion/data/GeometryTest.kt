package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.local.Samples
import br.com.fieldcompanion.data.model.Device
import br.com.fieldcompanion.data.model.DeviceRole
import br.com.fieldcompanion.data.model.ElevationBlock
import br.com.fieldcompanion.data.model.FloorPlan
import br.com.fieldcompanion.data.model.Rack
import br.com.fieldcompanion.data.model.rackElevation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Absurd sizes, whether from NetBox or from a copy saved before the checks existed. */
class GeometryTest {
    private val role = DeviceRole(1, "switch", "Switch")
    private fun dev(id: Long, position: Int?, h: Int) = Device(id, "D$id", role, 1, 11, position, h, null, null, null)

    @Test fun hugePlanSizesNeitherOverflowNorDraw() {
        for (p in listOf(
            FloorPlan(1, 1, null, "P", Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, null),
            FloorPlan(1, 1, null, "P", 1001, 10, 20, null),
            FloorPlan(1, 1, null, "P", 10, 10, 201, null),
            FloorPlan(1, 1, null, "P", -5, 10, 20, null),
        )) {
            assertFalse(p.hasSize)
            assertEquals(0, p.widthPx)
            assertNull(p.fitScale(1080f))
        }
        assertEquals(200_000, FloorPlan(1, 1, null, "P", 1000, 1000, 200, null).widthPx) // the largest allowed
    }

    @Test fun snapshotsWithAbsurdSizesAreRejectedBeforeSaving() {
        val good = Samples.siteA(1)
        good.validate()
        val broken = listOf(
            good.copy(racks = good.racks.map { it.copy(uHeight = 1_000_000) }),
            good.copy(devices = good.devices.map { if (it.id == Samples.ROUTER_A) it.copy(position = 5_000) else it }),
            good.copy(devices = good.devices.map { if (it.id == Samples.ROUTER_A) it.copy(uHeight = Int.MAX_VALUE) else it }),
            good.copy(floorPlans = good.floorPlans.map { it.copy(gridWidth = 2_000_000) }),
            good.copy(tiles = good.tiles.map { it.copy(width = Int.MAX_VALUE) }),
        )
        for (s in broken) assertTrue(runCatching { s.validate() }.isFailure)
    }

    @Test fun elevationOfACorruptCachedRackIsBoundedAndSkipsImpossibleDevices() {
        val started = System.nanoTime()
        assertTrue(rackElevation(Rack(11, "R", 1, Int.MAX_VALUE), listOf(dev(1, 1, 1))).isEmpty())
        val blocks = rackElevation(
            Rack(11, "R", 1, 42),
            listOf(dev(1, 40, 1), dev(2, 10, Int.MAX_VALUE), dev(3, 5_000, 1), dev(4, 40, 2), dev(5, 1, 2)),
        )
        assertTrue((System.nanoTime() - started) / 1_000_000 < 1_000)
        val occupied = blocks.filterIsInstance<ElevationBlock.Occupied>().map { it.device.id }
        assertEquals(listOf(1L, 5L), occupied) // 2 and 3 impossible, 4 overlaps 1
        assertEquals(42, blocks.sumOf { if (it is ElevationBlock.Free) it.units else (it as ElevationBlock.Occupied).device.uHeight })
    }
}
