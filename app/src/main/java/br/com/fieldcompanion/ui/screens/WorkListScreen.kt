package br.com.fieldcompanion.ui.screens

import br.com.fieldcompanion.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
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
import br.com.fieldcompanion.data.workListRows
import br.com.fieldcompanion.ui.Load
import br.com.fieldcompanion.ui.LoadingRow
import br.com.fieldcompanion.ui.LocalMessenger
import br.com.fieldcompanion.ui.LocalRepository
import br.com.fieldcompanion.ui.components.ButtonRow
import br.com.fieldcompanion.ui.components.ButtonStyle
import br.com.fieldcompanion.ui.components.EmptyState
import br.com.fieldcompanion.ui.components.FieldButton
import br.com.fieldcompanion.ui.components.IconSquareButton
import br.com.fieldcompanion.ui.components.RadiusLg
import br.com.fieldcompanion.ui.components.ScreenTitle
import br.com.fieldcompanion.ui.components.StatusChip
import br.com.fieldcompanion.ui.components.fieldCard
import br.com.fieldcompanion.ui.locationText
import br.com.fieldcompanion.ui.rememberLoad
import br.com.fieldcompanion.ui.theme.Field
import br.com.fieldcompanion.ui.uLabel

/** RFC 6.4 — Personal work list, stored on the phone only (FR-7, FR-8, FR-13). */
@Composable
fun WorkListScreen(onOpenDevice: (Long) -> Unit) {
    val repo = LocalRepository.current
    val messenger = LocalMessenger.current
    val c = Field.colors
    val online by repo.isOnline.collectAsState()
    val downloads by repo.downloads.collectAsState()
    val work by repo.workList.collectAsState()
    val ids = work.map { it.deviceId }
    val items by rememberLoad(ids, online, downloads) { repo.workListItems(ids).associateBy { it.device.id } }

    val done = work.count { it.checked }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (work.isEmpty()) {
            item { ScreenTitle(stringResource(R.string.work_title)) }
            item { EmptyState(stringResource(R.string.work_empty)) }
            return@LazyColumn
        }
        item { ScreenTitle(stringResource(R.string.work_title), stringResource(R.string.work_progress, done, work.size)) }
        item {
            Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(c.surface2)) {
                Box(Modifier.fillMaxWidth(done.toFloat() / work.size).fillMaxHeight().clip(CircleShape).background(c.ok))
            }
        }
        val byId = (items as? Load.Ready)?.value
        if (byId == null) { item { LoadingRow() }; return@LazyColumn }

        // To check first, then checked. Entries the repository can't find still show (FR-13),
        // from the copy saved when they were added.
        items(workListRows(work, byId), key = { it.deviceId }) { row ->
            val w = row.item
            val name = row.name
            val siteMissingOffline = !online && !downloads.containsKey(row.siteId)
            val loc = if (row.locationUnavailable || siteMissingOffline) null else row.live?.locationText(online)
            val removedText = stringResource(R.string.work_removed, name)
            val lastKnown = w.snapshot.rackName?.let { rack -> listOfNotNull(rack, w.snapshot.uLabel().ifEmpty { null }).joinToString(" · ") }
            Column(
                Modifier.fillMaxWidth().fieldCard(borderColor = if (w.checked) c.okLine else c.line, shape = RadiusLg).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                    Column(
                        Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = stringResource(R.string.a11y_open, name)) { onOpenDevice(row.deviceId) },
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(name, style = Field.type.name.copy(fontSize = Field.type.emphasis.fontSize), color = if (w.checked) c.muted else c.fg)
                        Text(
                            when {
                                loc != null -> stringResource(R.string.work_site_location, row.siteName, loc.text)
                                online && row.locationUnavailable -> stringResource(R.string.work_site_not_found, row.siteName)
                                else -> stringResource(R.string.work_site_unavailable_offline, row.siteName)
                            },
                            style = Field.type.small.copy(fontWeight = FontWeight.Medium),
                            color = if (loc == null || loc.missing) c.accent else c.muted,
                        )
                        if (loc == null && lastKnown != null) {
                            Text(stringResource(R.string.work_last_known, lastKnown), style = Field.type.caption, color = c.muted)
                        }
                    }
                    if (w.checked) StatusChip(stringResource(R.string.work_checked), c.okBg, c.ok) else StatusChip(stringResource(R.string.work_to_check), c.accentBg, c.accentSoft)
                }
                ButtonRow {
                    if (w.checked) {
                        FieldButton(stringResource(R.string.work_mark_to_check), { repo.setChecked(row.deviceId, false) }, Modifier.weight(1f))
                    } else {
                        FieldButton(stringResource(R.string.work_mark_checked), { repo.setChecked(row.deviceId, true) }, Modifier.weight(1f), Icons.Filled.Check, ButtonStyle.Go)
                    }
                    IconSquareButton(Icons.Filled.DeleteOutline, stringResource(R.string.a11y_remove_from_work_list, name), onClick = {
                        repo.removeFromWorkList(row.deviceId)?.let { (index, removed) ->
                            messenger.show(removedText) { repo.restoreWorkItem(index, removed) }
                        }
                    })
                }
            }
        }
    }
}
