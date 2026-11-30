package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.local.LocalStore
import br.com.fieldcompanion.data.local.SiteSnapshot
import br.com.fieldcompanion.data.model.DeviceFilters
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.MapRef
import br.com.fieldcompanion.data.model.PlanBackground
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.model.RackFace
import br.com.fieldcompanion.data.model.TileStatus
import br.com.fieldcompanion.data.model.TileTarget
import br.com.fieldcompanion.data.model.TraceStep
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** NetBoxFieldRepository against [FakeNetBox45] over local HTTPS. Fictitious data and tokens only. */
class NetBoxFieldRepositoryTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var https: HttpsTestServer
    private val netbox = FakeNetBox45()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val online = MutableStateFlow(true)
    private var now = 1_000L

    @Before fun start() {
        https = HttpsTestServer(temp.root)
        https.server.dispatcher = netbox
    }

    @After fun stop() {
        scope.cancel()
        https.shutdown()
    }

    /** Counts full snapshot reads, to show offline screens don't load every saved site. */
    private class CountingStore(private val inner: LocalStore = InMemoryLocalStore()) : LocalStore by inner {
        val siteReads = AtomicInteger()
        override suspend fun site(siteId: Long): SiteSnapshot? = inner.site(siteId).also { siteReads.incrementAndGet() }
    }

    private suspend fun repo(
        store: LocalStore = InMemoryLocalStore(),
        pageSize: Int = 2,
        readLimits: FetchLimits = FetchLimits.READ,
        downloadLimits: FetchLimits = FetchLimits.DOWNLOAD,
        clock: () -> Long = { now },
    ) = NetBoxFieldRepository(
        https.client(TOKEN), store, scope, connection = online, clock = clock, pageSize = pageSize,
        readLimits = readLimits, downloadLimits = downloadLimits, downloadPageSize = pageSize, downloadPagePauseMillis = 0,
    ).also { it.awaitReady() }

    private suspend fun NetBoxFieldRepository.download(siteId: Long): DownloadEvent {
        val event = scope.async(start = CoroutineStart.UNDISPATCHED) { downloadEvents.first { it.siteId == siteId } }
        runDownload(siteId)
        return withTimeout(5_000) { event.await() }
    }

    private suspend fun errorOf(block: suspend () -> Unit): FieldError =
        try { block(); throw AssertionError("expected a FieldError") } catch (e: FieldError) { e }

    private fun requested(path: String) = netbox.requests.mapNotNull { it.requestUrl }.filter { it.encodedPath == "/api/$path" }

    /** The same, without the `?limit=1` count requests a download makes first. */
    private fun pages(path: String) = requested(path).filter { it.queryParameter("limit") != "1" }

    /* ---------- search ---------- */

    @Test fun searchPagesWithLimitOffsetCountAndFilters() = runBlocking {
        val r = repo()
        val filters = DeviceFilters(roleId = 2, siteId = 1)
        val first = r.searchDevices("", filters, limit = 1, offset = 0)
        assertEquals(listOf("SW-01"), first.items.map { it.device.name })
        assertEquals(2, first.total)
        assertTrue(first.hasMore)
        val second = r.searchDevices("", filters, limit = 1, offset = 1)
        assertEquals(listOf("SW-02"), second.items.map { it.device.name })
        assertFalse(second.hasMore)
        val url = requested("dcim/devices/").last()
        assertEquals("1", url.queryParameter("limit"))
        assertEquals("1", url.queryParameter("offset"))
        assertEquals("2", url.queryParameter("role_id"))
        assertEquals("1", url.queryParameter("site_id"))
        assertEquals("name", url.queryParameter("ordering"))
        assertEquals("config_context", url.queryParameter("exclude"))
        assertTrue(requested("ipam/ip-addresses/").isEmpty()) // no text, no IP call

        val sw = first.items.single()
        assertEquals("HQ Test", sw.siteName)
        assertEquals("R-01", sw.rackName)
        assertEquals(2, sw.device.uHeight)           // from dcim/device-types (decimal 2.0)
        assertEquals(RackFace.REAR, sw.device.face)  // {value, label} choice
        assertEquals("192.0.2.2", sw.device.primaryIp) // prefix length dropped
        assertEquals(30, second.items.single().device.position) // 30.5 (half U) → U30
        assertEquals(0, r.searchDevices("  ", DeviceFilters(), 50, 0).total) // blank, no filter: nothing asked
        assertEquals(2, requested("dcim/devices/").size)
    }

    @Test fun ipIsASecondCallMergedByIdWithoutDuplicates() = runBlocking {
        val r = repo()
        // Found by name/primary IP and again by ipam: listed once.
        val byPrimary = r.searchDevices("192.0.2.1", DeviceFilters(), 50, 0)
        assertEquals(listOf("AP-01", "RT-01"), byPrimary.items.map { it.device.name })
        assertEquals(2, byPrimary.total)
        val byName = r.searchDevices("sw", DeviceFilters(), 50, 0) // ip 3 matches by DNS name, device 101 again
        assertEquals(listOf("SW-01", "SW-02", "SW-B1"), byName.items.map { it.device.name })
        assertEquals(3, byName.total)
        // Only ipam knows these (secondary IPs); the VM interface IP is ignored.
        val first = r.searchDevices("198.51.100", DeviceFilters(), 1, 0)
        assertEquals(listOf("SW-01"), first.items.map { it.device.name })
        assertEquals(2, first.total)
        assertTrue(first.hasMore)
        val next = r.searchDevices("198.51.100", DeviceFilters(), 1, 1)
        assertEquals(listOf("SW-02"), next.items.map { it.device.name })
        assertFalse(next.hasMore)
        assertEquals("198.51.100", requested("ipam/ip-addresses/").last().queryParameter("q"))
        // Filters apply to IP matches too.
        assertTrue(r.searchDevices("198.51.100", DeviceFilters(siteId = 2), 50, 0).items.isEmpty())
    }

    /* ---------- errors ---------- */

    @Test fun mapsUnauthorizedNotFoundAndServerErrorsWithoutTheToken() = runBlocking {
        val r = repo()
        assertEquals(FieldError.NotFound, errorOf { r.deviceDetail(999) })
        for (code in listOf(401, 403)) {
            netbox.override = { MockResponse().setResponseCode(code).setBody("""{"detail":"Invalid token $TOKEN"}""") }
            val e = errorOf { r.searchDevices("rt", DeviceFilters(), 50, 0) }
            assertEquals(FieldError.Unauthorized, e)
            assertFalse(e.stackTraceToString().contains(TOKEN))
        }
        netbox.override = { MockResponse().setResponseCode(502) }
        assertEquals(FieldError.Server(502), errorOf { r.availableSites() })
        netbox.override = { MockResponse().setBody("""{"count": "many""") }
        assertEquals(FieldError.Server(), errorOf { r.deviceRoles() })
        netbox.override = { MockResponse().setBody("""{"count": 1, "results": [{"id": "x"}]}""") }
        assertEquals(FieldError.Server(), errorOf { r.deviceRoles() })
        netbox.override = { MockResponse().setResponseCode(302).setHeader("Location", "https://elsewhere.invalid/") }
        assertEquals(FieldError.Server(302), errorOf { r.racks(1) }) // redirects are not followed
        assertTrue(netbox.requests.all { it.getHeader("Authorization") == "Token $TOKEN" })
        assertTrue(netbox.requests.all { it.method == "GET" }) // read-only
    }

    @Test fun cancellationIsRethrownNotReportedAsAnError() = runBlocking {
        val r = repo()
        netbox.override = { MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) }
        val thrown = CompletableDeferred<Throwable>()
        val job = scope.launch {
            try { r.searchDevices("rt", DeviceFilters(), 50, 0) } catch (t: Throwable) { thrown.complete(t); throw t }
        }
        delay(200)
        job.cancelAndJoin()
        assertTrue(thrown.await() is CancellationException)
        assertFalse(thrown.await() is FieldError)
    }

    /* ---------- device, rack, trace ---------- */

    @Test fun deviceDetailHasPortsLocationAndPlanTile() = runBlocking {
        val r = repo()
        val router = r.deviceDetail(100)!!
        assertEquals("Comms room, 1st floor", router.siteArea)
        assertEquals("R-01", router.item.rackName)
        assertEquals(MapRef(50, 60), router.mapRef) // the rack's tile
        assertEquals("1st floor", router.mapLocationName)
        val gi = router.interfaces!!.single()
        assertEquals(1000L to PortKind.INTERFACE, gi.id to gi.kind)
        assertEquals("SW-01 · Gi1/0/1", gi.peerLabel)
        assertEquals("via PP-01 · Port 1 · cable C-500", gi.viaLabel)
        val panel = r.deviceDetail(102)!!
        assertNull(panel.device.face) // not documented: the screen shows "Face not documented"
        assertEquals(listOf(PortKind.FRONT_PORT, PortKind.REAR_PORT), panel.interfaces!!.map { it.kind })
        assertEquals("RT-01 · Gi0/0", panel.interfaces!!.first().peerLabel)
        assertEquals("SW-01 · Gi1/0/1", panel.interfaces!!.last().peerLabel) // rear port → cable C-501
        assertEquals(MapRef(50, 61), r.deviceDetail(103)!!.mapRef) // own AP tile
    }

    @Test fun rackDetailUsesDevicePositions() = runBlocking {
        val detail = repo().rackDetail(11)!!
        assertEquals(listOf("RT-01", "SW-01", "SW-02", "PP-01"), detail.devices.map { it.name })
        assertEquals(42, detail.rack.uHeight)
        assertEquals(11.9, detail.utilization, 0.001) // 5 U of 42
        assertEquals(MapRef(50, 60), detail.mapRef)
        assertEquals("rack_id=11", requested("dcim/devices/").last().query!!.split('&').first { it.startsWith("rack_id") })
    }

    @Test fun traceFollowsInterfaceSegmentsAndPassThroughPaths() = runBlocking {
        val r = repo()
        val steps = r.trace(1000, PortKind.INTERFACE)
        val ends = steps.filterIsInstance<TraceStep.Endpoint>()
        assertEquals(listOf("RT-01" to "Gi0/0", "PP-01" to "Port 1 → Rear 1", "SW-01" to "Gi1/0/1"), ends.map { it.device.name to it.port })
        assertEquals(listOf(true, false, false), ends.map { it.isStart })
        assertEquals("R-01", ends.first().rackName)
        val cables = steps.filterIsInstance<TraceStep.Cable>()
        assertEquals(listOf("Cable C-500", "Cable C-501"), cables.map { it.label })
        assertEquals(listOf("Cat6 · 2 m", "Cat6 · 1.5 m"), cables.map { it.description })
        assertEquals(listOf("2196f3", null), cables.map { it.colorHex })
        // Front ports have no trace/ in NetBox 4.5: their cable paths come from paths/.
        val viaPanel = r.trace(3000, PortKind.FRONT_PORT).filterIsInstance<TraceStep.Endpoint>()
        assertEquals(ends.map { it.device.name to it.port }, viaPanel.map { it.device.name to it.port })
        assertTrue(requested("dcim/front-ports/3000/paths/").isNotEmpty())
        online.value = false
        assertEquals(FieldError.Offline, errorOf { r.trace(1000, PortKind.INTERFACE) })
    }

    /* ---------- netbox-map ---------- */

    @Test fun floorPlansAndTilesFromThePlugin() = runBlocking {
        val r = repo()
        val plan = r.floorPlans().single()
        assertEquals("1st floor", plan.locationName)
        assertNull(plan.background) // drawn from the downloaded file only; not downloaded yet
        val tiles = r.tiles(1, 50)
        assertEquals(listOf(TileTarget.RackTarget(11), TileTarget.DeviceTarget(103)), tiles.map { it.target })
        assertEquals(TileStatus.PLANNED, tiles.last().status)
        assertEquals(0, r.unplacedCount(1, "access-point")) // AP-01 has its own tile
        assertTrue(r.mapPluginAvailable.value)
    }

    @Test fun missingMapPluginShowsNoPlansWithoutBreaking() = runBlocking {
        netbox.mapPluginInstalled = false
        val r = repo()
        assertTrue(r.floorPlans().isEmpty())
        assertFalse(r.mapPluginAvailable.value)
        assertNull(r.deviceDetail(100)!!.mapRef)
        assertEquals(1, r.unplacedCount(1, "access-point"))
        val event = r.download(1)
        assertTrue(event is DownloadEvent.Completed)
    }

    /* ---------- downloads ---------- */

    @Test fun downloadReadsEveryPageAndSavesTheWholeSite() = runBlocking {
        val store = InMemoryLocalStore()
        val r = repo(store, pageSize = 2)
        assertEquals(DownloadEvent.Completed(1, 1_000), r.download(1))
        val saved = store.site(1)!!
        assertEquals(listOf(100L, 101, 102, 103, 104), saved.devices.map { it.id })
        assertEquals(listOf("0", "2", "4"), pages("dcim/devices/").map { it.queryParameter("offset") })
        assertTrue(pages("dcim/devices/").all { it.queryParameter("site_id") == "1" && it.queryParameter("limit") == "2" })
        assertEquals(listOf("192.0.2.2", "198.51.100.7"), saved.searchIps[101])
        assertNull(saved.searchIps[200]) // another site's device
        assertEquals(listOf(11L), saved.racks.map { it.id })
        assertEquals(listOf(50L), saved.floorPlans.map { it.id })
        assertEquals(listOf(60L, 61), saved.tiles.map { it.id })
        assertEquals(mapOf(1L to 1_000L), r.downloads.value.mapValues { it.value.syncedAtMillis })
        assertTrue(netbox.requests.none { it.requestUrl!!.encodedPath.contains("next") }) // `next` links are never followed
    }

    @Test fun timeoutMidDownloadKeepsThePreviousCopyAndItsTime() = runBlocking {
        val store = InMemoryLocalStore()
        val r = repo(store, pageSize = 2)
        r.download(1)
        val before = store.site(1)
        now = 2_000
        netbox.devices.removeAt(0) // the next copy would differ
        netbox.override = { req ->
            if (req.requestUrl!!.encodedPath == "/api/dcim/devices/" && req.requestUrl!!.queryParameter("offset") == "2") {
                MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
            } else null
        }
        assertEquals(DownloadEvent.Failed(1, FieldError.Offline), r.download(1))
        assertEquals(before, store.site(1))
        assertEquals(1_000L, store.downloads().single().syncedAtMillis)
        assertEquals(1_000L, r.downloads.value.getValue(1).syncedAtMillis)
        // A 401 on a later step (IPs) does not replace it either.
        netbox.override = { req -> if (req.requestUrl!!.encodedPath == "/api/ipam/ip-addresses/") MockResponse().setResponseCode(401) else null }
        val failed = r.download(1) as DownloadEvent.Failed
        assertEquals(FieldError.Unauthorized, failed.error)
        assertFalse(failed.toString().contains(TOKEN))
        assertEquals(before, store.site(1))
        assertEquals(DownloadEvent.Failed(99, FieldError.NotFound), r.download(99))
    }

    @Test fun cancelledDownloadReportsNothingAndKeepsTheCopy() = runBlocking {
        val store = InMemoryLocalStore()
        val r = repo(store)
        r.download(1)
        val before = store.site(1)
        netbox.override = { MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) }
        val events = scope.async(start = CoroutineStart.UNDISPATCHED) { withTimeout(800) { r.downloadEvents.first() } }
        val job = scope.launch { r.runDownload(1) }
        delay(200)
        job.cancelAndJoin()
        assertTrue(runCatching { events.await() }.exceptionOrNull() != null) // no Failed event
        assertEquals(before, store.site(1))
        assertTrue(r.downloadsInProgress.value.isEmpty())
    }

    /* ---------- offline ---------- */

    @Test fun offlineReadsComeFromTheStoreOneSiteAtATime() = runBlocking {
        val store = CountingStore()
        val r = repo(store)
        r.download(1)
        online.value = false
        val sent = netbox.requests.size
        store.siteReads.set(0)
        val fresh = repo(store) // e.g. after a restart: nothing is preloaded
        assertEquals(0, store.siteReads.get())
        assertEquals(listOf("HQ Test"), fresh.availableSites().map { it.name })
        assertEquals(listOf("SW-01"), fresh.searchDevices("198.51.100.7", DeviceFilters(), 50, 0).items.map { it.device.name })
        assertEquals(listOf("Access point", "Patch panel", "Router", "Switch"), fresh.deviceRoles().map { it.name })
        assertEquals(listOf(50L), fresh.floorPlans().map { it.id })
        assertEquals(0, store.siteReads.get()) // lists never load a whole copy
        val detail = fresh.deviceDetail(101)!!
        assertEquals(listOf("Gi1/0/1"), detail.interfaces!!.map { it.name }) // a full copy has its ports
        assertEquals(MapRef(50, 60), detail.mapRef)
        assertEquals(listOf("R-01"), fresh.racks(1).map { it.name })
        assertEquals(2, fresh.tiles(1, 50).size)
        assertEquals(4, fresh.rackDetail(11)!!.devices.size)
        assertEquals(1, store.siteReads.get()) // one site read once, then reused
        assertNull(fresh.deviceDetail(200)) // its site is not downloaded
        assertEquals(listOf(101L), fresh.workListItems(listOf(200, 101)).map { it.device.id })
        assertEquals(sent, netbox.requests.size) // offline: no request at all
        assertEquals(DownloadEvent.Failed(1, FieldError.Offline), fresh.download(1))
    }

    @Test fun offlineTilesComeFromTheSelectedSitesCopy() = runBlocking {
        val store = InMemoryLocalStore()
        val r = repo(store)
        r.download(1)
        val a = store.site(1)!!
        // The same plan id later saved in site 2 with other tiles (fictitious copy).
        val plan = a.floorPlans.single()
        store.replaceSite(SiteSnapshot(
            site = br.com.fieldcompanion.data.model.Site(2, "Branch Test", ""), syncedAtMillis = 9_000, devices = emptyList(),
            racks = emptyList(), floorPlans = listOf(plan.copy(siteId = 2, background = null)),
            tiles = listOf(a.tiles.first().copy(id = 900, target = null, label = "B only")),
        ))
        online.value = false
        val fresh = repo(store)
        assertEquals(listOf(2L), fresh.floorPlans().filter { it.id == plan.id }.map { it.siteId }) // one per id, newest
        assertEquals(a.tiles.map { it.id }, fresh.tiles(1, plan.id).map { it.id })              // selection of A: A's tiles
        assertEquals(listOf(900L), fresh.tiles(2, plan.id).map { it.id })
    }

    @Test fun aCancellationAfterTheCommitStillUpdatesCacheAndDownloads() = runBlocking {
        val inner = InMemoryLocalStore()
        var cancelAfterCommit = false
        val store = object : LocalStore by inner {
            override suspend fun stageSite(siteId: Long): br.com.fieldcompanion.data.local.SiteStaging {
                val staging = inner.stageSite(siteId)
                return object : br.com.fieldcompanion.data.local.SiteStaging by staging {
                    override suspend fun commit(snapshot: SiteSnapshot) {
                        staging.commit(snapshot)
                        if (cancelAfterCommit) throw CancellationException("left the screen right after the commit")
                    }
                }
            }
        }
        val r = repo(store)
        r.download(1)
        online.value = false
        assertEquals("RT-01", r.deviceDetail(100)!!.device.name) // offline index of the first copy cached
        online.value = true
        netbox.devices[0] = netbox.devices[0].copy(name = "RT-01-NEW")
        now = 2_000
        cancelAfterCommit = true
        assertTrue(runCatching { r.runDownload(1) }.exceptionOrNull() is CancellationException)
        assertEquals(2_000L, inner.downloads().single().syncedAtMillis)        // published
        assertEquals(2_000L, r.downloads.value.getValue(1).syncedAtMillis)    // memory follows it
        online.value = false
        assertEquals("RT-01-NEW", r.deviceDetail(100)!!.device.name)          // cache invalidated
    }

    @Test fun aCancellationDuringThePublishStepStillUpdatesCacheAndDownloads() = runBlocking {
        val inner = InMemoryLocalStore()
        var cancelOnRead: kotlinx.coroutines.Job? = null
        val store = object : LocalStore by inner {
            override suspend fun downloads(): List<br.com.fieldcompanion.data.model.SiteDownload> {
                val list = inner.downloads()
                // replaceSite returned: the download is cancelled while memory is being updated.
                cancelOnRead?.let { cancelOnRead = null; it.cancel(); kotlinx.coroutines.yield() }
                return list
            }
        }
        val r = repo(store)
        r.download(1)
        online.value = false
        assertEquals("RT-01", r.deviceDetail(100)!!.device.name)
        online.value = true
        netbox.devices[0] = netbox.devices[0].copy(name = "RT-01-NEW")
        now = 2_000
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { r.runDownload(1) }
        cancelOnRead = job
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(2_000L, inner.downloads().single().syncedAtMillis)
        assertEquals(2_000L, r.downloads.value.getValue(1).syncedAtMillis)   // used to stay on 1_000
        online.value = false
        assertEquals("RT-01-NEW", r.deviceDetail(100)!!.device.name)
    }

    @Test fun workListPersistsInTheStore() = runBlocking {
        val store = InMemoryLocalStore()
        val r = repo(store)
        val item = r.searchDevices("RT-01", DeviceFilters(), 50, 0).items.single()
        r.addToWorkList(item)
        r.setChecked(100, true)
        withTimeout(2_000) { while (store.workList().singleOrNull()?.checked != true) delay(10) }
        val again = repo(store)
        assertEquals(listOf(100L), again.workList.value.map { it.deviceId })
        assertEquals("R-01", again.workList.value.single().snapshot.rackName)
        assertEquals(listOf(100L), again.workListItems(listOf(100)).map { it.device.id })
    }

    private companion object {
        const val TOKEN = "0123456789abcdef0123456789abcdef01234567" // fictitious v1 token
    }
}
