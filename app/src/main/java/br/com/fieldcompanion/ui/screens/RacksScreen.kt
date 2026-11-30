package br.com.fieldcompanion.ui.screens

import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.model.PhotoObject
import br.com.fieldcompanion.data.model.PhotoTarget
import br.com.fieldcompanion.ui.photos.PhotoSection
import br.com.fieldcompanion.ui.photos.photoItems
import br.com.fieldcompanion.ui.photos.rememberPhotoSection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Map
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.fieldcompanion.data.model.Device
import br.com.fieldcompanion.data.model.ElevationBlock
import br.com.fieldcompanion.data.model.MapRef
import br.com.fieldcompanion.data.model.rackElevation
import br.com.fieldcompanion.data.model.RackDetail
import br.com.fieldcompanion.ui.Load
import br.com.fieldcompanion.ui.LoadingRow
import br.com.fieldcompanion.ui.LocalRepository
import br.com.fieldcompanion.ui.components.EmptyState
import br.com.fieldcompanion.ui.components.Eyebrow
import br.com.fieldcompanion.ui.components.FieldButton
import br.com.fieldcompanion.ui.components.ListRow
import br.com.fieldcompanion.ui.components.NoteRow
import br.com.fieldcompanion.ui.components.ScreenTitle
import br.com.fieldcompanion.ui.components.SearchField
import br.com.fieldcompanion.ui.components.TypeBadge
import br.com.fieldcompanion.ui.components.fieldCard
import br.com.fieldcompanion.ui.formatSync
import br.com.fieldcompanion.ui.rememberLoad
import br.com.fieldcompanion.ui.theme.Field
import br.com.fieldcompanion.ui.uLabel

/** RFC 6.2 — Browse racks by site; download a site for offline use (FR-10). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RacksScreen(onOpenRack: (Long) -> Unit, onOpenOfflineSites: () -> Unit) {
    val repo = LocalRepository.current
    val online by repo.isOnline.collectAsState()
    val downloads by repo.downloads.collectAsState()
    val sites by rememberLoad(online, downloads) { repo.availableSites() }
    var selectedSite by rememberSaveable { mutableStateOf<Long?>(null) }
    var query by rememberSaveable { mutableStateOf("") }

    val siteList = (sites as? Load.Ready)?.value.orEmpty()
    val siteId = selectedSite?.takeIf { id -> siteList.any { it.id == id } } ?: siteList.firstOrNull()?.id
    val racks by rememberLoad(siteId, online, downloads) { siteId?.let { repo.racks(it) }.orEmpty() }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { ScreenTitle(stringResource(R.string.racks_title)) }
        if (sites is Load.Ready && siteList.isEmpty()) {
            item { EmptyState(stringResource(R.string.racks_offline_no_sites)) }
            return@LazyColumn
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                siteList.forEach { s -> SiteChip(s.name, s.id == siteId) { selectedSite = s.id; query = "" } }
            }
        }
        if (siteId != null) item { DownloadCard(siteId, onOpenOfflineSites) }
        item { SearchField(query, { query = it }, stringResource(R.string.racks_search), Modifier.fillMaxWidth(), mono = false, height = 52.dp) }
        when (val r = racks) {
            Load.Loading -> item { LoadingRow() }
            is Load.Failed -> item { EmptyState(r.message) }
            is Load.Ready -> {
                val list = r.value.filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
                if (list.isEmpty()) item { EmptyState(stringResource(R.string.racks_empty)) }
                items(list, key = { it.id }) { rack ->
                    ListRow(onClick = { onOpenRack(rack.id) }, leading = {
                        TypeBadge("") { Icon(Icons.Filled.Dns, contentDescription = null, tint = Field.colors.accent) }
                    }) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(rack.name, style = Field.type.name, color = Field.colors.fg)
                            Text(stringResource(R.string.rack_height, rack.uHeight), style = Field.type.mono, color = Field.colors.muted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SiteChip(name: String, selected: Boolean, onClick: () -> Unit) {
    val c = Field.colors
    Box(
        Modifier
            .heightIn(min = 44.dp)
            .clip(CircleShape)
            .background(if (selected) c.accentBg else c.surface)
            .border(1.dp, if (selected) c.accent else c.line, CircleShape)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(name, style = Field.type.sub.copy(fontWeight = FontWeight.SemiBold), color = if (selected) c.accentSoft else c.fg) }
}

/** Offline status for the current site. Management opens the same screen as Find and Account. */
@Composable
private fun DownloadCard(siteId: Long, onOpenOfflineSites: () -> Unit) {
    val repo = LocalRepository.current
    val downloads by repo.downloads.collectAsState()
    val busy by repo.downloadsInProgress.collectAsState()
    val saved = downloads[siteId]
    Column(
        Modifier.fillMaxWidth().fieldCard().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(when {
                siteId in busy -> R.string.download_in_progress
                saved != null -> R.string.download_available
                else -> R.string.download_not_on_phone
            }),
            style = Field.type.bodyStrong,
            color = Field.colors.fg,
        )
        if (saved != null) Text(
            stringResource(R.string.synced_at, formatSync(saved.syncedAtMillis)),
            style = Field.type.caption, color = Field.colors.muted,
        )
        OfflineSiteAction(R.string.offline_sites_manage, onClick = onOpenOfflineSites)
    }
}

/** RFC FR-3 — One rack: front elevation, top to bottom, tappable devices. */
@Composable
fun RackScreen(
    rackId: Long, highlightDeviceId: Long?, onOpenDevice: (Long) -> Unit, onOpenMap: (MapRef) -> Unit,
    onOpenOfflineSites: () -> Unit,
) {
    val repo = LocalRepository.current
    val online by repo.isOnline.collectAsState()
    val downloads by repo.downloads.collectAsState()
    val detail by rememberLoad(rackId, online, downloads) { repo.rackDetail(rackId) }

    val photoDetail = (detail as? Load.Ready)?.value
    val photos = rememberPhotoSection(
        photoDetail?.rack?.id?.let { PhotoTarget(PhotoObject.RACK, it) },
        photoDetail?.photoInventory,
    )

    when (val r = detail) {
        Load.Loading -> LoadingRow()
        is Load.Failed -> Box(Modifier.padding(16.dp)) { EmptyState(r.message) }
        is Load.Ready -> r.value?.let { RackContent(it, photos, highlightDeviceId, onOpenDevice, onOpenMap, onOpenOfflineSites) }
            ?: Box(Modifier.padding(16.dp)) { EmptyState(stringResource(R.string.rack_not_downloaded)) }
    }
}

@Composable
private fun RackContent(
    detail: RackDetail, photos: PhotoSection?, highlight: Long?, onOpenDevice: (Long) -> Unit,
    onOpenMap: (MapRef) -> Unit, onOpenOfflineSites: () -> Unit,
) {
    val c = Field.colors
    val r = detail.rack
    val unit = 26.dp
    val gap = 3.dp
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            ScreenTitle(
                r.name,
                stringResource(
                    R.string.rack_summary, detail.siteName, detail.mapLocationName ?: detail.siteArea, r.uHeight,
                    pluralStringResource(R.plurals.device_count, detail.devices.size, detail.devices.size), detail.utilization.toString(),
                ),
            )
        }
        item {
            val ref = detail.mapRef
            if (ref != null) FieldButton(stringResource(R.string.view_on_map), { onOpenMap(ref) }, Modifier.fillMaxWidth(), Icons.Filled.Map)
            else NoteRow(stringResource(R.string.rack_not_on_plan), Icons.Filled.Map)
        }
        item { DownloadCard(r.siteId, onOpenOfflineSites) }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                Eyebrow(stringResource(R.string.rack_front_view))
                Text(stringResource(R.string.rack_runs_shortened), style = Field.type.caption, color = c.muted)
            }
        }
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.sunk).border(1.dp, c.line, RoundedCornerShape(12.dp)).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                val blocks = rackElevation(detail.rack, detail.devices)
                if (blocks.isEmpty()) EmptyState(stringResource(R.string.rack_height_unusable))
                blocks.forEach { b ->
                    when (b) {
                        is ElevationBlock.Occupied -> {
                            val d = b.device
                            val sel = d.id == highlight
                            ElevationRow(d.uLabel(), unit * d.uHeight + gap * (d.uHeight - 1), onClick = { onOpenDevice(d.id) }) {
                                Row(
                                    Modifier.fillMaxSize().clip(RoundedCornerShape(5.dp))
                                        .background(if (sel) c.accent else c.surface2)
                                        .border(1.dp, if (sel) c.accent else c.line2, RoundedCornerShape(5.dp))
                                        .padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(d.name, style = Field.type.small.copy(fontWeight = if (sel) FontWeight.ExtraBold else FontWeight.SemiBold), color = if (sel) c.accentInk else c.fg, modifier = Modifier.weight(1f), maxLines = 1)
                                    Text(d.role.name, style = Field.type.caption, color = if (sel) c.accentInk else c.muted, maxLines = 1)
                                }
                            }
                        }
                        is ElevationBlock.Free -> {
                            val shown = minOf(b.units, 2)
                            val label = if (b.units > 1) stringResource(R.string.rack_units, b.top, b.top - b.units + 1) else stringResource(R.string.rack_unit, b.top)
                            ElevationRow(label, unit * shown + gap * (shown - 1), onClick = null) {
                                Box(
                                    Modifier.fillMaxSize().clip(RoundedCornerShape(5.dp)).border(1.dp, c.line, RoundedCornerShape(5.dp)).padding(horizontal = 10.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) { Text(if (b.units > 1) stringResource(R.string.rack_units_free, b.units) else stringResource(R.string.rack_free), style = Field.type.small.copy(fontWeight = FontWeight.Normal), color = c.faint) }
                            }
                        }
                    }
                }
            }
        }
        photoItems(photos)
    }
}

@Composable
private fun ElevationRow(label: String, height: androidx.compose.ui.unit.Dp, onClick: (() -> Unit)?, block: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(height)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.width(56.dp).fillMaxHeight(), contentAlignment = Alignment.CenterEnd) {
            Text(label, style = Field.type.mono.copy(fontSize = Field.type.eyebrow.fontSize), color = Field.colors.faint)
        }
        Box(Modifier.weight(1f)) { block() }
    }
}
