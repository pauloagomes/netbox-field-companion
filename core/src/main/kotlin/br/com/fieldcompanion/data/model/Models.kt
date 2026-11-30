package br.com.fieldcompanion.data.model

/*
 * UI models. They mirror the NetBox (dcim) and netbox-map objects the app reads, trimmed to what
 * the screens show. The NetBox client maps API responses into these; screens never see raw JSON.
 */

data class Site(
    val id: Long,
    val name: String,
    /** Free-text description of where the equipment lives (e.g. "1st floor comms room"). */
    val area: String,
)

data class Rack(
    val id: Long,
    val name: String,
    val siteId: Long,
    val uHeight: Int,
    /** NetBox location (`location`), when documented. */
    val locationId: Long? = null,
)

enum class RackFace { FRONT, REAR }

/**
 * NetBox device role (`dcim.devicerole`), e.g. Router, Switch, Access point. This is what the
 * technician filters by; the hardware model (`device_type`) is a different NetBox object.
 */
data class DeviceRole(
    val id: Long,
    /** NetBox slug, e.g. "access-point". Stable across renames; use it in code, not [name]. */
    val slug: String,
    val name: String,
)

data class Device(
    val id: Long,
    val name: String,
    /** NetBox device role (`role`), e.g. Router, Switch, Access point. */
    val role: DeviceRole,
    val siteId: Long,
    val rackId: Long?,
    /** Lowest rack unit the device occupies (NetBox `position`). Null when not racked. */
    val position: Int?,
    val uHeight: Int = 1,
    val face: RackFace? = RackFace.FRONT,
    val primaryIp: String?,
    val assetTag: String?,
    /** NetBox location (`location`), when documented. Its hierarchy is in the site copy. */
    val locationId: Long? = null,
)

/**
 * Which NetBox object a port is. Each has its own trace endpoint:
 * `GET /api/dcim/{apiPath}/{id}/trace/`.
 */
enum class PortKind(val apiPath: String) {
    INTERFACE("interfaces"),
    FRONT_PORT("front-ports"),
    REAR_PORT("rear-ports"),
}

/** One interface (or front/rear port) and the far end of its documented cable, if any. */
data class Interface(
    /** NetBox id of the interface, front port or rear port (ids are only unique within a [kind]). */
    val id: Long,
    val kind: PortKind,
    val name: String,
    /** "SW-CORE-01 · Gi1/0/48". Null means NetBox has no cable for this port. */
    val peerLabel: String?,
    /** "via PP-A-03 port 12 · cable C-0412". */
    val viaLabel: String?,
) {
    val isDocumented: Boolean get() = peerLabel != null
}

/** A documented cable path, as returned by NetBox's interface `trace` endpoint. */
sealed interface TraceStep {
    data class Endpoint(
        val device: Device,
        val rackName: String?,
        val port: String,
        val isStart: Boolean,
        /** The path splits here (a front port mapped to several rear positions); only the first is shown. */
        val branchesAfter: Boolean = false,
    ) : TraceStep

    data class Cable(
        val label: String,
        val description: String,
        /** Cable colour from NetBox (`color`, hex without #), used to draw the wire. */
        val colorHex: String?,
        /** The cable ends on several ports at its far side; only the first branch is shown. */
        val branchesAfter: Boolean = false,
    ) : TraceStep
}

/** A device with the names the list and location views need, resolved once by the repository. */
data class DeviceListItem(
    val device: Device,
    val siteName: String,
    val rackName: String?,
    /** Set when the device has its own tile on a floor plan (APs and other un-racked devices). */
    val floorPlanName: String?,
)

/** One page of results. [total] counts every match, not just this page. */
data class Page<T>(
    val items: List<T>,
    val total: Int,
    val hasMore: Boolean,
)

/** Optional filters for [br.com.fieldcompanion.data.FieldRepository.searchDevices]. Null means "any". */
data class DeviceFilters(
    /** [DeviceRole.id]; NetBox `role_id`. */
    val roleId: Long? = null,
    val siteId: Long? = null,
) {
    val isEmpty: Boolean get() = roleId == null && siteId == null
}

data class DeviceDetail(
    val item: DeviceListItem,
    val siteArea: String,
    /** Plan tile for the device itself or, for racked devices, for its rack. */
    val mapRef: MapRef?,
    /** NetBox location of that plan, e.g. "2nd floor". */
    val mapLocationName: String?,
    /**
     * The device's ports. Offline they come from the site's full copy; null when offline with a copy
     * saved before full downloads (the screen then says connections need NetBox).
     */
    val interfaces: List<Interface>?,
    val photoInventory: PhotoInventory? = null,
) {
    val device: Device get() = item.device
}

data class RackDetail(
    val rack: Rack,
    val siteName: String,
    val siteArea: String,
    val devices: List<Device>,
    val mapRef: MapRef?,
    val mapLocationName: String?,
    val utilization: Double,
    val photoInventory: PhotoInventory? = null,
)

/* ---------- netbox-map ---------- */

/** netbox-map `FloorPlan`. Grid of [gridWidth] × [gridHeight] tiles, each [tileSize] px. */
data class FloorPlan(
    val id: Long,
    val siteId: Long,
    /** Name of the NetBox `location` the plan belongs to, e.g. "2nd floor". */
    val locationName: String?,
    val name: String,
    val gridWidth: Int,
    val gridHeight: Int,
    val tileSize: Int,
    val background: PlanBackground?,
) {
    /** Plan width in pixels; 0 when the grid or tile size is out of range ([Geometry]). */
    val widthPx: Int get() = Geometry.planPx(gridWidth, tileSize)
    val heightPx: Int get() = Geometry.planPx(gridHeight, tileSize)

    /**
     * False when the grid or tile size is zero, negative or beyond [Geometry]'s limits: nothing is
     * drawn. Checked by the canvas, so a corrupt saved copy can't stall it either.
     */
    val hasSize: Boolean get() = widthPx > 0 && heightPx > 0

    /** Scale that makes the plan fit [viewWidth] pixels; null when the plan has no size. */
    fun fitScale(viewWidth: Float): Float? = if (hasSize && viewWidth > 0f) viewWidth / widthPx else null
}

/** What is drawn behind the tiles. */
sealed interface PlanBackground {
    /** netbox-map `background_image`: a URL online, a local file path once downloaded. Scaled to the grid. */
    data class Image(val source: String) : PlanBackground

    /** Simple room outlines in plan pixels. Used by the sample data in place of a blueprint image. */
    data class Sketch(val rooms: List<Room>) : PlanBackground

    data class Room(val label: String, val x: Int, val y: Int, val w: Int, val h: Int, val corridor: Boolean = false)
}

/** netbox-map tile types the app understands. Unknown slugs (custom marker types) map to [OTHER]. */
enum class TileType(val slug: String, val label: String) {
    RACK("rack", "Rack"),
    AP("ap", "Access point"),
    DROP("drop", "Wall drop"),
    FLOORPLAN_LINK("floorplan_link", "Floor plan link"),
    CAMERA("camera", "Camera"),
    PRINTER("printer", "Printer"),
    SWITCH("switch", "Switch"),
    UPS("ups", "UPS"),
    WALL("wall", "Wall"),
    DOOR("door", "Door"),
    COOLING("cooling", "Cooling"),
    POWER("power", "Power"),
    AISLE("aisle", "Aisle"),
    COLUMN("column", "Column"),
    OTHER("", "Marker");

    /** Structural tiles are drawn but cannot be selected. */
    val isStructural: Boolean get() = this in setOf(WALL, DOOR, COOLING, POWER, AISLE, COLUMN)

    companion object {
        fun fromSlug(slug: String): TileType = entries.firstOrNull { it.slug == slug } ?: OTHER
    }
}

enum class TileStatus { ACTIVE, PLANNED, DECOMMISSIONED }

/** What a tile's `assigned_object` points at. */
sealed interface TileTarget {
    data class RackTarget(val rackId: Long) : TileTarget
    data class DeviceTarget(val deviceId: Long) : TileTarget
    /** `dcim.frontport`: a wall drop patched to a patch-panel port. */
    data class FrontPortTarget(val deviceId: Long, val portName: String) : TileTarget
}

/** netbox-map `FloorPlanTile`. Positions and sizes are in grid cells. */
data class FloorPlanTile(
    val id: Long,
    val floorPlanId: Long,
    val type: TileType,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val label: String,
    val status: TileStatus,
    val orientation: Int,
    val target: TileTarget?,
    /** `assigned_object.display` from the API (rack or device name). */
    val assignedDisplay: String?,
    val linkedFloorPlanId: Long?,
    /** netbox-map `utilization` (percent), present on rack tiles. */
    val utilization: Double?,
) {
    /** Same precedence as netbox-map: a custom label overrides the assigned object's name. */
    val title: String get() = label.ifBlank { assignedDisplay ?: type.label }
}

/** Where a device or rack appears on a plan. */
data class MapRef(val floorPlanId: Long, val tileId: Long)

/* ---------- local-only state ---------- */

/**
 * One entry of the personal work list. [snapshot] is copied when the device is added, so the entry
 * stays readable even when the device's site download is later removed (RFC FR-13).
 */
data class WorkItem(
    val deviceId: Long,
    val checked: Boolean,
    val snapshot: WorkItemSnapshot,
)

/** What the work list remembers about a device, as it was when it was added. */
data class WorkItemSnapshot(
    val deviceName: String,
    val siteId: Long,
    val siteName: String,
    val rackName: String?,
    /** Lowest rack unit (NetBox `position`); null when not racked. */
    val position: Int?,
    val uHeight: Int,
) {
    companion object {
        fun of(item: DeviceListItem) = WorkItemSnapshot(
            deviceName = item.device.name,
            siteId = item.device.siteId,
            siteName = item.siteName,
            rackName = item.rackName,
            position = item.device.position,
            uHeight = item.device.uHeight,
        )
    }
}

/** A site saved for offline use. [syncedAtMillis] is the last *complete* download. */
data class SiteDownload(
    val siteId: Long,
    val syncedAtMillis: Long,
)

enum class DownloadState { IDLE, DOWNLOADING }

/** Outcome of a [br.com.fieldcompanion.data.FieldRepository.startDownload]. */
sealed interface DownloadEvent {
    val siteId: Long

    /** The new copy replaced the old one. */
    data class Completed(override val siteId: Long, val syncedAtMillis: Long) : DownloadEvent

    /** Nothing was replaced: the previous copy (if any) and its sync time are still in place. */
    data class Failed(override val siteId: Long, val error: br.com.fieldcompanion.data.FieldError) : DownloadEvent

    /** Stopped by [br.com.fieldcompanion.data.FieldRepository.cancelDownload]; the previous copy stays. */
    data class Cancelled(override val siteId: Long) : DownloadEvent

    /**
     * Not started, or stopped before the swap: the phone's [freeBytes] are below [neededBytes]
     * (see DownloadSpace), or the free space can't be read ([freeSpaceKnown] false, [freeBytes] 0).
     * The previous copy stays.
     */
    data class NotEnoughSpace(
        override val siteId: Long,
        val neededBytes: Long,
        val freeBytes: Long,
        val freeSpaceKnown: Boolean = true,
    ) : DownloadEvent
}
