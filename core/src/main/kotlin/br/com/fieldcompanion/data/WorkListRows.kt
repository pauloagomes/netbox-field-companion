package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.model.DeviceListItem
import br.com.fieldcompanion.data.model.WorkItem

/**
 * One row of the work list screen. [live] is the current device data when the repository found it;
 * when it is null the row still shows, built from [WorkItem.snapshot], and the location is reported
 * as unavailable offline (RFC FR-13).
 */
data class WorkListRow(
    val item: WorkItem,
    val live: DeviceListItem?,
) {
    val deviceId: Long get() = item.deviceId
    val name: String get() = live?.device?.name ?: item.snapshot.deviceName
    val siteName: String get() = live?.siteName ?: item.snapshot.siteName
    val siteId: Long get() = live?.device?.siteId ?: item.snapshot.siteId
    val locationUnavailable: Boolean get() = live == null
}

/**
 * Rows for the work list: unchecked first, then checked, stable within each group. Every entry of
 * [work] produces a row, whether or not [found] has it.
 */
fun workListRows(work: List<WorkItem>, found: Map<Long, DeviceListItem>): List<WorkListRow> =
    work.sortedBy { it.checked }.map { WorkListRow(it, found[it.deviceId]) }
