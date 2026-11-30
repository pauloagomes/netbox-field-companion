package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.local.LocalStore
import br.com.fieldcompanion.data.model.DeviceFilters
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.model.TraceStep
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Security review of stage 5: one budget per operation, geometry limits and a linear trace.
 * Fictitious NetBox over local HTTPS only.
 */
class ResponseLimitsTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var https: HttpsTestServer
    private val netbox = FakeNetBox45()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val online = MutableStateFlow(true)

    @Before fun start() {
        https = HttpsTestServer(temp.root)
        https.server.dispatcher = netbox
    }

    @After fun stop() {
        scope.cancel()
        https.shutdown()
    }

    private suspend fun repo(
        store: LocalStore,
        read: FetchLimits = FetchLimits.READ,
        download: FetchLimits = FetchLimits.DOWNLOAD,
        clock: () -> Long = { 1_000L },
    ) = NetBoxFieldRepository(
        https.client(TOKEN), store, scope, connection = online, clock = clock, pageSize = 2,
        readLimits = read, downloadLimits = download, downloadPageSize = 2, downloadPagePauseMillis = 0,
    ).also { it.awaitReady() }

    private suspend fun NetBoxFieldRepository.download(siteId: Long): DownloadEvent {
        val event = scope.async(start = CoroutineStart.UNDISPATCHED) { downloadEvents.first { it.siteId == siteId } }
        runDownload(siteId)
        return withTimeout(10_000) { event.await() }
    }

    private suspend fun errorOf(block: suspend () -> Unit): FieldError =
        try { block(); throw AssertionError("expected a FieldError") } catch (e: FieldError) { e }

    private fun RecordedRequest.isPath(path: String) = requestUrl!!.encodedPath == "/api/$path"

    /** Saves a good copy, then checks that [attempt] fails and leaves it untouched. */
    private suspend fun assertKeepsCopy(store: InMemoryLocalStore, attempt: suspend () -> DownloadEvent) {
        val before = store.site(1)!!
        val event = attempt()
        assertEquals(DownloadEvent.Failed(1, FieldError.Server()), event)
        assertEquals(before, store.site(1))
        assertEquals(1_000L, store.downloads().single().syncedAtMillis)
    }

    private fun page(results: String, count: Int) = MockResponse().setHeader("Content-Type", "application/json")
        .setBody("""{"count": $count, "next": null, "previous": null, "results": [$results]}""")

    private fun device(id: Long, description: String = "") =
        """{"id": $id, "name": "PAD-$id", "role": {"id": 2, "name": "Switch", "slug": "switch"},
           "device_type": {"id": 10, "model": "Model 10"}, "site": {"id": 1, "name": "HQ Test"},
           "rack": null, "position": null, "face": null, "primary_ip": null, "asset_tag": null,
           "description": "$description"}"""

    /* ---------- 1. one budget per operation ---------- */

    @Test fun anOversizedLastPageIsRefusedAndTheCopyStays() = runBlocking {
        val store = InMemoryLocalStore()
        repo(store).download(1)
        // Last page (offset 4) larger than the 8 MiB page limit.
        netbox.override = { req ->
            if (req.isPath("dcim/devices/") && req.requestUrl!!.queryParameter("offset") == "4") {
                page(device(105, "x".repeat(9 * 1024 * 1024)), count = 5)
            } else null
        }
        assertKeepsCopy(store) { repo(store).download(1) }
        // Last page within the page limit but past what is left of the operation's byte budget.
        netbox.override = { req ->
            if (req.isPath("dcim/devices/") && req.requestUrl!!.queryParameter("offset") == "4") {
                page(device(105, "x".repeat(300_000)), count = 5)
            } else null
        }
        assertKeepsCopy(store) { repo(store, download = FetchLimits.DOWNLOAD.copy(maxBytes = 200_000)).download(1) }
        // More results than the requested limit on the last page.
        netbox.override = { req ->
            if (req.isPath("dcim/devices/") && req.requestUrl!!.queryParameter("offset") == "4") {
                page((105L..110L).joinToString(",") { device(it) }, count = 5)
            } else null
        }
        assertKeepsCopy(store) { repo(store).download(1) }
    }

    @Test fun itemsRequestsAndTimeAreCountedOverTheWholeDownload() = runBlocking {
        val store = InMemoryLocalStore()
        repo(store).download(1)
        // Each list stays small, but together they pass the budget (IP and tile batches included).
        assertKeepsCopy(store) { repo(store, download = FetchLimits.DOWNLOAD.copy(maxItems = 8)).download(1) }
        assertKeepsCopy(store) { repo(store, download = FetchLimits.DOWNLOAD.copy(maxRequests = 6)).download(1) }
        val ticking = AtomicLong(1_000)
        assertKeepsCopy(store) {
            repo(store, download = FetchLimits.DOWNLOAD.copy(maxMillis = 5_000), clock = { ticking.addAndGet(1_000) }).download(1)
        }
        // The default budget still downloads the site.
        assertTrue(repo(store).download(1) is DownloadEvent.Completed)
    }

    @Test fun aScreenReadHasItsOwnBudget() = runBlocking {
        val r = repo(InMemoryLocalStore(), read = FetchLimits.READ.copy(maxRequests = 2))
        // Device detail needs more than two requests (device, type, site, plans, tiles, ports).
        assertEquals(FieldError.Server(), errorOf { r.deviceDetail(100) })
        // A new operation starts a new budget.
        assertEquals(listOf("R-01"), r.racks(1).map { it.name })
    }

    /* ---------- 2. geometry ---------- */

    @Test fun absurdSizesFromNetBoxAreRefusedOnlineAndNeverSaved() = runBlocking {
        val store = InMemoryLocalStore()
        val r = repo(store)
        r.download(1)
        netbox.override = { req ->
            if (req.isPath("dcim/racks/")) page("""{"id": 11, "name": "R-01", "site": {"id": 1}, "u_height": 1000000000}""", 1) else null
        }
        assertEquals(FieldError.Server(), errorOf { r.racks(1) })
        assertKeepsCopy(store) { r.download(1) }
        netbox.override = { req ->
            if (req.isPath("plugins/map/floorplans/")) {
                page("""{"id": 50, "site": {"id": 1}, "name": "Huge", "grid_width": 2000000000, "grid_height": 2000000000, "tile_size": 2000000000}""", 1)
            } else null
        }
        assertEquals(FieldError.Server(), errorOf { r.floorPlans() })
        assertKeepsCopy(store) { r.download(1) }
        netbox.override = { req ->
            if (req.isPath("dcim/devices/")) page(device(100).replace("\"position\": null", "\"position\": 5000.0").replace("\"rack\": null", "\"rack\": {\"id\": 11, \"name\": \"R-01\"}"), 1)
            else null
        }
        assertEquals(FieldError.Server(), errorOf { r.searchDevices("PAD", DeviceFilters(), 50, 0) })
        netbox.override = { req ->
            if (req.isPath("plugins/map/floorplan-tiles/")) {
                page("""{"id": 60, "floorplan": {"id": 50}, "x_position": 0, "y_position": 0, "width": 1000000000, "height": 1, "tile_type": "rack"}""", 1)
            } else null
        }
        assertKeepsCopy(store) { r.download(1) }
    }

    /* ---------- 3. trace ---------- */

    private fun port(id: Long, device: Long, name: String) =
        """{"id": $id, "url": "https://netbox.example.test/api/dcim/rear-ports/$id/", "name": "$name", "device": {"id": $device, "name": "D-$device"}}"""

    @Test fun longTracesAreBuiltOnceAndBounded() = runBlocking {
        val r = repo(InMemoryLocalStore())
        // 300 port hops on the same device (no cables): one endpoint, every name joined once.
        val hops = (1L..300L).joinToString(",") { "[${port(it, 102, "P$it")}]" }
        netbox.override = { req ->
            if (req.isPath("dcim/rear-ports/4000/paths/")) MockResponse().setBody("""[{"id": 1, "path": [$hops], "is_active": true, "is_complete": true}]""")
            else null
        }
        val ends = r.trace(4000, PortKind.REAR_PORT).filterIsInstance<TraceStep.Endpoint>()
        assertEquals(1, ends.size)
        assertEquals((1..300).joinToString(" → ") { "P$it" }, ends.single().port)
        // More segments than any real path: refused.
        val segment = """[[${port(1, 100, "a")}], null, [${port(2, 101, "b")}]]"""
        netbox.override = { req ->
            if (req.isPath("dcim/interfaces/1000/trace/")) MockResponse().setBody("[" + List(129) { segment }.joinToString(",") + "]") else null
        }
        assertEquals(FieldError.Server(), errorOf { r.trace(1000, PortKind.INTERFACE) })
        // Names too long in total: refused.
        val longName = "n".repeat(5_000)
        val long = List(5) { i -> "[[${port(i * 2L, 100, longName)}], null, [${port(i * 2L + 1, 101, longName)}]]" }
        netbox.override = { req ->
            if (req.isPath("dcim/interfaces/1000/trace/")) MockResponse().setBody("[" + long.joinToString(",") + "]") else null
        }
        assertEquals(FieldError.Server(), errorOf { r.trace(1000, PortKind.INTERFACE) })
    }

    private companion object {
        const val TOKEN = "0011223344556677889900112233445566778899" // fictitious v1 token
    }
}
