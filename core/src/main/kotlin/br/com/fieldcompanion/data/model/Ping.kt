package br.com.fieldcompanion.data.model

import br.com.fieldcompanion.data.FieldError

/**
 * An IP address of a device as NetBox lists it (`ipam/ip-addresses`), with the id the ping needs.
 * Online only: it is not part of the offline copy.
 */
data class DeviceIp(
    /** NetBox `ipam.IPAddress` id (what `ping-now` takes), not the address. */
    val id: Long,
    /** Host part, e.g. `192.0.2.10`. */
    val address: String,
    val isPrimary: Boolean,
    /** Null for the global routing table. */
    val vrf: Vrf? = null,
) {
    data class Vrf(val id: Long, val name: String)
}

/**
 * What the netbox-ping plugin reported for one on-demand ping (RFC §9). The ping is sent by the
 * NetBox server or its jump host, not by the phone, and a missing answer is not "device down":
 * routing, filtering or ICMP policy can stop it too. Never saved in the offline copy.
 */
data class PingResult(
    /** True when the checking location got an answer. */
    val answered: Boolean,
    /** Round trip in milliseconds; null without an answer. */
    val responseTimeMs: Double?,
    /** When the server checked (`last_checked`), in epoch milliseconds; null if it didn't say. */
    val checkedAtMillis: Long?,
)

/** Outcome of [br.com.fieldcompanion.data.FieldRepository.ping]. Each has its own text on screen. */
sealed interface PingOutcome {
    /** HTTP 200: the server pinged; [result] may still be "no answer". */
    data class Done(val result: PingResult) : PingOutcome

    /** HTTP 403: the token or its user may not ping (e.g. a read-only token). */
    data object NoPermission : PingOutcome

    /** HTTP 404 for this IP: it no longer exists, or this user can't see it. */
    data object IpNotFound : PingOutcome

    /** netbox-ping, or its `ping-now` route, is not installed on this NetBox (other 404, 405). */
    data object NotSupported : PingOutcome

    /** HTTP 503: the jump host didn't answer and the plugin doesn't fall back to local pings. */
    data object PingerUnavailable : PingOutcome

    /** Not sent: the session already has its maximum of pings running (they can take 60 s each). */
    data object Busy : PingOutcome

    /** Offline, timeout, rejected token (401), or any other error. */
    data class Failed(val error: FieldError) : PingOutcome
}
