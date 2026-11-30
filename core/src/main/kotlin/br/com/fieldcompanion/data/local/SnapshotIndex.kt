package br.com.fieldcompanion.data.local

import br.com.fieldcompanion.data.model.Device
import br.com.fieldcompanion.data.model.DeviceDetail
import br.com.fieldcompanion.data.model.DeviceFilters
import br.com.fieldcompanion.data.model.DeviceListItem
import br.com.fieldcompanion.data.model.FloorPlan
import br.com.fieldcompanion.data.model.FloorPlanTile
import br.com.fieldcompanion.data.model.Interface
import br.com.fieldcompanion.data.model.MapRef
import br.com.fieldcompanion.data.model.Page
import br.com.fieldcompanion.data.model.Rack
import br.com.fieldcompanion.data.model.RackDetail
import br.com.fieldcompanion.data.model.Site
import br.com.fieldcompanion.data.model.TileTarget

/**
 * Read-only queries over a set of site snapshots: the downloaded copies when offline, or the
 * sample "online" inventory. Kept in one place so online and offline answers have the same shape.
 */
class SnapshotIndex(unordered: Collection<SiteSnapshot>) {

    // Oldest first, so where an object is in two copies (it moved site in NetBox) the most recently
    // synced copy wins in the maps below and the search lists it once.
    private val snapshots = unordered.sortedWith(compareBy<SiteSnapshot> { it.syncedAtMillis }.thenBy { it.site.id })

    private val bySite = snapshots.associateBy { it.site.id }
    private val devices = snapshots.flatMap { it.devices }.associateBy { it.id }
    private val racks = snapshots.flatMap { it.racks }.associateBy { it.id }
    private val plans = snapshots.flatMap { it.floorPlans }.associateBy { it.id }
    private val ips = snapshots.flatMap { s -> s.searchIps.entries }.associate { it.key to it.value }

    val sites: List<Site> get() = bySite.values.map { it.site }.sortedBy { it.id }

    fun device(id: Long): Device? = devices[id]

    private fun tileFor(target: TileTarget) =
        snapshots.asReversed().firstNotNullOfOrNull { s -> s.tiles.firstOrNull { it.target == target } }

    fun listItem(d: Device): DeviceListItem = DeviceListItem(
        device = d,
        siteName = bySite[d.siteId]?.site?.name.orEmpty(),
        rackName = d.rackId?.let { racks[it]?.name },
        floorPlanName = tileFor(TileTarget.DeviceTarget(d.id))?.let { plans[it.floorPlanId]?.name },
    )

    fun listItems(ids: List<Long>): List<DeviceListItem> = ids.mapNotNull { devices[it]?.let(::listItem) }

    private fun mapRefFor(d: Device): MapRef? {
        val t = tileFor(TileTarget.DeviceTarget(d.id)) ?: d.rackId?.let { tileFor(TileTarget.RackTarget(it)) }
        return t?.let { MapRef(it.floorPlanId, it.id) }
    }

    /** [interfaces] is null offline: connections are not part of a download. */
    fun deviceDetail(id: Long, interfaces: List<Interface>?): DeviceDetail? {
        val d = devices[id] ?: return null
        val ref = mapRefFor(d)
        return DeviceDetail(
            item = listItem(d),
            siteArea = bySite[d.siteId]?.site?.area.orEmpty(),
            mapRef = ref,
            mapLocationName = ref?.let { plans[it.floorPlanId]?.locationName },
            interfaces = interfaces,
        )
    }

    fun racks(siteId: Long): List<Rack> = bySite[siteId]?.racks.orEmpty().sortedBy { it.name }

    fun utilization(rackId: Long): Double {
        val r = racks[rackId] ?: return 0.0
        if (r.uHeight <= 0) return 0.0
        val used = devices.values.filter { it.rackId == rackId }.sumOf { it.uHeight }
        return Math.round(used * 1000.0 / r.uHeight) / 10.0
    }

    fun rackDetail(rackId: Long): RackDetail? {
        val r = racks[rackId] ?: return null
        val site = bySite[r.siteId]?.site ?: return null
        val t = tileFor(TileTarget.RackTarget(r.id))
        return RackDetail(
            rack = r,
            siteName = site.name,
            siteArea = site.area,
            devices = devices.values.filter { it.rackId == r.id }.sortedByDescending { it.position ?: 0 },
            mapRef = t?.let { MapRef(it.floorPlanId, it.id) },
            mapLocationName = t?.let { plans[it.floorPlanId]?.locationName },
            utilization = utilization(r.id),
        )
    }

    fun floorPlans(): List<FloorPlan> = plans.values.sortedBy { it.id }

    /**
     * Tiles of plan [floorPlanId] as saved in site [siteId]'s copy. A plan saved in two copies (it
     * moved site) has its own tiles in each: they are never mixed.
     */
    fun tiles(siteId: Long, floorPlanId: Long): List<FloorPlanTile> =
        bySite[siteId]?.tiles.orEmpty().filter { it.floorPlanId == floorPlanId }.sortedBy { it.id }

    /** Tiles of the plan copy [floorPlans] lists (the most recently synced one). */
    fun tiles(floorPlanId: Long): List<FloorPlanTile> = plans[floorPlanId]?.let { tiles(it.siteId, floorPlanId) }.orEmpty()

    fun unplacedCount(siteId: Long, roleSlug: String): Int = devices.values.count {
        it.siteId == siteId && it.role.slug == roleSlug && it.rackId == null &&
            tileFor(TileTarget.DeviceTarget(it.id)) == null
    }

    /** The search rules of [LocalStore.searchDevices], over these snapshots. */
    fun search(query: String, filters: DeviceFilters, limit: Int, offset: Int): Page<DeviceListItem> {
        require(limit > 0 && offset >= 0) { "limit must be > 0 and offset >= 0" }
        val q = query.trim().lowercase()
        if (q.isEmpty() && filters.isEmpty) return Page(emptyList(), 0, hasMore = false)
        val matches = devices.values
            .filter { filters.roleId == null || it.role.id == filters.roleId }
            .filter { filters.siteId == null || it.siteId == filters.siteId }
            .filter { d ->
                q.isEmpty() ||
                    d.name.lowercase().contains(q) ||
                    d.assetTag?.lowercase()?.contains(q) == true ||
                    d.primaryIp?.contains(q) == true ||
                    ips[d.id].orEmpty().any { it.contains(q) }
            }
            .sortedWith(compareBy({ it.name.lowercase() }, { it.id }))
        val page = matches.drop(offset).take(limit)
        return Page(page.map(::listItem), total = matches.size, hasMore = offset + page.size < matches.size)
    }
}
