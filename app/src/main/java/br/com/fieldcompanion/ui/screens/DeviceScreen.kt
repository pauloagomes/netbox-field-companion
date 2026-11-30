package br.com.fieldcompanion.ui.screens

import br.com.fieldcompanion.data.model.DeviceIp
import br.com.fieldcompanion.data.PingTracker
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.model.PhotoObject
import br.com.fieldcompanion.data.model.PhotoTarget
import br.com.fieldcompanion.ui.photos.PhotoSection
import br.com.fieldcompanion.ui.photos.photoItems
import br.com.fieldcompanion.ui.photos.rememberPhotoSection
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.fieldcompanion.data.model.DeviceDetail
import br.com.fieldcompanion.data.model.Interface
import br.com.fieldcompanion.data.model.MapRef
import br.com.fieldcompanion.ui.Load
import br.com.fieldcompanion.ui.LoadingRow
import br.com.fieldcompanion.ui.LocalMessenger
import br.com.fieldcompanion.ui.LocalRepository
import br.com.fieldcompanion.ui.components.ButtonRow
import br.com.fieldcompanion.ui.components.ButtonStyle
import br.com.fieldcompanion.ui.components.EmptyState
import br.com.fieldcompanion.ui.components.Eyebrow
import br.com.fieldcompanion.ui.components.FieldButton
import br.com.fieldcompanion.ui.components.NoteRow
import br.com.fieldcompanion.ui.components.RadiusLg
import br.com.fieldcompanion.ui.components.RadiusMd
import br.com.fieldcompanion.ui.components.dashedBorder
import br.com.fieldcompanion.ui.components.fieldCard
import br.com.fieldcompanion.ui.rememberLoad
import br.com.fieldcompanion.ui.theme.Field
import br.com.fieldcompanion.ui.faceLabel
import br.com.fieldcompanion.ui.uLabel

/** RFC 6.3 — Device details: location, rack/map shortcuts, work list, interfaces and their cables. */
@Composable
internal fun DeviceScreen(
    deviceId: Long,
    pings: PingTracker,
    onOpenRack: (rackId: Long, highlightDeviceId: Long) -> Unit,
    onOpenMap: (MapRef) -> Unit,
    onTrace: (port: Interface) -> Unit,
) {
    val repo = LocalRepository.current
    val online by repo.isOnline.collectAsState()
    val downloads by repo.downloads.collectAsState()
    val work by repo.workList.collectAsState()
    val detail by rememberLoad(deviceId, online, downloads) { repo.deviceDetail(deviceId) }
    // The IPs for ping load on their own, next to the detail: the detail shows as soon as it is
    // ready, and a reload of it (downloads changed) neither waits for nor reloads the IPs.
    val ips by rememberLoad(deviceId, online) { if (online) repo.deviceIps(deviceId) else emptyList() }

    val photoDetail = (detail as? Load.Ready)?.value
    val photos = rememberPhotoSection(
        photoDetail?.device?.id?.let { PhotoTarget(PhotoObject.DEVICE, it) },
        photoDetail?.photoInventory,
    )

    when (val r = detail) {
        Load.Loading -> LoadingRow()
        is Load.Failed -> Box(Modifier.padding(16.dp)) { EmptyState(r.message) }
        is Load.Ready -> {
            val d = r.value
            if (d == null) {
                Box(Modifier.padding(16.dp)) { EmptyState(stringResource(R.string.device_not_downloaded)) }
            } else {
                DeviceContent(d, online, photos, inWorkList = work.any { it.deviceId == deviceId }, pings, ips, onOpenRack, onOpenMap, onTrace)
            }
        }
    }
}

@Composable
private fun DeviceContent(
    detail: DeviceDetail,
    online: Boolean,
    photos: PhotoSection?,
    inWorkList: Boolean,
    pings: PingTracker,
    ips: Load<List<DeviceIp>>,
    onOpenRack: (Long, Long) -> Unit,
    onOpenMap: (MapRef) -> Unit,
    onTrace: (Interface) -> Unit,
) {
    val repo = LocalRepository.current
    val messenger = LocalMessenger.current
    val c = Field.colors
    val d = detail.device

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(d.name, style = Field.type.title, color = c.fg)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.clip(CircleShape).background(c.surface2).padding(horizontal = 10.dp, vertical = 4.dp)) {
                        Text(d.role.name, style = Field.type.small.copy(fontWeight = FontWeight.SemiBold), color = c.soft)
                    }
                    Text(listOfNotNull(d.primaryIp, d.assetTag).joinToString(" · "), style = Field.type.mono.copy(fontSize = Field.type.small.fontSize), color = c.muted)
                }
            }
        }
        item { LocationCard(detail, online) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val alreadyText = stringResource(R.string.work_already_added, d.name)
                val addedText = stringResource(R.string.work_added, d.name)
                val rackId = d.rackId
                if (rackId != null || detail.mapRef != null) {
                    ButtonRow {
                        if (rackId != null) FieldButton(stringResource(R.string.view_rack), { onOpenRack(rackId, d.id) }, Modifier.weight(1f), Icons.Filled.Dns)
                        detail.mapRef?.let { ref -> FieldButton(stringResource(R.string.view_on_map), { onOpenMap(ref) }, Modifier.weight(1f), Icons.Filled.Map) }
                    }
                }
                if (inWorkList) {
                    FieldButton(stringResource(R.string.work_added_button), { messenger.show(alreadyText, null) }, Modifier.fillMaxWidth(), Icons.Filled.Check, ButtonStyle.Added)
                } else {
                    FieldButton(stringResource(R.string.work_add_button), {
                        repo.addToWorkList(detail.item); messenger.show(addedText, null)
                    }, Modifier.fillMaxWidth(), Icons.Filled.Add, ButtonStyle.Primary)
                }
            }
        }
        item { PingSection(detail, online, pings, ips) }
        val ifaces = detail.interfaces
        when {
            ifaces == null -> item {
                NoteRow(stringResource(R.string.device_ports_need_netbox), Icons.Filled.LinkOff)
            }
            ifaces.isEmpty() -> item { NoteRow(stringResource(R.string.device_no_ports), dashed = true) }
            else -> {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                        Text(stringResource(R.string.device_interfaces), style = Field.type.section, color = c.fg)
                        Text(stringResource(R.string.device_ports_documented, ifaces.count { it.isDocumented }, ifaces.size), style = Field.type.small.copy(fontWeight = FontWeight.Normal), color = c.muted)
                    }
                }
                // Names repeat across interfaces and front/rear ports, so the key is kind + id.
                items(ifaces, key = { "${it.kind}:${it.id}" }) { i -> InterfaceRow(i) { onTrace(i) } }
            }
        }
        photoItems(photos)
    }
}

@Composable
private fun LocationCard(detail: DeviceDetail, online: Boolean) {
    val c = Field.colors
    val d = detail.device
    val rackName = detail.item.rackName
    when {
        rackName != null -> Row(
            Modifier.fillMaxWidth().fieldCard(shape = RadiusLg).padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            MiniRack()
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Eyebrow(stringResource(R.string.device_location))
                Text(rackName, style = Field.type.big, color = c.fg)
                Text(
                    if (d.uHeight > 1) stringResource(R.string.device_units_size_face, d.uLabel(), d.uHeight, d.faceLabel())
                    else stringResource(R.string.device_units_face, d.uLabel(), d.faceLabel()), style = Field.type.emphasis, color = c.accent)
                Text(stringResource(R.string.device_site_area, detail.item.siteName, detail.mapLocationName ?: detail.siteArea), style = Field.type.small.copy(fontWeight = FontWeight.Normal), color = c.muted)
            }
        }
        detail.mapRef != null -> Row(
            Modifier.fillMaxWidth().fieldCard(shape = RadiusLg).padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(Icons.Filled.Place, contentDescription = null, tint = c.ap, modifier = Modifier.size(28.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Eyebrow(stringResource(R.string.device_location))
                Text(detail.mapLocationName ?: detail.item.siteName, style = Field.type.big, color = c.fg)
                Text(stringResource(R.string.device_on_plan), style = Field.type.emphasis, color = c.ap)
                Text(stringResource(R.string.device_on_plan_hint, detail.item.siteName), style = Field.type.small.copy(fontWeight = FontWeight.Normal), color = c.muted)
            }
        }
        else -> Row(
            Modifier.fillMaxWidth().clip(RadiusLg).background(c.warnBg).dashedBorder(c.warnLine, 16.dp).padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(Icons.Filled.WarningAmber, contentDescription = null, tint = c.accent, modifier = Modifier.size(24.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Eyebrow(stringResource(R.string.device_location))
                Text(stringResource(if (online) R.string.location_not_documented else R.string.location_not_documented_offline), style = Field.type.emphasis, color = c.accent)
                Text(stringResource(R.string.device_no_location_hint, detail.item.siteName), style = Field.type.small.copy(fontWeight = FontWeight.Normal), color = c.muted)
            }
        }
    }
}

/** Small rack glyph with the device's slot highlighted. Decorative. */
@Composable
private fun MiniRack() {
    val c = Field.colors
    Column(
        Modifier.width(44.dp).clip(RoundedCornerShape(6.dp)).background(c.bg).border(1.dp, c.line, RoundedCornerShape(6.dp)).padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        repeat(8) { i ->
            val color = when (i) { 2 -> c.accent; 4, 5 -> c.line2; else -> c.line }
            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(1.dp)).background(color))
        }
    }
}

@Composable
private fun InterfaceRow(i: Interface, onTrace: () -> Unit) {
    val c = Field.colors
    if (i.isDocumented) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 66.dp).fieldCard(shape = RadiusMd)
                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.a11y_trace_cable), onClick = onTrace)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(i.name, style = Field.type.monoStrong, color = c.fg, modifier = Modifier.width(74.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(i.peerLabel.orEmpty(), style = Field.type.bodyStrong, color = c.link)
                i.viaLabel?.let { Text(it, style = Field.type.caption, color = c.muted) }
            }
            Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = c.muted, modifier = Modifier.size(20.dp))
        }
    } else {
        // Missing cable data must never read as "port unused" (RFC FR-6).
        Row(
            Modifier.fillMaxWidth().heightIn(min = 66.dp).clip(RadiusMd).background(c.warnBg).dashedBorder(c.warnLine)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(i.name, style = Field.type.monoStrong, color = c.fg, modifier = Modifier.width(74.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.connection_not_documented), style = Field.type.bodyStrong, color = c.accent)
                Text(stringResource(R.string.connection_not_documented_hint), style = Field.type.caption, color = c.muted)
            }
            Icon(Icons.Filled.WarningAmber, contentDescription = null, tint = c.accent, modifier = Modifier.size(20.dp))
        }
    }
}
