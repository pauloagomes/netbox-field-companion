package br.com.fieldcompanion.data.local

import br.com.fieldcompanion.data.model.Device
import br.com.fieldcompanion.data.model.DeviceRole
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.model.TraceStep
import kotlin.math.floor

/** Cable text shared by the online and offline trace, so both read the same. */
object TraceText {
    private val HEX_COLOR = Regex("[0-9A-Fa-f]{6}")

    fun cable(id: Long, label: String?, type: String?, length: Double?, lengthUnit: String?, description: String?, color: String?) =
        TraceStep.Cable(
            label = "Cable ${label?.takeIf { it.isNotBlank() } ?: "#$id"}",
            description = listOfNotNull(
                type?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() },
                length?.let { "${formatLength(it)} ${lengthUnit.orEmpty()}".trim() },
                description?.takeIf { it.isNotBlank() },
            ).joinToString(" · "),
            colorHex = color?.takeIf { it.matches(HEX_COLOR) },
        )

    fun formatLength(v: Double) = if (v == floor(v)) v.toLong().toString() else v.toString()
}

/**
 * Follows a cable path through a saved copy, like NetBox's trace: port, cable, far port, and
 * through patch panels from a front port to its rear port (and back, by position). A trace from a
 * front or rear port starts at an interface at one end of the path, as NetBox's `paths/` does:
 * both directions are followed through every pass-through port (front↔rear inside a panel,
 * rear↔rear over a cable) to the interfaces at the ends, and the one with the lower id is the
 * origin, so every port of the path gives the same answer. (NetBox keeps the origin it created the
 * path from; offline it is not known, so a fixed rule is used.)
 * It stops at an end without a cable, at a port outside the copy (named from the cable's
 * termination), at a loop, or after [MAX_HOPS]. Where the path splits (a cable with several far
 * ends, a front port with several rear positions), the first branch is followed and the step is
 * marked ([TraceStep.Cable.branchesAfter], [TraceStep.Endpoint.branchesAfter]).
 */
class OfflineTrace(
    private val connections: SiteConnections,
    private val siteId: Long,
    /** Device and rack name of a device in the copy; null for one outside it. */
    private val deviceOf: (Long) -> Pair<Device, String?>?,
) {
    suspend fun trace(kind: PortKind, portId: Long): List<TraceStep> {
        val start = connections.port(siteId, kind, portId) ?: return emptyList()
        if (kind == PortKind.INTERFACE) return walk(start).steps
        val (origin, route) = originOf(start) ?: return walk(start).steps
        // From the origin, take at every split the branch that leads back to the port asked for.
        val result = walk(origin, prefer = route + start.key)
        // Should the rebuilt path still miss it, the port asked for is the origin.
        return if (start.key in result.visited) result.steps else walk(start).steps
    }

    private val StoredPort.key get() = kind to id

    /**
     * For a pass-through port: the interface at one end of its path and the ports on the way to it.
     * Both directions are followed through the chain of pass-through ports; the lower-id interface
     * found is the origin (NetBox's own origin is not known offline; the rule is fixed so every port
     * of a linear chain gives the same path).
     */
    private suspend fun originOf(port: StoredPort): Pair<StoredPort, Set<Pair<PortKind, Long>>>? =
        listOfNotNull(interfaceToward(port, viaCable = true), interfaceToward(port, viaCable = false))
            .minByOrNull { it.first.id }

    /**
     * Walks from [from] — first over its cable ([viaCable]) or first across its own mapping —
     * alternating cable and pass-through mapping, until an interface. Null when the path ends
     * without one (an open port, a port outside the copy) or loops.
     */
    private suspend fun interfaceToward(from: StoredPort, viaCable: Boolean): Pair<StoredPort, Set<Pair<PortKind, Long>>>? {
        var port = from
        var overCable = viaCable
        var position: Int? = null
        val visited = mutableSetOf(port.kind to port.id)
        repeat(MAX_HOPS) {
            val next = if (overCable) {
                val far = farEnd(port) ?: return null
                connections.port(siteId, far.kind ?: return null, far.objectId) ?: return null
            } else {
                when (port.kind) {
                    PortKind.FRONT_PORT -> connections.mappingsOfFront(siteId, port.id).firstOrNull()?.let { m ->
                        position = m.rearPosition
                        connections.port(siteId, PortKind.REAR_PORT, m.rearPortId)
                    }
                    PortKind.REAR_PORT -> {
                        val mappings = connections.mappingsOfRear(siteId, port.id)
                        val m = mappings.firstOrNull { it.rearPosition == (position ?: 1) } ?: mappings.firstOrNull()
                        position = null
                        m?.let { connections.port(siteId, PortKind.FRONT_PORT, it.frontPortId) }
                    }
                    PortKind.INTERFACE -> port
                } ?: return null
            }
            if (next.kind == PortKind.INTERFACE) return next to visited
            if (!visited.add(next.kind to next.id)) return null // a loop in the data
            port = next
            overCable = !overCable
        }
        return null
    }

    private suspend fun farEnd(port: StoredPort): CableTermination? {
        val cableId = port.cableId ?: return null
        return connections.terminations(siteId, cableId)
            .firstOrNull { it.end != port.cableEnd && it.kind != null }
    }

    /** A walked path and every port it passed. */
    private class Walk(val steps: List<TraceStep>, val visited: Set<Pair<PortKind, Long>>)

    /** From [origin]; at a split, the branch through a port in [prefer] if any, else the first. */
    private suspend fun walk(origin: StoredPort, prefer: Set<Pair<PortKind, Long>> = emptySet()): Walk {
        val steps = mutableListOf<TraceStep>()
        val visited = mutableSetOf<Pair<PortKind, Long>>()
        val done = { Walk(steps, visited) }
        var current = origin
        var position: Int? = null
        var first = true
        repeat(MAX_HOPS) {
            if (!visited.add(current.kind to current.id)) return done()
            val names = mutableListOf(current.name)
            var exit = current
            var splits = false
            when (current.kind) {
                PortKind.FRONT_PORT -> connections.mappingsOfFront(siteId, current.id).also { splits = it.size > 1 }
                    .let { all -> all.firstOrNull { (PortKind.REAR_PORT to it.rearPortId) in prefer } ?: all.firstOrNull() }?.let { m ->
                    connections.port(siteId, PortKind.REAR_PORT, m.rearPortId)?.let { rear ->
                        names += rear.name
                        exit = rear
                        position = m.rearPosition
                        visited += rear.kind to rear.id
                    }
                }
                PortKind.REAR_PORT -> if (current !== origin) {
                    val mappings = connections.mappingsOfRear(siteId, current.id)
                    val byPosition = mappings.filter { it.rearPosition == (position ?: 1) }
                    // Without a known position, several front ports are several paths: the first is shown.
                    splits = byPosition.size > 1 || (byPosition.isEmpty() && mappings.size > 1)
                    val candidates = byPosition.ifEmpty { mappings }
                    val m = candidates.firstOrNull { (PortKind.FRONT_PORT to it.frontPortId) in prefer } ?: candidates.firstOrNull()
                    m?.let { connections.port(siteId, PortKind.FRONT_PORT, it.frontPortId) }?.let { front ->
                        names += front.name
                        exit = front
                        position = null
                        visited += front.kind to front.id
                    }
                }
                PortKind.INTERFACE -> Unit
            }
            steps += endpoint(current.deviceId, null, names, first)?.copy(branchesAfter = splits) ?: return done()
            first = false
            if (current !== origin && exit === current && current.kind == PortKind.INTERFACE) return done() // reached the far end
            val cableId = exit.cableId ?: return done()
            val cable = connections.cable(siteId, cableId) ?: return done()
            val farEnds = connections.terminations(siteId, cableId).filter { it.end != exit.cableEnd && it.kind != null }
            val far = farEnds.firstOrNull { (it.kind!! to it.objectId) in prefer } ?: farEnds.firstOrNull()
            steps += TraceText.cable(cable.id, cable.label, cable.type, cable.length, cable.lengthUnit, cable.description, cable.color)
                .copy(branchesAfter = farEnds.size > 1)
            if (far == null) return done()
            val next = connections.port(siteId, far.kind!!, far.objectId)
            if (next == null) {
                // Outside this copy: named from the cable, and the path ends here.
                endpoint(far.deviceId, far.deviceName, listOfNotNull(far.portName), false)?.let(steps::add)
                return done()
            }
            current = next
        }
        return done()
    }

    private fun endpoint(deviceId: Long?, fallbackName: String?, ports: List<String>, isStart: Boolean): TraceStep.Endpoint? {
        val known = deviceId?.let(deviceOf)
        val device = known?.first ?: Device(
            id = deviceId ?: 0, name = fallbackName ?: return null, role = OUTSIDE_ROLE, siteId = 0,
            rackId = null, position = null, uHeight = 0, face = null, primaryIp = null, assetTag = null,
        )
        return TraceStep.Endpoint(device, known?.second, ports.joinToString(" → "), isStart)
    }

    companion object {
        /** A real path has a handful of hops; this stops a loop the data might contain. */
        const val MAX_HOPS = 64
        private val OUTSIDE_ROLE = DeviceRole(0, "", "Other site")
    }
}
