package br.com.fieldcompanion.data.fake

import br.com.fieldcompanion.data.DownloadJobState
import br.com.fieldcompanion.data.DownloadScheduler
import br.com.fieldcompanion.data.ConnectionRetry
import br.com.fieldcompanion.data.fieldResult
import br.com.fieldcompanion.data.DownloadEstimates
import br.com.fieldcompanion.data.model.CatalogSite
import br.com.fieldcompanion.data.model.DownloadEstimate
import br.com.fieldcompanion.data.model.DownloadProgress
import br.com.fieldcompanion.data.model.DownloadStage
import br.com.fieldcompanion.data.model.DownloadedSite
import br.com.fieldcompanion.data.model.SiteCounts
import br.com.fieldcompanion.data.model.SiteRegion
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.SiteDownloadRunner
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.local.LocalStore
import br.com.fieldcompanion.data.local.SiteSnapshot
import br.com.fieldcompanion.data.local.SnapshotIndex
import br.com.fieldcompanion.data.local.StoredWorkList
import br.com.fieldcompanion.data.local.StoredObject
import br.com.fieldcompanion.data.local.StoredPort
import br.com.fieldcompanion.data.model.DeviceDetail
import br.com.fieldcompanion.data.model.DeviceFilters
import br.com.fieldcompanion.data.model.DeviceIp
import br.com.fieldcompanion.data.model.PingOutcome
import br.com.fieldcompanion.data.model.PingResult
import br.com.fieldcompanion.data.model.DeviceListItem
import br.com.fieldcompanion.data.model.DeviceRole
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.FloorPlan
import br.com.fieldcompanion.data.model.FloorPlanTile
import br.com.fieldcompanion.data.model.Interface
import br.com.fieldcompanion.data.model.Page
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.model.Rack
import br.com.fieldcompanion.data.model.RackDetail
import br.com.fieldcompanion.data.model.Site
import br.com.fieldcompanion.data.model.SiteDownload
import br.com.fieldcompanion.data.model.TraceStep
import br.com.fieldcompanion.data.model.WorkItem
import br.com.fieldcompanion.data.model.WorkItemSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Sample repository. [FakeData] plays the "online" NetBox; the work list and the downloaded sites
 * live in [store], exactly as in production, so they survive a restart when the store is
 * persistent. Offline, every read answers from the saved [SiteSnapshot]s, not from [FakeData].
 */
class FakeFieldRepository(
    private val store: LocalStore = InMemoryLocalStore(),
    /** Where downloads and store writes run. Outlives any screen; tests pass their own scope. */
    private val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** Background job runner for downloads (WorkManager in the app). Null: run in [appScope]. */
    private val scheduler: DownloadScheduler? = null,
    /** On an empty store, save HQ and Downtown Branch and a few work-list entries (sample build). */
    seedSampleData: Boolean = true,
    private val canSeed: () -> Boolean = { true },
    private val sampleInventory: Boolean = true,
    connection: StateFlow<Boolean>? = null,
) : FieldRepository, SiteDownloadRunner {

    private val hour = 3_600_000L

    private val _isOnline = MutableStateFlow(true)
    override val isOnline: StateFlow<Boolean> = connection ?: _isOnline.asStateFlow()
    private val sampleOnline: Boolean get() = sampleInventory && isOnline.value

    private val _downloads = MutableStateFlow<Map<Long, SiteDownload>>(emptyMap())
    override val downloads: StateFlow<Map<Long, SiteDownload>> = _downloads.asStateFlow()

    private val _inProgress = MutableStateFlow<Set<Long>>(emptySet())
    override val downloadsInProgress: StateFlow<Set<Long>> = _inProgress.asStateFlow()
    override val scheduledDownloads: StateFlow<Map<Long, DownloadJobState>?>
        get() = scheduler?.activeJobs ?: super<FieldRepository>.scheduledDownloads

    override fun watchScheduledDownloads(siteIds: Collection<Long>) {
        scheduler?.watch(siteIds)
    }

    private val _downloadEvents = MutableSharedFlow<DownloadEvent>(extraBufferCapacity = 16)
    override val downloadEvents: SharedFlow<DownloadEvent> = _downloadEvents.asSharedFlow()

    override val mapPluginAvailable: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()

    /** The sample's check answers what the sample state is (a debug toggle can't be "reconnected"). */
    override val connectionRetry: ConnectionRetry? = ConnectionRetry(appScope, { delay(300); isOnline.value })

    override val pingAvailable: StateFlow<Boolean> = MutableStateFlow(sampleInventory).asStateFlow()

    override suspend fun deviceIps(deviceId: Long): List<DeviceIp> {
        if (!isOnline.value) throw FieldError.Offline
        net()
        return index().device(deviceId)?.primaryIp?.let { listOf(DeviceIp(deviceId, it, isPrimary = true)) }.orEmpty()
    }

    /** Sample pings: an answer for even ids, none for odd ones, after a short delay. Nothing is saved. */
    override suspend fun ping(ipAddressId: Long): PingOutcome {
        if (!isOnline.value) return PingOutcome.Failed(FieldError.Offline)
        if (!sampleInventory) return PingOutcome.NotSupported
        delay(600)
        val answered = ipAddressId % 2 == 0L
        return PingOutcome.Done(PingResult(answered, if (answered) 1.4 else null, System.currentTimeMillis()))
    }

    private val work = StoredWorkList(store, appScope)
    override val workList: StateFlow<List<WorkItem>> = work.items

    /** Saved copies, read once from the store and kept in step with every write. */
    private val saved = MutableStateFlow<Map<Long, SiteSnapshot>>(emptyMap())

    private val loaded = CompletableDeferred<Unit>()

    /** The sample inventory as NetBox would answer it online. */
    private val onlineIndex by lazy { SnapshotIndex(FakeData.sites.map { FakeData.snapshot(it.id, 0L) }) }

    init {
        appScope.launch {
            try {
                load(seedSampleData && sampleInventory)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Empty state rather than an uncaught exception on every start (see NetBoxFieldRepository).
            }
        }
    }

    private suspend fun load(seed: Boolean) {
        try {
            if (seed && store.downloads().isEmpty() && store.workList().isEmpty() && canSeed()) {
                val now = System.currentTimeMillis()
                saveFullCopy(FakeData.snapshot(FakeData.HQ, now - 3 * hour))
                saveFullCopy(FakeData.snapshot(FakeData.BRANCH, now - 60 * hour))
                val index = SnapshotIndex(FakeData.sites.map { FakeData.snapshot(it.id, 0L) })
                store.saveWorkList(
                    listOf(FakeData.R100 to false, FakeData.AP4 to false, FakeData.SWC1 to true).map { (id, checked) ->
                        WorkItem(id, checked, WorkItemSnapshot.of(index.listItem(index.device(id)!!)))
                    }
                )
            }
            val downloads = store.downloads()
            saved.value = downloads.mapNotNull { d -> store.site(d.siteId)?.let { d.siteId to it } }.toMap()
            _downloads.value = downloads.associateBy { it.siteId }
            work.load()
        } finally {
            loaded.complete(Unit)
        }
    }

    /** Suspends until the saved work list and downloads have been read from the store. */
    suspend fun awaitReady() {
        loaded.await()
        work.awaitLoaded()
    }

    /* ---------- helpers ---------- */

    private suspend fun index(): SnapshotIndex {
        loaded.await()
        return if (sampleOnline) onlineIndex else SnapshotIndex(saved.value.values)
    }

    /** Simulated network latency so loading states are visible. */
    private suspend fun net() {
        if (sampleInventory) delay(if (sampleOnline) 250 else 40)
    }

    /* ---------- reads ---------- */

    override suspend fun availableSites(): List<Site> = index().sites

    override suspend fun deviceRoles(): List<DeviceRole> = if (sampleInventory) {
        FakeData.roles.sortedBy { it.name }
    } else {
        loaded.await()
        saved.value.values.flatMap { snapshot -> snapshot.devices.map { it.role } }
            .distinctBy { it.id }.sortedBy { it.name }
    }

    override suspend fun searchDevices(query: String, filters: DeviceFilters, limit: Int, offset: Int): Page<DeviceListItem> {
        require(limit > 0 && offset >= 0) { "limit must be > 0 and offset >= 0" }
        if (query.isBlank() && filters.isEmpty) return Page(emptyList(), 0, hasMore = false)
        net()
        loaded.await()
        // Offline, the search runs in the local store over the downloaded snapshots.
        return if (sampleOnline) onlineIndex.search(query, filters, limit, offset)
        else store.searchDevices(query, filters, limit, offset)
    }

    override suspend fun deviceDetail(deviceId: Long): DeviceDetail? {
        net()
        if (sampleOnline) return index().deviceDetail(deviceId, interfaces = interfacesOf(deviceId))
        // Offline: ports from the saved copy when it is a full one, like the real repository.
        val siteId = store.siteOf(StoredObject.DEVICE, deviceId)
        val ports = siteId?.takeIf { store.hasConnections(it) }?.let { id -> store.devicePorts(id, deviceId).map { it.toInterface() } }
        return index().deviceDetail(deviceId, interfaces = ports)
    }

    /**
     * Saves the sample site with its ports (the sample's labels), so offline detail lists them. The
     * sample keeps its traces as ready-made paths ([FakeData.interfaces]), so no cable rows.
     */
    private suspend fun saveFullCopy(snapshot: SiteSnapshot) {
        val staging = store.stageSite(snapshot.site.id)
        val ports = snapshot.devices.flatMap { d ->
            FakeData.interfaces[d.id].orEmpty().mapIndexed { i, p ->
                StoredPort(FakeData.portId(d.id, i), p.kind, d.id, p.name, i, peerLabel = p.peer, viaLabel = p.via)
            }
        }
        staging.addPorts(ports)
        staging.commit(snapshot)
    }

    private fun interfacesOf(deviceId: Long): List<Interface> =
        FakeData.interfaces[deviceId].orEmpty().mapIndexed { i, it ->
            Interface(FakeData.portId(deviceId, i), it.kind, it.name, it.peer, it.via)
        }

    /** Online from NetBox; offline only devices of downloaded sites (the rest fall back to snapshots). */
    override suspend fun workListItems(deviceIds: List<Long>): List<DeviceListItem> = index().listItems(deviceIds)

    override suspend fun trace(portId: Long, kind: PortKind): List<TraceStep> {
        net()
        if (!isOnline.value && !savedWithConnections(portId / 1000)) throw FieldError.Offline
        if (!sampleInventory) throw FieldError.Server()
        val path = FakeData.port(portId, kind)?.path ?: return emptyList()
        var first = true
        return path.map { step ->
            when (step) {
                is FakeData.FakeStep.Node -> {
                    val d = onlineIndex.device(step.deviceId)!!
                    TraceStep.Endpoint(d, onlineIndex.listItem(d).rackName, step.port, isStart = first).also { first = false }
                }
                is FakeData.FakeStep.Wire -> TraceStep.Cable(step.label, step.desc, step.color)
            }
        }
    }

    /** Whether the device of a sample port is in a saved full copy (offline trace works there). */
    private suspend fun savedWithConnections(deviceId: Long): Boolean =
        store.siteOf(StoredObject.DEVICE, deviceId)?.let { store.hasConnections(it) } == true

    override suspend fun racks(siteId: Long): List<Rack> {
        net()
        return index().racks(siteId)
    }

    override suspend fun rackDetail(rackId: Long): RackDetail? {
        net()
        return index().rackDetail(rackId)
    }

    override suspend fun floorPlans(): List<FloorPlan> = index().floorPlans()

    override suspend fun tiles(siteId: Long, floorPlanId: Long): List<FloorPlanTile> = index().tiles(siteId, floorPlanId)

    override suspend fun unplacedCount(siteId: Long, roleSlug: String): Int = index().unplacedCount(siteId, roleSlug)

    /* ---------- downloads ---------- */

    private val _progress = MutableStateFlow<Map<Long, DownloadProgress>>(emptyMap())
    override val downloadProgress: StateFlow<Map<Long, DownloadProgress>> = _progress.asStateFlow()

    /** In-process downloads (no scheduler), so [cancelDownload] can stop them. */
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val cancelRequested: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** One download at a time, like the real repository. */
    private val downloadLock = Mutex()

    override fun startDownload(siteId: Long) {
        var started = false
        _inProgress.update { busy -> started = siteId !in busy; busy + siteId }
        if (!started) return
        cancelRequested -= siteId
        val s = scheduler
        if (s != null) {
            s.schedule(siteId)
        } else {
            jobs[siteId] = appScope.launch { runDownload(siteId) }
        }
    }

    override fun cancelDownload(siteId: Long) {
        if (!hasActiveDownload(siteId)) return
        appScope.launch {
            fieldResult { stopDownload(siteId) }.onFailure {
                _downloadEvents.emit(DownloadEvent.Failed(siteId, FieldError.from(it)))
            }
        }
    }

    private fun hasActiveDownload(siteId: Long): Boolean =
        siteId in _inProgress.value || scheduledDownloads.value?.containsKey(siteId) == true

    private suspend fun stopDownload(siteId: Long) {
        val wasActive = hasActiveDownload(siteId)
        if (wasActive) cancelRequested += siteId
        val result = fieldResult {
            scheduler?.cancel(siteId)
            jobs[siteId]?.cancelAndJoin()
        }
        if (result.isFailure) cancelRequested -= siteId
        result.getOrThrow()
        // A queued job has no running coroutine to emit the cancellation.
        if (siteId !in running && cancelRequested.remove(siteId)) {
            finishRun(siteId)
            _downloadEvents.emit(DownloadEvent.Cancelled(siteId))
        }
    }

    /** Sites whose [runDownload] is executing now (in this process). */
    private val running: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    override suspend fun runDownload(siteId: Long, onStarted: suspend () -> Unit): DownloadEvent {
        _inProgress.update { it + siteId } // also when a background job runs in a new process
        running += siteId
        val event = try {
            loaded.await()
            downloadLock.withLock {
                onStarted()
                download(siteId)
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                finishRun(siteId)
                if (cancelRequested.remove(siteId)) _downloadEvents.emit(DownloadEvent.Cancelled(siteId))
            }
            throw e
        } catch (e: Throwable) {
            DownloadEvent.Failed(siteId, FieldError.from(e))
        }
        finishRun(siteId)
        _downloadEvents.emit(event)
        return event
    }

    private fun finishRun(siteId: Long) {
        running -= siteId
        _inProgress.update { it - siteId }
        _progress.update { it - siteId }
        jobs.remove(siteId)
    }

    /**
     * Walks the same stages as the real download, with a short pause each. Losing the connection at
     * any stage fails before anything is written, so the saved copy and its sync time stay. Only a
     * complete snapshot reaches [LocalStore.replaceSite].
     */
    private suspend fun download(siteId: Long): DownloadEvent {
        if (!sampleInventory) {
            return DownloadEvent.Failed(siteId, if (isOnline.value) FieldError.Server() else FieldError.Offline)
        }
        if (!sampleOnline) return DownloadEvent.Failed(siteId, FieldError.Offline)
        if (FakeData.catalogSites.none { it.id == siteId }) return DownloadEvent.Failed(siteId, FieldError.NotFound)
        val estimate = estimateOf(siteId)
        if (!estimate.fitsInFreeSpace) {
            val free = estimate.freeBytes
            return DownloadEvent.NotEnoughSpace(siteId, estimate.requiredFreeBytes, free ?: 0, freeSpaceKnown = free != null)
        }
        val counts = estimate.counts
        for (stage in DownloadStage.entries) {
            val total = stageTotal(stage, counts)
            _progress.update { it + (siteId to DownloadProgress(siteId, stage, 0, total)) }
            delay(STEP_MILLIS)
            if (!sampleOnline) return DownloadEvent.Failed(siteId, FieldError.Offline)
            _progress.update { it + (siteId to DownloadProgress(siteId, stage, total ?: 0, total)) }
        }
        val snapshot = FakeData.snapshot(siteId, System.currentTimeMillis())
        saveFullCopy(snapshot)
        val stored = store.site(siteId) ?: snapshot.normalized()
        saved.update { it + (siteId to stored) }
        _downloads.update { it + (siteId to stored.download) }
        return DownloadEvent.Completed(siteId, stored.syncedAtMillis)
    }

    private fun stageTotal(stage: DownloadStage, c: SiteCounts): Long? = when (stage) {
        DownloadStage.SITE -> 1
        DownloadStage.LOCATIONS -> c.locations.toLong()
        DownloadStage.RACKS -> c.racks.toLong()
        DownloadStage.DEVICES -> c.devices.toLong()
        DownloadStage.INTERFACES -> c.interfaces.toLong()
        DownloadStage.FRONT_PORTS -> c.frontPorts.toLong()
        DownloadStage.REAR_PORTS -> c.rearPorts.toLong()
        DownloadStage.CABLES -> c.cables.toLong()
        DownloadStage.IP_ADDRESSES -> c.ipAddresses.toLong()
        DownloadStage.FLOOR_PLANS -> (c.floorPlans + c.tiles).toLong()
        DownloadStage.BACKGROUNDS -> c.floorPlans.toLong()
        DownloadStage.SAVING -> null
    }

    override suspend fun removeDownload(siteId: Long) {
        loaded.await()
        // Cancel the unique job even if its queue update is still in flight. The download lock
        // also waits for an already running worker to leave its final write before removing it.
        stopDownload(siteId)
        downloadLock.withLock {
            store.removeSite(siteId)
            saved.update { it - siteId }
            _downloads.update { it - siteId }
        }
    }

    override suspend fun removeAllDownloads() {
        loaded.await()
        for (siteId in store.downloads().map { it.siteId }) removeDownload(siteId)
    }

    override fun refreshAll() {
        val sites = _downloads.value.keys.sorted()
        if (scheduler != null) scheduler.scheduleAll(sites) else sites.forEach(::startDownload)
    }

    override suspend fun downloadedSites(): List<DownloadedSite> {
        loaded.await()
        return store.downloadedSites().map { d ->
            // The sample store has no file: the size is the same estimate the catalog shows.
            d.copy(sizeBytes = d.sizeBytes ?: DownloadEstimates.estimate(d.siteId, d.counts, SAMPLE_PAGE_SIZE).estimatedBytes)
        }
    }

    override suspend fun sitesCatalog(query: String, regionId: Long?, limit: Int, offset: Int): Page<CatalogSite> {
        require(limit > 0 && offset >= 0)
        if (!sampleOnline) throw FieldError.Offline
        net()
        val regions = regionId?.let(FakeData::regionAndChildren)
        val q = query.trim()
        val matches = FakeData.catalogSites
            .filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
            .filter { regions == null || FakeData.siteRegions[it.id] in regions }
        val saved = _downloads.value
        val items = matches.drop(offset).take(limit).map { site ->
            CatalogSite(
                site = site,
                region = FakeData.siteRegions[site.id]?.let { id -> FakeData.regions.firstOrNull { it.id == id } },
                groupName = if (site.id in FakeData.sites.map { it.id }) "Offices" else "Data centers",
                download = saved[site.id],
            )
        }
        return Page(items, matches.size, offset + items.size < matches.size)
    }

    override suspend fun siteRegions(): List<SiteRegion> {
        if (!sampleOnline) throw FieldError.Offline
        net()
        return FakeData.regions.sortedBy { it.name }
    }

    override suspend fun downloadEstimate(siteId: Long): DownloadEstimate {
        if (!sampleOnline) throw FieldError.Offline
        net()
        if (FakeData.catalogSites.none { it.id == siteId }) throw FieldError.NotFound
        return estimateOf(siteId)
    }

    private suspend fun estimateOf(siteId: Long) =
        DownloadEstimates.estimate(siteId, FakeData.counts(siteId), SAMPLE_PAGE_SIZE, store.freeBytes())

    /* ---------- work list ---------- */

    override fun addToWorkList(item: DeviceListItem) = work.add(item)

    override fun setChecked(deviceId: Long, checked: Boolean) = work.setChecked(deviceId, checked)

    override fun removeFromWorkList(deviceId: Long): Pair<Int, WorkItem>? = work.remove(deviceId)

    override fun restoreWorkItem(index: Int, item: WorkItem) = work.restore(index, item)

    internal fun simulateOffline(offline: Boolean) {
        _isOnline.value = !offline
    }

    private companion object {
        /** Pause per download stage (12 stages: about 1.5 s per site). */
        const val STEP_MILLIS = 120L
        const val SAMPLE_PAGE_SIZE = 100
    }
}
