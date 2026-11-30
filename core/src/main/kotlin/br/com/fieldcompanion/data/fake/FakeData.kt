package br.com.fieldcompanion.data.fake

import br.com.fieldcompanion.data.local.SiteSnapshot
import br.com.fieldcompanion.data.model.Device
import br.com.fieldcompanion.data.model.DeviceRole
import br.com.fieldcompanion.data.model.FloorPlan
import br.com.fieldcompanion.data.model.FloorPlanTile
import br.com.fieldcompanion.data.model.PlanBackground
import br.com.fieldcompanion.data.model.PlanBackground.Room
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.model.Rack
import br.com.fieldcompanion.data.model.Site
import br.com.fieldcompanion.data.model.SiteCounts
import br.com.fieldcompanion.data.model.SiteRegion
import br.com.fieldcompanion.data.model.TileStatus
import br.com.fieldcompanion.data.model.TileTarget
import br.com.fieldcompanion.data.model.TileType

/** Sample inventory used by the UI build. Same data as the clickable HTML prototype. */
internal object FakeData {

    const val HQ = 1L
    const val BRANCH = 2L
    const val WAREHOUSE = 3L

    val sites = listOf(
        Site(HQ, "HQ", "1st floor comms room"),
        Site(BRANCH, "Downtown Branch", "Ground floor IT closet"),
        Site(WAREHOUSE, "Warehouse", "Loading dock cabinet"),
    )

    /* Catalog only (issue #4): NetBox sites with nothing documented yet; they download empty. */
    val catalogOnlySites = listOf(
        Site(4, "DC-East", "Data hall 1"),
        Site(5, "DC-West", "Data hall 2"),
        Site(6, "Branch North", "Back office closet"),
    )

    /** Every site the sample NetBox lists, ordered by name like `dcim/sites/?ordering=name`. */
    val catalogSites: List<Site> get() = (sites + catalogOnlySites).sortedWith(compareBy({ it.name }, { it.id }))

    val regions = listOf(
        SiteRegion(31, "North"),
        SiteRegion(32, "South"),
        SiteRegion(33, "North-East", parentId = 31),
    )

    /** Site id → region id. */
    val siteRegions: Map<Long, Long> = mapOf(HQ to 31, BRANCH to 33, WAREHOUSE to 32, 4L to 31, 5L to 32, 6L to 33)

    /** Region [regionId] and every region below it. */
    fun regionAndChildren(regionId: Long): Set<Long> {
        val out = mutableSetOf(regionId)
        while (true) {
            val more = regions.filter { it.parentId in out && it.id !in out }.map { it.id }
            if (more.isEmpty()) return out
            out += more
        }
    }

    /** What the sample NetBox would count for a full download of [siteId] (`count` of each list). */
    fun counts(siteId: Long): SiteCounts {
        val siteDevices = devices.filter { it.siteId == siteId }
        val ports = siteDevices.flatMap { interfaces[it.id].orEmpty() }
        val cables = ports.flatMap { it.path.orEmpty() }.filterIsInstance<FakeStep.Wire>().map { it.label }.toSet()
        val plans = floorPlans.filter { it.siteId == siteId }
        return SiteCounts(
            devices = siteDevices.size,
            racks = racks.count { it.siteId == siteId },
            interfaces = ports.count { it.kind == PortKind.INTERFACE },
            frontPorts = ports.count { it.kind == PortKind.FRONT_PORT },
            rearPorts = ports.count { it.kind == PortKind.REAR_PORT },
            cables = cables.size,
            ipAddresses = siteDevices.count { it.primaryIp != null } + extraIps.filterKeys { id -> siteDevices.any { it.id == id } }.values.sumOf { it.size },
            locations = plans.mapNotNull { it.locationName }.distinct().size,
            floorPlans = plans.size,
            tiles = tiles.count { t -> plans.any { it.id == t.plan } },
        )
    }

    const val CR01 = 11L
    const val CR02 = 12L
    const val DB02 = 13L
    const val WHA = 14L

    val racks = listOf(
        Rack(CR01, "Core Rack 01", HQ, 42),
        Rack(CR02, "Core Rack 02", HQ, 42),
        Rack(DB02, "Rack 02", BRANCH, 24),
        Rack(WHA, "Rack A", WAREHOUSE, 12),
    )

    /* NetBox device roles (dcim.devicerole). */
    val ROUTER = DeviceRole(21, "router", "Router")
    val SWITCH = DeviceRole(22, "switch", "Switch")
    val SERVER = DeviceRole(23, "server", "Server")
    val CABLE_MANAGER = DeviceRole(24, "cable-manager", "Cable manager")
    val PATCH_PANEL = DeviceRole(25, "patch-panel", "Patch panel")
    val ONT_ROLE = DeviceRole(26, "ont", "ONT")
    val FIREWALL = DeviceRole(27, "firewall", "Firewall")
    val ACCESS_POINT = DeviceRole(28, "access-point", "Access point")
    val roles = listOf(ROUTER, SWITCH, SERVER, CABLE_MANAGER, PATCH_PANEL, ONT_ROLE, FIREWALL, ACCESS_POINT)

    const val R100 = 100L
    const val SWC1 = 101L
    const val SWC2 = 102L
    const val SRV1 = 103L
    const val CM1 = 104L
    const val PPA3 = 105L
    const val PPA2 = 106L
    const val PPA1 = 107L
    const val ONT = 108L
    const val FW1 = 109L
    const val AP1 = 110L
    const val AP2 = 111L
    const val AP3 = 112L
    const val AP4 = 113L
    const val AP5 = 114L
    const val APB1 = 115L
    const val FW2 = 116L
    const val SWB1 = 117L
    const val SWW1 = 118L

    val devices = listOf(
        Device(R100, "Router 100", ROUTER, HQ, CR01, 40, primaryIp = "10.20.1.1", assetTag = "PAT-004512"),
        Device(SWC1, "SW-CORE-01", SWITCH, HQ, CR01, 36, primaryIp = "10.20.1.2", assetTag = "PAT-004513"),
        Device(SWC2, "SW-CORE-02", SWITCH, HQ, CR01, 38, primaryIp = "10.20.1.3", assetTag = "PAT-004514"),
        Device(SRV1, "SRV-VIRT-01", SERVER, HQ, CR01, 32, uHeight = 2, primaryIp = "10.20.1.20", assetTag = "PAT-004601"),
        Device(CM1, "Cable manager", CABLE_MANAGER, HQ, CR01, 24, primaryIp = null, assetTag = null),
        Device(PPA3, "PP-A-03", PATCH_PANEL, HQ, CR01, 20, primaryIp = null, assetTag = "PAT-004620"),
        Device(PPA2, "PP-A-02", PATCH_PANEL, HQ, CR01, 19, primaryIp = null, assetTag = "PAT-004619"),
        Device(PPA1, "PP-A-01", PATCH_PANEL, HQ, CR01, 18, primaryIp = null, assetTag = "PAT-004618"),
        Device(ONT, "ONT-ISP", ONT_ROLE, HQ, CR02, 30, primaryIp = null, assetTag = "ISP-OWNED"),
        Device(FW1, "FW-EDGE-01", FIREWALL, HQ, CR02, 22, primaryIp = "10.20.1.254", assetTag = "PAT-004700"),
        Device(AP1, "AP-1FLOOR-01", ACCESS_POINT, HQ, null, null, face = null, primaryIp = "10.20.1.41", assetTag = "PAT-005201"),
        Device(AP2, "AP-1FLOOR-02", ACCESS_POINT, HQ, null, null, face = null, primaryIp = "10.20.1.42", assetTag = "PAT-005202"),
        Device(AP3, "AP-2FLOOR-03", ACCESS_POINT, HQ, null, null, face = null, primaryIp = "10.20.1.43", assetTag = "PAT-005203"),
        Device(AP4, "AP-2FLOOR-04", ACCESS_POINT, HQ, null, null, face = null, primaryIp = "10.20.1.45", assetTag = "PAT-005210"),
        Device(AP5, "AP-2FLOOR-05", ACCESS_POINT, HQ, null, null, face = null, primaryIp = "10.20.1.46", assetTag = "PAT-005211"),
        Device(APB1, "AP-BR-01", ACCESS_POINT, BRANCH, null, null, face = null, primaryIp = "10.30.0.41", assetTag = "PAT-007740"),
        Device(FW2, "FW-EDGE-02", FIREWALL, BRANCH, DB02, 14, primaryIp = "10.30.0.254", assetTag = "PAT-007731"),
        Device(SWB1, "SW-BR-01", SWITCH, BRANCH, DB02, 12, primaryIp = "10.30.0.2", assetTag = "PAT-007732"),
        Device(SWW1, "SW-WH-01", SWITCH, WAREHOUSE, WHA, 10, primaryIp = "10.40.0.2", assetTag = "PAT-008100"),
    )

    /** Interface rows: name, peer, via. Peer null = not documented. */
    data class FakeIface(
        val name: String, val peer: String? = null, val via: String? = null, val path: List<FakeStep>? = null,
        val kind: PortKind = PortKind.INTERFACE,
    )

    /** Sample port id: unique per device and position, like a NetBox primary key. */
    fun portId(deviceId: Long, index: Int): Long = deviceId * 1000 + index + 1

    /** Looks up a port by its [portId] and [kind]; null when either does not match. */
    fun port(portId: Long, kind: PortKind): FakeIface? {
        val list = interfaces[portId / 1000] ?: return null
        return list.getOrNull((portId % 1000).toInt() - 1)?.takeIf { it.kind == kind }
    }

    sealed interface FakeStep {
        data class Node(val deviceId: Long, val port: String) : FakeStep
        data class Wire(val label: String, val desc: String, val color: String) : FakeStep
    }

    private val traceR100 = listOf(
        FakeStep.Node(R100, "Gi0/0"), FakeStep.Wire("Cable C-0412", "Cat6 blue · 2 m", "60A5FA"),
        FakeStep.Node(PPA3, "Port 12 · rear → front"), FakeStep.Wire("Cable C-0388", "Cat6 blue · 1 m", "60A5FA"),
        FakeStep.Node(SWC1, "Gi1/0/48"),
    )

    val interfaces: Map<Long, List<FakeIface>> = mapOf(
        R100 to listOf(
            FakeIface("Gi0/0", "SW-CORE-01 · Gi1/0/48", "via PP-A-03 port 12 · cable C-0412", traceR100),
            FakeIface("Gi0/1", "ONT-ISP · LAN1", "Direct · cable C-0390", listOf(
                FakeStep.Node(R100, "Gi0/1"), FakeStep.Wire("Cable C-0390", "Cat6 yellow · 3 m", "FFB020"), FakeStep.Node(ONT, "LAN1"))),
            FakeIface("Gi0/2"), FakeIface("Gi0/3"),
        ),
        SWC1 to listOf(
            FakeIface("Gi1/0/1", "SRV-VIRT-01 · eth0", "Direct · cable C-0401", listOf(
                FakeStep.Node(SWC1, "Gi1/0/1"), FakeStep.Wire("Cable C-0401", "Cat6 grey · 1 m", "A3ADBA"), FakeStep.Node(SRV1, "eth0"))),
            FakeIface("Gi1/0/2", "AP-1FLOOR-01 · eth0", "via PP-A-01 port 4 · cable C-0511", listOf(
                FakeStep.Node(SWC1, "Gi1/0/2"), FakeStep.Wire("Cable C-0511", "Cat6 blue · 1 m", "60A5FA"),
                FakeStep.Node(PPA1, "Port 4 · front → rear"), FakeStep.Wire("Cable C-0510", "Cat6 white · 25 m, ceiling run", "CDD5DF"),
                FakeStep.Node(AP1, "eth0"))),
            FakeIface("Gi1/0/48", "Router 100 · Gi0/0", "via PP-A-03 port 12 · cable C-0388", traceR100.reversed()),
        ),
        SWC2 to listOf(FakeIface("Gi1/0/1"), FakeIface("Gi1/0/2")),
        SRV1 to listOf(
            FakeIface("eth0", "SW-CORE-01 · Gi1/0/1", "Direct · cable C-0401", listOf(
                FakeStep.Node(SRV1, "eth0"), FakeStep.Wire("Cable C-0401", "Cat6 grey · 1 m", "A3ADBA"), FakeStep.Node(SWC1, "Gi1/0/1"))),
            FakeIface("eth1"), FakeIface("iDRAC"),
        ),
        PPA3 to listOf(FakeIface("Port 12", "Router 100 ↔ SW-CORE-01", "Rear C-0412 · front C-0388", traceR100, PortKind.FRONT_PORT)),
        ONT to listOf(FakeIface("LAN1", "Router 100 · Gi0/1", "Direct · cable C-0390", listOf(
            FakeStep.Node(ONT, "LAN1"), FakeStep.Wire("Cable C-0390", "Cat6 yellow · 3 m", "FFB020"), FakeStep.Node(R100, "Gi0/1")))),
        FW1 to listOf(FakeIface("port1"), FakeIface("port2")),
        AP1 to listOf(FakeIface("eth0", "SW-CORE-01 · Gi1/0/2", "via PP-A-01 port 4 · cable C-0510", listOf(
            FakeStep.Node(AP1, "eth0"), FakeStep.Wire("Cable C-0510", "Cat6 white · 25 m, ceiling run", "CDD5DF"),
            FakeStep.Node(PPA1, "Port 4 · rear → front"), FakeStep.Wire("Cable C-0511", "Cat6 blue · 1 m", "60A5FA"),
            FakeStep.Node(SWC1, "Gi1/0/2")))),
        AP2 to listOf(FakeIface("eth0")), AP3 to listOf(FakeIface("eth0")), AP4 to listOf(FakeIface("eth0")),
        AP5 to listOf(FakeIface("eth0")), APB1 to listOf(FakeIface("eth0")),
        FW2 to listOf(FakeIface("port1", "SW-BR-01 · Gi0/24", "Direct · cable D-0102", listOf(
            FakeStep.Node(FW2, "port1"), FakeStep.Wire("Cable D-0102", "Cat6 blue · 1 m", "60A5FA"), FakeStep.Node(SWB1, "Gi0/24"))),
            FakeIface("port2")),
        SWB1 to listOf(FakeIface("Gi0/24", "FW-EDGE-02 · port1", "Direct · cable D-0102", listOf(
            FakeStep.Node(SWB1, "Gi0/24"), FakeStep.Wire("Cable D-0102", "Cat6 blue · 1 m", "60A5FA"), FakeStep.Node(FW2, "port1")))),
        SWW1 to listOf(FakeIface("Gi0/1")),
    )

    /* ---------- netbox-map ---------- */

    const val PLAN_HQ1 = 201L
    const val PLAN_HQ2 = 202L
    const val PLAN_DB0 = 203L

    /** Stand-in for each plan's background image: rooms in plan pixels (x, y, w, h). */
    private val rooms: Map<Long, List<Room>> = mapOf(
        PLAN_HQ1 to listOf(
            Room("Reception", 20, 20, 150, 120), Room("Comms room", 180, 20, 200, 120),
            Room("Corridor", 20, 150, 360, 50, corridor = true), Room("Open office", 20, 210, 240, 290),
            Room("Meeting room A", 270, 210, 110, 140), Room("Storage", 270, 360, 110, 140),
        ),
        PLAN_HQ2 to listOf(
            Room("Open office", 20, 20, 250, 300), Room("Meeting room B", 280, 20, 100, 140),
            Room("Meeting room C", 280, 170, 100, 150), Room("Corridor", 20, 330, 360, 50, corridor = true),
            Room("Kitchen", 20, 390, 180, 110), Room("Print room", 210, 390, 170, 110),
        ),
        PLAN_DB0 to listOf(
            Room("Shop floor", 20, 20, 360, 320), Room("IT closet", 20, 350, 150, 150), Room("Back office", 180, 350, 200, 150),
        ),
    )

    val floorPlans = listOf(
        FloorPlan(PLAN_HQ1, HQ, "1st floor", "1st floor", 20, 26, 20, PlanBackground.Sketch(rooms.getValue(PLAN_HQ1))),
        FloorPlan(PLAN_HQ2, HQ, "2nd floor", "2nd floor", 20, 26, 20, PlanBackground.Sketch(rooms.getValue(PLAN_HQ2))),
        FloorPlan(PLAN_DB0, BRANCH, "Ground floor", "Ground floor", 20, 26, 20, PlanBackground.Sketch(rooms.getValue(PLAN_DB0))),
    )

    data class FakeTile(
        val id: Long, val plan: Long, val type: TileType, val x: Int, val y: Int, val w: Int, val h: Int,
        val label: String = "", val status: TileStatus = TileStatus.ACTIVE, val target: TileTarget? = null,
        val link: Long? = null,
    )

    val tiles = listOf(
        FakeTile(301, PLAN_HQ1, TileType.RACK, 10, 3, 4, 2, target = TileTarget.RackTarget(CR01)),
        FakeTile(302, PLAN_HQ1, TileType.RACK, 14, 3, 4, 2, target = TileTarget.RackTarget(CR02)),
        FakeTile(303, PLAN_HQ1, TileType.COOLING, 10, 5, 3, 1, label = "CRAC-1"),
        FakeTile(304, PLAN_HQ1, TileType.DOOR, 15, 6, 2, 1),
        FakeTile(305, PLAN_HQ1, TileType.AP, 5, 16, 1, 1, target = TileTarget.DeviceTarget(AP1)),
        FakeTile(306, PLAN_HQ1, TileType.AP, 16, 14, 1, 1, target = TileTarget.DeviceTarget(AP2)),
        FakeTile(307, PLAN_HQ1, TileType.DROP, 1, 13, 1, 1, label = "D-1A-07", target = TileTarget.FrontPortTarget(PPA1, "Port 7")),
        FakeTile(308, PLAN_HQ1, TileType.DROP, 18, 12, 1, 1, label = "D-1M-02", target = TileTarget.FrontPortTarget(PPA1, "Port 9")),
        FakeTile(309, PLAN_HQ1, TileType.FLOORPLAN_LINK, 1, 8, 2, 2, label = "Stairs", link = PLAN_HQ2),
        FakeTile(311, PLAN_HQ2, TileType.AP, 4, 5, 1, 1, target = TileTarget.DeviceTarget(AP3)),
        FakeTile(312, PLAN_HQ2, TileType.AP, 10, 12, 1, 1, target = TileTarget.DeviceTarget(AP4)),
        FakeTile(313, PLAN_HQ2, TileType.AP, 15, 4, 1, 1, label = "AP-2FLOOR-06", status = TileStatus.PLANNED),
        FakeTile(314, PLAN_HQ2, TileType.FLOORPLAN_LINK, 1, 16, 2, 2, label = "Stairs", link = PLAN_HQ1),
        FakeTile(315, PLAN_HQ2, TileType.PRINTER, 12, 21, 1, 1, label = "PRN-2F-01"),
        FakeTile(321, PLAN_DB0, TileType.RACK, 2, 20, 4, 2, target = TileTarget.RackTarget(DB02)),
        FakeTile(322, PLAN_DB0, TileType.AP, 10, 8, 1, 1, target = TileTarget.DeviceTarget(APB1)),
        FakeTile(323, PLAN_DB0, TileType.DROP, 17, 2, 1, 1, label = "D-SF-01", target = TileTarget.FrontPortTarget(SWB1, "Gi0/5")),
    )

    /** Extra IPs assigned to a device besides its primary IP (NetBox ipam), searched offline too. */
    val extraIps: Map<Long, List<String>> = mapOf(
        SRV1 to listOf("10.20.9.20"), // iDRAC
        FW1 to listOf("203.0.113.10"),
    )

    private fun utilization(rackId: Long): Double {
        val r = racks.first { it.id == rackId }
        val used = devices.filter { it.rackId == rackId }.sumOf { it.uHeight }
        return Math.round(used * 1000.0 / r.uHeight) / 10.0
    }

    private fun FakeTile.toTile() = FloorPlanTile(
        id = id, floorPlanId = plan, type = type,
        x = x, y = y, width = w, height = h,
        label = label, status = status, orientation = 0,
        target = target,
        assignedDisplay = when (val tg = target) {
            is TileTarget.RackTarget -> racks.first { it.id == tg.rackId }.name
            is TileTarget.DeviceTarget -> devices.first { it.id == tg.deviceId }.name
            is TileTarget.FrontPortTarget -> "${devices.first { it.id == tg.deviceId }.name} · ${tg.portName}"
            null -> null
        },
        linkedFloorPlanId = link,
        utilization = (target as? TileTarget.RackTarget)?.let { utilization(it.rackId) },
    )

    /** What downloading [siteId] from the sample "NetBox" produces. */
    fun snapshot(siteId: Long, syncedAtMillis: Long): SiteSnapshot {
        val siteDevices = devices.filter { it.siteId == siteId }
        val plans = floorPlans.filter { it.siteId == siteId }
        return SiteSnapshot(
            site = catalogSites.first { it.id == siteId },
            syncedAtMillis = syncedAtMillis,
            devices = siteDevices,
            searchIps = extraIps.filterKeys { id -> siteDevices.any { it.id == id } },
            racks = racks.filter { it.siteId == siteId },
            floorPlans = plans,
            tiles = tiles.filter { t -> plans.any { it.id == t.plan } }.map { it.toTile() },
        )
    }
}
