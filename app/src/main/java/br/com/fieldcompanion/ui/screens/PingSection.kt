package br.com.fieldcompanion.ui.screens

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.PingState
import br.com.fieldcompanion.data.PingTracker
import br.com.fieldcompanion.data.model.DeviceDetail
import br.com.fieldcompanion.data.model.DeviceIp
import br.com.fieldcompanion.data.model.PingOutcome
import br.com.fieldcompanion.ui.Load
import br.com.fieldcompanion.ui.LocalRepository
import br.com.fieldcompanion.ui.components.ButtonStyle
import br.com.fieldcompanion.ui.components.FieldButton
import br.com.fieldcompanion.ui.components.NoteRow
import br.com.fieldcompanion.ui.components.OfflineNote
import br.com.fieldcompanion.ui.components.fieldCard
import br.com.fieldcompanion.ui.formatSync
import br.com.fieldcompanion.ui.theme.Field
import br.com.fieldcompanion.ui.userMessage
import java.util.Locale

/**
 * On-demand ping (RFC §9): one Ping button per IP, online only. The ping is sent by the NetBox server
 * or its jump host, not by the phone, and the wording never says a device is down.
 */
@Composable
internal fun PingSection(detail: DeviceDetail, online: Boolean, pings: PingTracker, ipLoad: Load<List<DeviceIp>>) {
    val repo = LocalRepository.current
    val available by repo.pingAvailable.collectAsState()
    val states by pings.states.collectAsState()
    val c = Field.colors
    val resources = LocalContext.current.resources
    // Primary first. The repository marks it by NetBox's primary IP id only, never by address
    // (the same address can exist in two VRFs).
    val ips = (ipLoad as? Load.Ready)?.value
        ?.sortedWith(compareByDescending<DeviceIp> { it.isPrimary }.thenBy { it.address }.thenBy { it.id })

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.ping_title), style = Field.type.section, color = c.fg)
        Text(stringResource(R.string.ping_source), style = Field.type.small.copy(fontWeight = FontWeight.Normal), color = c.muted)
        when {
            !online -> {
                detail.device.primaryIp?.let { IpRow(it, enabled = false, state = null, onPing = {}) }
                OfflineNote(stringResource(R.string.ping_offline), Icons.Filled.CloudOff)
            }
            !available -> NoteRow(stringResource(R.string.ping_not_supported))
            ipLoad is Load.Loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), color = c.accent, strokeWidth = 2.dp)
                Text(stringResource(R.string.ping_loading_ips), style = Field.type.small, color = c.muted)
            }
            ips == null -> NoteRow(stringResource(R.string.ping_ips_unavailable)) // the IP list failed
            ips.isEmpty() -> NoteRow(stringResource(R.string.ping_no_ips))
            else -> {
                val contexts = pingIpContexts(resources, ips)
                ips.forEach { ip ->
                    val state = states[ip.id]
                    val address = if (ip.isPrimary) stringResource(R.string.ping_primary, ip.address) else ip.address
                    IpRow(address, contexts[ip.id], enabled = state != PingState.Running, state = state) {
                        pings.ping(ip.id)
                    }
                }
            }
        }
    }
}

/** Routing context is needed only when two rows present the same host address. */
internal fun pingIpContexts(resources: Resources, ips: List<DeviceIp>): Map<Long, String> = buildMap {
    for (repeated in ips.groupBy { it.address }.values) {
        if (repeated.size < 2) continue
        val sameVrf = repeated.groupBy { it.vrf?.id }
        for (ip in repeated) {
            val context = ip.vrf?.let { resources.getString(R.string.ping_vrf, it.name, it.id) }
                ?: resources.getString(R.string.ping_global_vrf)
            put(ip.id, if (sameVrf.getValue(ip.vrf?.id).size > 1) {
                resources.getString(R.string.ping_vrf_ip_id, context, ip.id)
            } else context)
        }
    }
}

@Composable
private fun IpRow(address: String, routingContext: String? = null, enabled: Boolean, state: PingState?, onPing: () -> Unit) {
    val c = Field.colors
    Column(Modifier.fillMaxWidth().fieldCard().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(address, style = Field.type.mono, color = c.fg)
                routingContext?.let { Text(it, style = Field.type.caption, color = c.muted) }
            }
            if (state == PingState.Running) {
                CircularProgressIndicator(Modifier.size(18.dp), color = c.accent, strokeWidth = 2.dp)
                Text(stringResource(R.string.ping_running), style = Field.type.small, color = c.muted)
            } else {
                val target = if (routingContext == null) address else "$address, $routingContext"
                val label = stringResource(R.string.ping_button_for_ip, target)
                FieldButton(
                    stringResource(R.string.ping_button), onPing,
                    modifier = Modifier.semantics { contentDescription = label },
                    icon = Icons.Filled.NetworkPing, style = ButtonStyle.Secondary, enabled = enabled,
                )
            }
        }
        if (state is PingState.Shown) {
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                PingText(state)
            }
        }
    }
}

@Composable
private fun PingText(state: PingState.Shown) {
    val c = Field.colors
    val locale = LocalConfiguration.current.locales[0]
    when (val o = state.outcome) {
        is PingOutcome.Done -> {
            val r = o.result
            val ms = r.responseTimeMs
            Text(
                if (r.answered && ms != null) stringResource(R.string.ping_answered_ms, formatMs(ms, locale))
                else if (r.answered) stringResource(R.string.ping_answered)
                else stringResource(R.string.ping_no_response),
                style = Field.type.bodyStrong, color = if (r.answered) c.ok else c.accent,
            )
            if (!r.answered) Text(stringResource(R.string.ping_no_response_hint), style = Field.type.caption, color = c.muted)
            Text(stringResource(R.string.ping_checked, formatSync(r.checkedAtMillis ?: state.receivedAtMillis)), style = Field.type.caption, color = c.muted)
        }
        PingOutcome.NoPermission -> Text(stringResource(R.string.ping_no_permission), style = Field.type.small, color = c.accent)
        PingOutcome.IpNotFound -> Text(stringResource(R.string.ping_ip_not_found), style = Field.type.small, color = c.accent)
        PingOutcome.NotSupported -> Text(stringResource(R.string.ping_not_supported), style = Field.type.small, color = c.accent)
        PingOutcome.PingerUnavailable -> Text(stringResource(R.string.ping_pinger_unavailable), style = Field.type.small, color = c.accent)
        PingOutcome.Busy -> Text(stringResource(R.string.ping_busy), style = Field.type.small, color = c.accent)
        is PingOutcome.Failed -> Text(o.error.userMessage(), style = Field.type.small, color = c.accent)
    }
}

private fun formatMs(ms: Double, locale: Locale): String =
    String.format(locale, if (ms < 10) "%.1f" else "%.0f", ms)
