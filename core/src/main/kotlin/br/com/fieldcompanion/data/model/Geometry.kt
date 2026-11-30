package br.com.fieldcompanion.data.model

/**
 * Sizes the app accepts from NetBox and netbox-map, and from a saved copy. They follow the servers'
 * own limits (NetBox racks are at most 100 U; netbox-map grids at most 1000 cells and tiles
 * 5–200 px), with some slack. Anything outside is treated as an unreadable answer, so a small
 * response can't make the rack elevation or the plan canvas loop or allocate without bound.
 */
object Geometry {
    const val MAX_RACK_UNITS = 100
    const val MAX_GRID_CELLS = 1000
    const val MAX_TILE_PX = 200
    const val MAX_ORIENTATION = 359

    fun rackUnitsOk(units: Int) = units in 1..MAX_RACK_UNITS

    /** A device's height in U (0U devices allowed) and, when racked, its lowest unit. */
    fun deviceOk(position: Int?, uHeight: Int): Boolean =
        uHeight in 0..MAX_RACK_UNITS && (position == null || (position in 1..MAX_RACK_UNITS && position + uHeight - 1 <= MAX_RACK_UNITS))

    fun gridOk(cells: Int) = cells in 1..MAX_GRID_CELLS
    fun tilePxOk(px: Int) = px in 1..MAX_TILE_PX

    /** `cells × tile` in plan pixels, or 0 when either is out of range (never overflows). */
    fun planPx(cells: Int, tilePx: Int): Int = if (gridOk(cells) && tilePxOk(tilePx)) Math.multiplyExact(cells, tilePx) else 0

    fun tileOk(t: FloorPlanTile): Boolean =
        t.x in 0 until MAX_GRID_CELLS && t.y in 0 until MAX_GRID_CELLS &&
            gridOk(t.width) && gridOk(t.height) && t.orientation in 0..MAX_ORIENTATION
}

/** Rack elevation, top to bottom: devices and runs of free units. */
sealed interface ElevationBlock {
    data class Occupied(val device: Device) : ElevationBlock
    data class Free(val top: Int, val units: Int) : ElevationBlock
}

/**
 * Builds the elevation in O(units + devices). A rack height out of range gives no blocks, and
 * devices with impossible positions or heights (or overlapping another) are left out, so even a
 * corrupt saved copy can't stall the screen.
 */
fun rackElevation(rack: Rack, devices: List<Device>): List<ElevationBlock> {
    if (!Geometry.rackUnitsOk(rack.uHeight)) return emptyList()
    val top = rack.uHeight
    val owner = arrayOfNulls<Device>(top + 1)
    for (d in devices.sortedByDescending { it.position ?: 0 }) {
        val p = d.position ?: continue
        val h = d.uHeight.coerceAtLeast(1)
        if (!Geometry.deviceOk(p, h) || p + h - 1 > top) continue
        if ((p until p + h).any { owner[it] != null }) continue
        for (u in p until p + h) owner[u] = d
    }
    val blocks = mutableListOf<ElevationBlock>()
    var u = top
    while (u >= 1) {
        val d = owner[u]
        if (d != null) {
            blocks += ElevationBlock.Occupied(d)
            while (u >= 1 && owner[u] === d) u--
        } else {
            var n = 0
            while (u - n >= 1 && owner[u - n] == null) n++
            blocks += ElevationBlock.Free(u, n)
            u -= n
        }
    }
    return blocks
}
