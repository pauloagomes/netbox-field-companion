package br.com.fieldcompanion.data.local

import br.com.fieldcompanion.data.model.DeviceListItem
import br.com.fieldcompanion.data.model.WorkItem
import br.com.fieldcompanion.data.model.WorkItemSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The personal work list kept in a [LocalStore] (FR-12, FR-13). Edits show at once in [items] and
 * are saved in [scope]; edits made before [load] finished are replayed on top of what the store
 * held, and the newest list is always the one written last.
 */
class StoredWorkList(private val store: LocalStore, private val scope: CoroutineScope) {

    private val state = MutableStateFlow<List<WorkItem>>(emptyList())
    val items: StateFlow<List<WorkItem>> = state.asStateFlow()

    private val loaded = CompletableDeferred<Unit>()
    private val lock = Any()
    private val pending = mutableListOf<(List<WorkItem>) -> List<WorkItem>>()
    private val writes = Mutex()

    /** Reads the saved list once. Call it from the owner's start-up coroutine. */
    suspend fun load() {
        try {
            val stored = store.workList()
            synchronized(lock) {
                state.value = pending.fold(stored) { list, edit -> edit(list) }
                pending.clear()
            }
            if (state.value != stored) persist()
        } finally {
            loaded.complete(Unit)
        }
    }

    suspend fun awaitLoaded() = loaded.await()

    private fun edit(change: (List<WorkItem>) -> List<WorkItem>) {
        synchronized(lock) {
            if (!loaded.isCompleted) pending += change
            state.update(change)
        }
        persist()
    }

    private fun persist() {
        scope.launch {
            loaded.await()
            writes.withLock { store.saveWorkList(state.value) }
        }
    }

    fun add(item: DeviceListItem) {
        val id = item.device.id
        edit { list -> if (list.any { it.deviceId == id }) list else list + WorkItem(id, false, WorkItemSnapshot.of(item)) }
    }

    fun setChecked(deviceId: Long, checked: Boolean) =
        edit { list -> list.map { if (it.deviceId == deviceId) it.copy(checked = checked) else it } }

    fun remove(deviceId: Long): Pair<Int, WorkItem>? {
        val list = state.value
        val index = list.indexOfFirst { it.deviceId == deviceId }
        if (index < 0) return null
        val item = list[index]
        edit { current -> current.filterNot { it.deviceId == deviceId } }
        return index to item
    }

    fun restore(index: Int, item: WorkItem) = edit { list ->
        if (list.any { it.deviceId == item.deviceId }) list
        else list.toMutableList().also { it.add(index.coerceIn(0, it.size), item) }
    }
}
