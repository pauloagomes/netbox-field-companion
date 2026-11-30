package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.local.LocalStore
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.DownloadStage
import br.com.fieldcompanion.data.model.DownloadSpace
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.model.TraceStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Full site copies (issue #4) against [FakeNetBox45] over local HTTPS. Fictitious data only. */
class FullSiteDownloadTest {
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

    private suspend fun repo(
        store: LocalStore = InMemoryLocalStore(),
        downloadPageSize: Int = 1000,
        downloadLimits: FetchLimits = FetchLimits.DOWNLOAD,
        retry: RetryPolicy = RetryPolicy(sleep = { https.retrySleeps += it }),
    ) = NetBoxFieldRepository(
        NetBoxClient(https.baseUrl, TOKEN, https.transport, retryPolicy = retry), store, scope,
        connection = online, clock = { now }, downloadLimits = downloadLimits,
        downloadPageSize = downloadPageSize, downloadPagePauseMillis = 0,
    ).also { it.awaitReady() }

    private suspend fun NetBoxFieldRepository.download(siteId: Long): DownloadEvent {
        val event = scope.async(start = CoroutineStart.UNDISPATCHED) { downloadEvents.first { it.siteId == siteId } }
        runCatching { runDownload(siteId) }
        return withTimeout(10_000) { event.await() }
    }

    private fun requested(path: String) = netbox.requests.mapNotNull { it.requestUrl }.filter { it.encodedPath == "/api/$path" }
    private fun pages(path: String) = requested(path).filter { it.queryParameter("limit") != "1" }

    @Test fun theCopyHasPortsCablesMappingsEveryIpAndLocations() = runBlocking {
        val store = InMemoryLocalStore()
        val r = repo(store)
        assertEquals(DownloadEvent.Completed(1, 1_000), r.download(1))
        assertTrue(store.hasConnections(1))
        assertEquals(listOf("Gi0/0"), store.devicePorts(1, 100).map { it.name })
        assertEquals(listOf(PortKind.FRONT_PORT to "Port 1", PortKind.REAR_PORT to "Rear 1"), store.devicePorts(1, 102).map { it.kind to it.name })
        val gi00 = store.port(1, PortKind.INTERFACE, 1000)!!
        assertEquals(500L to "A", gi00.cableId to gi00.cableEnd)
        assertEquals("SW-01 · Gi1/0/1", gi00.peerLabel)
        assertEquals(listOf("A" to 1000L, "B" to 3000L), store.terminations(1, 500).map { it.end to it.objectId })
        assertEquals(4000L, store.mappingsOfFront(1, 3000).single().rearPortId)
        assertEquals(listOf("192.0.2.2/24", "198.51.100.7/24"), store.deviceAddresses(1, 101).map { it.address })
        assertEquals("sw-01.example.test", store.deviceAddresses(1, 101)[1].dnsName)
        val saved = store.site(1)!!
        assertEquals(listOf(7L to null, 8L to 7L), saved.locations.map { it.id to it.parentId })
        val sizes = store.downloadedSites().single().counts
        assertEquals(listOf(2, 1, 1, 2), listOf(sizes.interfaces, sizes.frontPorts, sizes.rearPorts, sizes.cables))

        // Lean requests: one page of up to 1000 with only the fields the copy keeps.
        for (path in listOf("dcim/interfaces/", "dcim/front-ports/", "dcim/rear-ports/", "dcim/cables/", "dcim/devices/", "dcim/locations/")) {
            val page = pages(path).single()
            assertEquals("1000", page.queryParameter("limit"))
            assertTrue("$path has fields", page.queryParameter("fields")!!.split(',').containsAll(listOf("id")))
        }
        assertTrue(pages("dcim/front-ports/").single().queryParameter("fields")!!.contains("rear_ports"))
        assertTrue(pages("dcim/cables/").single().queryParameter("fields")!!.contains("a_terminations"))
        assertTrue(r.downloadProgress.value.isEmpty())
    }

    @Test fun offlineTheDeviceShowsPortsAndTheTraceMatchesNetBox() = runBlocking {
        val store = InMemoryLocalStore()
        val r = repo(store)
        val onlineTrace = r.trace(1000, PortKind.INTERFACE) // NetBox's own trace endpoint
        r.download(1)
        online.value = false
        val sent = netbox.requests.size
        assertEquals(listOf("Gi0/0"), r.deviceDetail(100)!!.interfaces!!.map { it.name })
        val offlineTrace = r.trace(1000, PortKind.INTERFACE)
        assertEquals(onlineTrace, offlineTrace)
        assertEquals(
            listOf("RT-01 Gi0/0", "Cable C-500", "PP-01 Port 1 → Rear 1", "Cable C-501", "SW-01 Gi1/0/1"),
            offlineTrace.map { if (it is TraceStep.Endpoint) "${it.device.name} ${it.port}" else (it as TraceStep.Cable).label },
        )
        // From the patch panel's front port: the whole path from its origin, like NetBox's paths/.
        assertEquals(offlineTrace, r.trace(3000, PortKind.FRONT_PORT))
        assertEquals(sent, netbox.requests.size) // nothing asked from NetBox
    }

    @Test fun pagesFollowWhatTheServerReturnsWhenItsMaxPageSizeIsSmaller() = runBlocking {
        netbox.extraInterfaces += (5000L until 5023L)
        netbox.maxPageSize = 7 // the administrator set MAX_PAGE_SIZE below our 1000
        val store = InMemoryLocalStore()
        assertTrue(repo(store).download(1) is DownloadEvent.Completed)
        assertEquals(25, store.downloadedSites().single().counts.interfaces)
        assertEquals(listOf("0", "7", "14", "21"), pages("dcim/interfaces/").map { it.queryParameter("offset") })
        // And our own smaller page size works the same way.
        netbox.maxPageSize = 0
        netbox.requests.clear()
        now = 2_000
        assertTrue(repo(store, downloadPageSize = 10).download(1) is DownloadEvent.Completed)
        assertEquals(listOf("0", "10", "20"), pages("dcim/interfaces/").map { it.queryParameter("offset") })
        assertEquals(25, store.downloadedSites().single().counts.interfaces)
    }

    @Test fun throttlingWaitsAsToldAndGivesUpWithoutTouchingTheCopy() = runBlocking {
        val store = InMemoryLocalStore()
        var throttled = 2
        netbox.override = { req ->
            if (req.requestUrl!!.encodedPath == "/api/dcim/cables/" && throttled > 0) {
                throttled--
                if (throttled == 1) MockResponse().setResponseCode(429).setHeader("Retry-After", "3")
                else MockResponse().setResponseCode(503) // no Retry-After: backoff
            } else null
        }
        assertTrue(repo(store).download(1) is DownloadEvent.Completed)
        assertEquals(listOf(3_000L, 2_000L), https.retrySleeps) // Retry-After, then the second backoff step
        val before = store.site(1)

        // Throttling that never clears: four retries, then the download fails and keeps the copy.
        https.retrySleeps.clear()
        netbox.override = { req -> if (req.requestUrl!!.encodedPath == "/api/dcim/cables/") MockResponse().setResponseCode(429) else null }
        now = 2_000
        assertEquals(DownloadEvent.Failed(1, FieldError.Server(429)), repo(store).download(1))
        assertEquals(4, https.retrySleeps.size)
        assertEquals(before, store.site(1))
        assertTrue(store.hasConnections(1))

        // A Retry-After longer than the cap is not waited for at all.
        https.retrySleeps.clear()
        netbox.override = { req ->
            if (req.requestUrl!!.encodedPath == "/api/dcim/cables/") MockResponse().setResponseCode(503).setHeader("Retry-After", "3600") else null
        }
        assertEquals(DownloadEvent.Failed(1, FieldError.Server(503)), repo(store).download(1))
        assertTrue(https.retrySleeps.isEmpty())
    }

    @Test fun a403AtAnyStageKeepsThePreviousCopy() = runBlocking {
        val store = InMemoryLocalStore()
        repo(store).download(1)
        val before = store.site(1)
        val ports = store.devicePorts(1, 102)
        netbox.devices[1] = netbox.devices[1].copy(name = "SW-01-NEW") // the next copy would differ
        for (path in listOf("dcim/locations/", "dcim/interfaces/", "dcim/rear-ports/", "dcim/cables/", "ipam/ip-addresses/")) {
            netbox.override = { req -> if (req.requestUrl!!.encodedPath == "/api/$path" && req.requestUrl!!.queryParameter("limit") != "1") MockResponse().setResponseCode(403) else null }
            now += 1_000
            assertEquals(path, DownloadEvent.Failed(1, FieldError.Unauthorized), repo(store).download(1))
            assertEquals(before, store.site(1))
            assertEquals(ports, store.devicePorts(1, 102))
            assertEquals(1_000L, store.downloads().single().syncedAtMillis)
        }
    }

    @Test fun overTheBudgetFailsAndKeepsTheCopy() = runBlocking {
        val store = InMemoryLocalStore()
        repo(store).download(1)
        val before = store.site(1)
        now = 2_000
        val tight = FetchLimits.DOWNLOAD.copy(maxRequests = 12) // the counts and a few lists only
        assertEquals(DownloadEvent.Failed(1, FieldError.Server()), repo(store, downloadLimits = tight).download(1))
        assertEquals(before, store.site(1))
        assertTrue(store.hasConnections(1))
    }

    @Test fun cancellingMidDownloadReportsItAndKeepsTheCopy() = runBlocking {
        val store = InMemoryLocalStore()
        val r = repo(store)
        r.download(1)
        val before = store.site(1)
        netbox.override = { req ->
            val url = req.requestUrl!!
            if (url.encodedPath == "/api/dcim/cables/" && url.queryParameter("limit") != "1") MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) else null
        }
        now = 2_000
        val event = scope.async(start = CoroutineStart.UNDISPATCHED) { r.downloadEvents.first() }
        r.startDownload(1)
        withTimeout(5_000) { while (r.downloadProgress.value[1]?.stage != DownloadStage.CABLES) delay(10) }
        r.cancelDownload(1)
        assertEquals(DownloadEvent.Cancelled(1), withTimeout(5_000) { event.await() })
        assertEquals(before, store.site(1))
        assertTrue(store.hasConnections(1))
        assertTrue(r.downloadsInProgress.value.isEmpty() && r.downloadProgress.value.isEmpty())
    }

    @Test fun theSwapIsAtomicWhenTheCommitFails() = runBlocking {
        val inner = InMemoryLocalStore()
        repo(inner).download(1)
        val before = inner.site(1)
        val ports = inner.devicePorts(1, 100)
        val failing = inner.onCommit { _, _ -> throw IllegalStateException("disk full") }
        now = 2_000
        assertTrue(repo(failing).download(1) is DownloadEvent.Failed)
        assertEquals(before, inner.site(1))
        assertEquals(ports, inner.devicePorts(1, 100))
        assertEquals(1_000L, inner.downloads().single().syncedAtMillis)
    }

    @Test fun notEnoughSpaceStopsBeforeReadingTheSite() = runBlocking {
        val inner = InMemoryLocalStore()
        val small = object : LocalStore by inner {
            override suspend fun freeBytes(): Long = 1_000
        }
        val r = repo(small)
        val estimate = r.downloadEstimate(1)
        assertEquals(false, estimate.fitsInFreeSpace)
        assertEquals(5, estimate.counts.devices)
        val event = r.download(1)
        assertTrue(event is DownloadEvent.NotEnoughSpace)
        assertTrue(pages("dcim/interfaces/").isEmpty())
        assertFalse(inner.downloads().any { it.siteId == 1L })
    }

    @Test fun aHugeRetryAfterGivesUpWithoutAnOverflowedWait() = runBlocking {
        val store = InMemoryLocalStore()
        for (value in listOf("99999999999", "999999999999999999999999")) {
            https.retrySleeps.clear()
            netbox.override = { req ->
                if (req.requestUrl!!.encodedPath == "/api/dcim/cables/") MockResponse().setResponseCode(429).setHeader("Retry-After", value) else null
            }
            assertEquals(value, DownloadEvent.Failed(1, FieldError.Server(429)), repo(store).download(1))
            assertTrue(value, https.retrySleeps.isEmpty()) // never a negative or overflowed delay
        }
    }

    @Test fun unknownFreeSpaceDoesNotDownloadAndTheReserveIsCheckedBetweenPages() = runBlocking {
        val inner = InMemoryLocalStore()
        repo(inner).download(1)
        val before = inner.site(1)
        // Free space that can't be read: the estimate says it doesn't fit, and the download stops.
        val unknown = object : LocalStore by inner {
            override suspend fun freeBytes(): Long? = null
        }
        val r = repo(unknown)
        assertFalse(r.downloadEstimate(1).fitsInFreeSpace)
        now = 2_000
        val event = r.download(1) as DownloadEvent.NotEnoughSpace
        assertFalse(event.freeSpaceKnown)
        assertEquals(before, inner.site(1))

        // Enough at the start, then the phone fills up mid-download: stopped above the reserve.
        var free = 10L * 1024 * 1024 * 1024
        val filling = object : LocalStore by inner {
            override suspend fun freeBytes(): Long = free
        }
        netbox.override = { req ->
            if (req.requestUrl!!.encodedPath == "/api/dcim/interfaces/" && req.requestUrl!!.queryParameter("limit") != "1") {
                free = 50L * 1024 * 1024
            }
            null
        }
        val stopped = repo(filling).download(1) as DownloadEvent.NotEnoughSpace
        assertEquals(DownloadSpace.RESERVE_BYTES, stopped.neededBytes)
        assertEquals(before, inner.site(1))
        assertTrue(inner.hasConnections(1))
    }

    @Test fun nestedObjectsCountAgainstTheBudgetAndLongTextIsCut() = runBlocking {
        val store = InMemoryLocalStore()
        // One interface with 5,000 link peers: few objects at the top level, many inside.
        val peers = (1..5_000).joinToString(",") { """{"id": $it, "name": "p$it", "device": {"id": 101, "name": "SW-01"}}""" }
        netbox.override = { req ->
            val url = req.requestUrl!!
            if (url.encodedPath == "/api/dcim/interfaces/" && url.queryParameter("limit") != "1") {
                MockResponse().setHeader("Content-Type", "application/json").setBody(
                    """{"count": 1, "next": null, "previous": null, "results": [{"id": 1000, "name": "Gi0/0",
                    "device": {"id": 100, "name": "RT-01"}, "cable": null, "link_peers": [$peers], "link_peers_type": "dcim.interface"}]}""",
                )
            } else null
        }
        val tight = FetchLimits.DOWNLOAD.copy(maxItems = 2_000)
        assertEquals(DownloadEvent.Failed(1, FieldError.Server()), repo(store, downloadLimits = tight).download(1))
        assertTrue(store.downloads().isEmpty())

        // A 5,000-character description is kept as its first 1,024 characters.
        val long = "x".repeat(5_000)
        netbox.override = { req ->
            val url = req.requestUrl!!
            if (url.encodedPath == "/api/dcim/cables/" && url.queryParameter("limit") != "1") {
                MockResponse().setHeader("Content-Type", "application/json").setBody(
                    """{"count": 1, "next": null, "previous": null, "results": [{"id": 500, "label": "C-500", "description": "$long",
                    "a_terminations": [], "b_terminations": []}]}""",
                )
            } else null
        }
        assertTrue(repo(store).download(1) is DownloadEvent.Completed)
        assertEquals(NetBoxFieldRepository.MAX_TEXT_CHARS, store.cable(1, 500)!!.description!!.length)
    }

    @Test fun catalogAndRegionsComeFromNetBoxWithTheSavedMark() = runBlocking {
        val store = InMemoryLocalStore()
        val r = repo(store)
        r.download(1)
        val page = r.sitesCatalog("", null, 50, 0)
        assertEquals(listOf("HQ Test", "Branch Test"), page.items.map { it.site.name })
        assertTrue(page.items.first().isDownloaded && !page.items.last().isDownloaded)
        assertEquals("North", page.items.first().region?.name)
        assertEquals("Offices", page.items.first().groupName)
        assertNotNull(requested("dcim/sites/").last().queryParameter("fields"))
        assertEquals(listOf("HQ Test"), r.sitesCatalog("", 31, 50, 0).items.map { it.site.name })
        assertEquals(listOf("North", "North-East"), r.siteRegions().map { it.name })
        online.value = false
        assertEquals(FieldError.Offline, runCatching { r.sitesCatalog("", null, 50, 0) }.exceptionOrNull())
    }

    @Test fun progressRunsThroughTheStagesOfARealDownload() = runBlocking {
        val r = repo()
        val stages = mutableListOf<DownloadStage>()
        val watcher = scope.launch(Dispatchers.Unconfined) { r.downloadProgress.collect { m -> m[1]?.let { stages += it.stage } } }
        r.download(1)
        watcher.cancel()
        val order = stages.distinct()
        assertEquals(order.sortedBy { it.ordinal }, order) // never goes back
        assertTrue(order.containsAll(listOf(DownloadStage.SITE, DownloadStage.INTERFACES, DownloadStage.CABLES)))
    }

    private companion object {
        const val TOKEN = "abcdef0123456789abcdef0123456789abcdef01" // fictitious v1 token
    }
}
