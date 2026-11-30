package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.FieldError
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/*
 * The parts of the NetBox 4.5 and netbox-map 0.12 REST responses the app reads. Every class ignores
 * unknown fields, and optional fields have defaults, so newer servers keep working.
 *
 * Sources (NetBox v4.5.0): dcim/api/serializers_/devices.py, devicetypes.py, racks.py, sites.py,
 * roles.py, cables.py, device_components.py; ipam/api/serializers_/ip.py; dcim/api/views.py
 * (PathEndpointMixin.trace, PassThroughPortMixin.paths). netbox-map 0.12: api/serializers.py.
 */

internal val netBoxJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

/** Decodes [element] or fails with [FieldError.Server]: an unreadable answer is a server problem. */
internal fun <T> decodeOrServer(serializer: KSerializer<T>, element: JsonElement): T = try {
    netBoxJson.decodeFromJsonElement(serializer, element)
} catch (_: SerializationException) {
    throw FieldError.Server()
} catch (_: IllegalArgumentException) {
    throw FieldError.Server()
}

/** DRF limit/offset envelope (`count`, `next`, `previous`, `results`). */
@Serializable
internal data class PageDto(val count: Int, val results: List<JsonElement>)

/** Brief nested object (`id`, `display`, `name`, `slug`…). */
@Serializable
internal data class RefDto(
    val id: Long,
    val name: String? = null,
    val display: String? = null,
    val slug: String? = null,
) {
    val label: String get() = name ?: display ?: "#$id"
}

/** Brief IP address (`id`, `address`, `family`…). `address` has the prefix length: `192.0.2.1/24`. */
@Serializable
internal data class IpRefDto(val id: Long, val address: String)

@Serializable
internal data class DeviceDto(
    val id: Long,
    val name: String? = null,
    val display: String? = null,
    val role: RefDto? = null,
    @SerialName("device_type") val deviceType: RefDto? = null,
    val site: RefDto,
    val rack: RefDto? = null,
    /** Decimal: `12.0`, or `12.5` for half-U mounting. */
    val position: Double? = null,
    /** ChoiceField `{value, label}`, or null when not documented. */
    val face: JsonElement? = null,
    @SerialName("primary_ip") val primaryIp: IpRefDto? = null,
    @SerialName("asset_tag") val assetTag: String? = null,
    val serial: String? = null,
    val tenant: RefDto? = null,
    /** Brief nested location: NetBox 4.5 sends no parent here, so the stamp shows its name only. */
    val location: RefDto? = null,
) {
    val label: String get() = name ?: display ?: "Device $id"
}

/** `u_height` lives on the device type (decimal), never on the device. */
@Serializable
internal data class DeviceTypeDto(val id: Long, @SerialName("u_height") val uHeight: Double = 1.0)

@Serializable
internal data class SiteDto(
    val id: Long,
    val name: String,
    val description: String? = null,
    val facility: String? = null,
    @SerialName("physical_address") val physicalAddress: String? = null,
)

/** A site in the catalog (`dcim/sites/?fields=`), with its region and group. */
@Serializable
internal data class CatalogSiteDto(
    val id: Long,
    val name: String,
    val description: String? = null,
    val facility: String? = null,
    @SerialName("physical_address") val physicalAddress: String? = null,
    val region: RefDto? = null,
    val group: RefDto? = null,
)

@Serializable
internal data class RegionDto(val id: Long, val name: String, val parent: RefDto? = null)

@Serializable
internal data class RackDto(
    val id: Long,
    val name: String,
    val site: RefDto,
    @SerialName("u_height") val uHeight: Double = 42.0,
    @SerialName("asset_tag") val assetTag: String? = null,
    val serial: String? = null,
    val tenant: RefDto? = null,
    /** Brief nested location: NetBox 4.5 sends no parent here, so the stamp shows its name only. */
    val location: RefDto? = null,
)

@Serializable
internal data class RoleDto(val id: Long, val slug: String, val name: String)

/** Brief port (interface, front or rear port) as nested in IPs, link peers and traces. */
@Serializable
internal data class PortRefDto(
    val id: Long,
    val name: String? = null,
    val display: String? = null,
    val device: RefDto? = null,
) {
    val label: String get() = name ?: display ?: "#$id"
}

@Serializable
internal data class IpAddressDto(
    val id: Long,
    val address: String,
    val vrf: RefDto? = null,
    @SerialName("dns_name") val dnsName: String? = null,
    @SerialName("assigned_object_type") val assignedObjectType: String? = null,
    @SerialName("assigned_object") val assignedObject: PortRefDto? = null,
)

/** Interface, front port or rear port. Only interfaces have `connected_endpoints`. */
@Serializable
internal data class PortDto(
    val id: Long,
    val name: String,
    val device: RefDto? = null,
    val cable: RefDto? = null,
    /** "A" or "B" (NetBox 4.x), the side of [cable] this port is on. */
    @SerialName("cable_end") val cableEnd: String? = null,
    @SerialName("link_peers") val linkPeers: List<PortRefDto> = emptyList(),
    @SerialName("link_peers_type") val linkPeersType: String? = null,
    @SerialName("connected_endpoints") val connectedEndpoints: List<PortRefDto>? = null,
    /** Front ports, NetBox 4.5: the rear port positions this front port maps to. */
    @SerialName("rear_ports") val rearPorts: List<FrontPortMappingDto> = emptyList(),
)

/** NetBox 4.5 `FrontPortMappingSerializer`: `position` is the front port's own position. */
@Serializable
internal data class FrontPortMappingDto(
    val position: Int = 1,
    @SerialName("rear_port") val rearPort: Long,
    @SerialName("rear_port_position") val rearPortPosition: Int = 1,
)

@Serializable
internal data class LocationDto(val id: Long, val name: String, val site: RefDto? = null, val parent: RefDto? = null)

/** A cable with both ends (`GenericObjectSerializer`: type, id and the nested object). */
@Serializable
internal data class FullCableDto(
    val id: Long,
    val label: String? = null,
    val type: String? = null,
    val color: String? = null,
    val length: Double? = null,
    @SerialName("length_unit") val lengthUnit: JsonElement? = null,
    val description: String? = null,
    @SerialName("a_terminations") val aTerminations: List<TerminationDto> = emptyList(),
    @SerialName("b_terminations") val bTerminations: List<TerminationDto> = emptyList(),
)

@Serializable
internal data class TerminationDto(
    @SerialName("object_type") val objectType: String,
    @SerialName("object_id") val objectId: Long,
    @SerialName("object") val obj: PortRefDto? = null,
)

/** `TracedCableSerializer` in a trace; brief cable (no colour or length) in a pass-through path. */
@Serializable
internal data class CableDto(
    val id: Long,
    val label: String? = null,
    val color: String? = null,
    val type: String? = null,
    val length: Double? = null,
    @SerialName("length_unit") val lengthUnit: JsonElement? = null,
    val description: String? = null,
)

@Serializable
internal data class CablePathDto(
    val id: Long,
    /** One list per hop, alternating terminations and cables, from the path's origin. */
    val path: List<List<JsonObject>> = emptyList(),
    @SerialName("is_active") val isActive: Boolean = false,
    @SerialName("is_complete") val isComplete: Boolean = false,
)

/* ---------- netbox-map ---------- */

@Serializable
internal data class FloorPlanDto(
    val id: Long,
    val site: RefDto,
    val location: RefDto? = null,
    val name: String,
    @SerialName("grid_width") val gridWidth: Int = 0,
    @SerialName("grid_height") val gridHeight: Int = 0,
    @SerialName("tile_size") val tileSize: Int = 0,
    /** File URL, absolute or relative to the NetBox host; null when there is no image. */
    @SerialName("background_image") val backgroundImage: String? = null,
)

@Serializable
internal data class TileDto(
    val id: Long,
    val floorplan: RefDto,
    @SerialName("x_position") val x: Int = 0,
    @SerialName("y_position") val y: Int = 0,
    val width: Int = 1,
    val height: Int = 1,
    val label: String? = null,
    @SerialName("tile_type") val tileType: String? = null,
    /** Plain string from the model choices; `{value, label}` is accepted too. */
    val status: JsonElement? = null,
    val orientation: Int = 0,
    @SerialName("assigned_object_type") val assignedObjectType: String? = null,
    @SerialName("assigned_object_id") val assignedObjectId: Long? = null,
    @SerialName("assigned_object") val assignedObject: PortRefDto? = null,
    @SerialName("linked_floorplan") val linkedFloorPlan: RefDto? = null,
    val utilization: Double? = null,
)

/** `"front"`, or `{"value": "front", "label": "Front"}`; null and `""` give null. */
internal fun choiceValue(element: JsonElement?): String? = when (element) {
    null, JsonNull -> null
    is JsonPrimitive -> element.contentOrNull
    is JsonObject -> (element["value"] as? JsonPrimitive)?.contentOrNull
    else -> null
}?.takeIf { it.isNotBlank() }

internal fun choiceLabel(element: JsonElement?): String? = when (element) {
    is JsonObject -> (element["label"] as? JsonPrimitive)?.contentOrNull
    else -> choiceValue(element)
}?.takeIf { it.isNotBlank() }

internal fun <T> listSerializer(serializer: KSerializer<T>): KSerializer<List<T>> = ListSerializer(serializer)

@Serializable
internal data class ImageAttachmentDto(
    val id: Long,
    @SerialName("object_type") val objectType: String,
    @SerialName("object_id") val objectId: Long,
    val name: String,
    val image: String,
    @SerialName("image_width") val imageWidth: Int? = null,
    @SerialName("image_height") val imageHeight: Int? = null,
)
