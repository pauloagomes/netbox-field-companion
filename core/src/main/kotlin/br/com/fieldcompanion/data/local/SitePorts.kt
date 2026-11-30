package br.com.fieldcompanion.data.local

import br.com.fieldcompanion.data.model.Interface
import br.com.fieldcompanion.data.model.PortKind

/*
 * The connection part of a full site copy (issue #4): ports, cables with their terminations,
 * front/rear port mappings, every IP of each device and the site's locations. Large sites have tens
 * of thousands of ports, so these rows are written in batches into a staging area ([SiteStaging])
 * and read back one device or one port at a time, never as one object in memory.
 */

/** An interface, front port or rear port of a saved device. Ids are unique within a [kind]. */
data class StoredPort(
    val id: Long,
    val kind: PortKind,
    val deviceId: Long,
    val name: String,
    /** NetBox order within the device and kind (the screen lists them in that order). */
    val sortIndex: Int,
    val cableId: Long? = null,
    /** "A" or "B": which side of [cableId] this port is on. */
    val cableEnd: String? = null,
    /** Same labels as online ([Interface.peerLabel] and [Interface.viaLabel]). */
    val peerLabel: String? = null,
    val viaLabel: String? = null,
) {
    fun toInterface() = Interface(id, kind, name, peerLabel, viaLabel)
}

data class StoredCable(
    val id: Long,
    val label: String?,
    val type: String? = null,
    /** Hex without #, or null. */
    val color: String? = null,
    val length: Double? = null,
    val lengthUnit: String? = null,
    val description: String? = null,
)

/**
 * One end of a cable. [deviceId] and the names are kept even when the device is in another site
 * (not in this copy), so the trace can still name the far end.
 */
data class CableTermination(
    val cableId: Long,
    /** "A" or "B". */
    val end: String,
    /** Null for terminations that aren't ports (circuit terminations, power ports…). */
    val kind: PortKind?,
    val objectId: Long,
    val deviceId: Long?,
    val deviceName: String?,
    val portName: String?,
)

/** NetBox 4.5 port mapping: front port [frontPosition] ↔ rear port [rearPortId] at [rearPosition]. */
data class PortMapping(
    val frontPortId: Long,
    val frontPosition: Int,
    val rearPortId: Long,
    val rearPosition: Int,
)

/** A NetBox location of the site; [parentId] builds the hierarchy (null at the top). */
data class SiteLocation(val id: Long, val name: String, val parentId: Long? = null)

/** An IP address assigned to one of the device's interfaces. [address] keeps the prefix length. */
data class SiteIpAddress(
    val id: Long,
    val deviceId: Long,
    val interfaceId: Long?,
    val address: String,
    val vrfId: Long? = null,
    val vrfName: String? = null,
    val dnsName: String? = null,
)

/**
 * A site copy being written. Rows go to a staging area that no read sees; [commit] then swaps the
 * whole copy in one transaction (the previous copy and its sync time stay until then). [abort], a
 * failure, a cancellation or a killed process leave the previous copy as it was; leftover staging
 * rows are deleted by the next download or start-up.
 */
interface SiteStaging {
    suspend fun addPorts(rows: List<StoredPort>)
    suspend fun addCables(cables: List<StoredCable>, terminations: List<CableTermination>)
    suspend fun addPortMappings(rows: List<PortMapping>)
    suspend fun addIpAddresses(rows: List<SiteIpAddress>)

    /**
     * The staged IPs also become the copy's search IPs ([SiteSnapshot.searchIps]), so the download
     * doesn't keep them in memory.
     *
     * Validates [snapshot] and the staged rows together (every port on a device of the copy, every
     * mapping between ports of the copy) and swaps them in atomically. Throws, keeping the previous
     * copy, if anything does not fit.
     */
    suspend fun commit(snapshot: SiteSnapshot)

    suspend fun abort()
}

/** Thrown by [SiteStaging.commit] when the staged rows don't fit the snapshot. */
class InconsistentSiteCopy(message: String) : IllegalArgumentException(message)

/** Point reads of a saved copy's connections, used by the offline device detail and trace. */
interface SiteConnections {
    /** Interfaces, then front ports, then rear ports of [deviceId], each in NetBox order. */
    suspend fun devicePorts(siteId: Long, deviceId: Long): List<StoredPort>
    suspend fun port(siteId: Long, kind: PortKind, id: Long): StoredPort?
    suspend fun cable(siteId: Long, cableId: Long): StoredCable?
    suspend fun terminations(siteId: Long, cableId: Long): List<CableTermination>
    suspend fun mappingsOfFront(siteId: Long, frontPortId: Long): List<PortMapping>
    suspend fun mappingsOfRear(siteId: Long, rearPortId: Long): List<PortMapping>
    suspend fun deviceAddresses(siteId: Long, deviceId: Long): List<SiteIpAddress>

    /**
     * True when the copy was saved with its connections (a full download). Copies saved before
     * that have no ports at all; the screen then asks for a refresh instead of showing none.
     */
    suspend fun hasConnections(siteId: Long): Boolean
}
