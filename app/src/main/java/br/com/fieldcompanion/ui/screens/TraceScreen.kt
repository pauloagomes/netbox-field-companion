package br.com.fieldcompanion.ui.screens

import br.com.fieldcompanion.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.model.TraceStep
import br.com.fieldcompanion.ui.Load
import br.com.fieldcompanion.ui.LoadingRow
import br.com.fieldcompanion.ui.LocalRepository
import br.com.fieldcompanion.ui.components.EmptyState
import br.com.fieldcompanion.ui.components.Eyebrow
import br.com.fieldcompanion.ui.components.RadiusLg
import br.com.fieldcompanion.ui.components.RadiusMd
import br.com.fieldcompanion.ui.components.ScreenTitle
import br.com.fieldcompanion.ui.rememberLoad
import br.com.fieldcompanion.ui.theme.Field
import br.com.fieldcompanion.ui.uLabel

/** RFC FR-5 — Follow a documented cable path end to end, through patch panels. */
@Composable
fun TraceScreen(portId: Long, kind: PortKind, onOpenDevice: (Long) -> Unit) {
    val repo = LocalRepository.current
    val online by repo.isOnline.collectAsState()
    // The repository decides: online it asks NetBox, offline it follows the downloaded copy and
    // throws Offline only when no saved copy has the port, which the screen shows as "needs NetBox".
    val trace by rememberLoad(portId, kind, online) {
        try {
            repo.trace(portId, kind)
        } catch (e: FieldError.Offline) {
            if (online) throw e else null
        }
    }

    when (val r = trace) {
        Load.Loading -> LoadingRow()
        is Load.Failed -> Box(Modifier.padding(16.dp)) { EmptyState(r.message) }
        is Load.Ready -> {
            val steps = r.value
            when {
                steps == null -> Box(Modifier.padding(16.dp)) { EmptyState(stringResource(R.string.trace_needs_netbox)) }
                steps.isEmpty() -> Box(Modifier.padding(16.dp)) { EmptyState(stringResource(R.string.trace_empty)) }
                else -> TraceContent(steps, onOpenDevice)
            }
        }
    }
}

@Composable
private fun TraceContent(steps: List<TraceStep>, onOpenDevice: (Long) -> Unit) {
    val c = Field.colors
    val endpoints = steps.filterIsInstance<TraceStep.Endpoint>()
    val first = endpoints.first()
    val last = endpoints.last()
    val racks = endpoints.mapNotNull { it.rackName }.distinct()
    val where = if (racks.size == 1) stringResource(R.string.trace_in_one_rack, racks.first()) else stringResource(R.string.trace_across_racks, racks.size)
    // Position in `steps` -> 1-based endpoint number.
    val numbers: Map<Int, Int> = buildMap {
        var n = 0
        steps.forEachIndexed { i, s -> if (s is TraceStep.Endpoint) put(i, ++n) }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
    ) {
        item {
            Box(Modifier.padding(bottom = 16.dp)) {
                ScreenTitle(stringResource(R.string.trace_title), stringResource(R.string.trace_summary, first.device.name, first.port, last.device.name, endpoints.size, where))
            }
        }
        itemsIndexed(steps) { index, step ->
            when (step) {
                is TraceStep.Endpoint -> {
                    val number = numbers.getValue(index)
                    val role = stringResource(when { step.isStart -> R.string.trace_start; number == endpoints.size -> R.string.trace_end; else -> R.string.trace_through })
                    EndpointCard(number, role, step) { onOpenDevice(step.device.id) }
                    if (step.branchesAfter) {
                        Text(
                            stringResource(R.string.trace_branches), Modifier.padding(start = 32.dp, top = 4.dp),
                            style = Field.type.caption, color = Field.colors.accent,
                        )
                    }
                }
                is TraceStep.Cable -> CableSegment(step)
            }
        }
        item {
            Row(
                Modifier.padding(top = 16.dp).fillMaxWidth().clip(RadiusMd).background(c.sunk).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = c.ok, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.trace_path_end), style = Field.type.small.copy(fontWeight = FontWeight.Normal), color = c.muted)
            }
        }
    }
}

@Composable
private fun EndpointCard(number: Int, role: String, step: TraceStep.Endpoint, onClick: () -> Unit) {
    val c = Field.colors
    val d = step.device
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RadiusLg)
            .background(c.surface)
            .border(if (step.isStart) 2.dp else 1.dp, if (step.isStart) c.accent else c.line, RadiusLg)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.a11y_open, d.name), onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(if (step.isStart) c.accent else c.surface2),
            contentAlignment = Alignment.Center,
        ) { Text("$number", style = Field.type.bodyStrong, color = if (step.isStart) c.accentInk else c.fg) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Eyebrow(stringResource(R.string.trace_step_role, role, d.role.name))
            Text(d.name, style = Field.type.name, color = c.fg)
            Text(step.port, style = Field.type.monoStrong, color = c.accent)
            Text(step.rackName?.let { stringResource(R.string.location_rack_unit, it, d.uLabel()) } ?: stringResource(R.string.rack_not_documented), style = Field.type.small, color = c.soft)
        }
        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = c.muted, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun CableSegment(step: TraceStep.Cable) {
    val c = Field.colors
    val wire = step.colorHex?.let { runCatching { Color(android.graphics.Color.parseColor("#$it")) }.getOrNull() } ?: c.muted
    Row(
        Modifier.fillMaxWidth().height(60.dp).padding(start = 32.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.width(5.dp).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(wire))
        Column {
            Text(step.label, style = Field.type.monoStrong.copy(fontSize = Field.type.small.fontSize), color = c.fg)
            Text(step.description, style = Field.type.caption, color = c.muted)
            if (step.branchesAfter) Text(stringResource(R.string.trace_branches), style = Field.type.caption, color = c.accent)
        }
    }
}
