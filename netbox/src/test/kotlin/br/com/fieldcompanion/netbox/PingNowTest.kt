package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.model.DeviceIp
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.PingOutcome
import br.com.fieldcompanion.data.model.PingResult
import java.time.Instant
import java.util.concurrent.TimeUnit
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
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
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

/** netbox-ping `ping-now` (the app's only inventory write) against a fictitious NetBox over local HTTPS. */
class PingNowTest {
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

    private suspend fun repo(pingTimeoutMillis: Long = NetBoxClient.PING_TIMEOUT_MILLIS, store: InMemoryLocalStore = InMemoryLocalStore()) =
        NetBoxFieldRepository(https.client(TOKEN, pingTimeoutMillis), store, scope, connection = online, clock = { 1_000L }, pageSize = 2)
            .also { it.awaitReady() }

    private fun RecordedRequest.isPingNow() = path == "/api/$PING_PATH"

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private fun answerPing(response: () -> MockResponse) {
        netbox.override = { req -> if (req.isPingNow()) response() else null }
    }

    private val answered = """{"id": 3, "ip_address": 2, "is_reachable": true, "response_time_ms": 0.83, "dns_name": "",
        "last_checked": "2026-11-28T19:26:22.807216Z", "last_seen": "2026-11-28T19:26:22.807216Z",
        "uptime_24h": 100.0, "uptime_7d": 100.0, "uptime_30d": 100.0, "uptime_all_time": 100.0}"""

    @Test fun anAnsweredPingIsReportedWithTimeAndTheExactRequest() = runBlocking {
        answerPing { json(200, answered) }
        val outcome = repo().ping(2)
        assertEquals(PingOutcome.Done(PingResult(true, 0.83, Instant.parse("2026-11-28T19:26:22.807216Z").toEpochMilli())), outcome)
        val request = netbox.requests.single { it.isPingNow() }
        assertEquals("POST", request.method)
        assertEquals("""{"ip_address":2}""", request.body.readUtf8())
        assertTrue(request.getHeader("Content-Type")!!.startsWith("application/json"))
        assertEquals("Token $TOKEN", request.getHeader("Authorization"))
        assertNull(request.requestUrl!!.query)
    }

    @Test fun noAnswerIsNotAnError() = runBlocking {
        answerPing { json(200, """{"id": 3, "ip_address": 2, "is_reachable": false, "response_time_ms": null, "last_checked": "2026-11-28T19:30:00Z"}""") }
        val outcome = repo().ping(2) as PingOutcome.Done
        assertFalse(outcome.result.answered)
        assertNull(outcome.result.responseTimeMs)
        assertEquals(Instant.parse("2026-11-28T19:30:00Z").toEpochMilli(), outcome.result.checkedAtMillis)
    }

    @Test fun eachErrorHasItsOwnOutcome() = runBlocking {
        val r = repo()
        answerPing { json(403, """{"detail": "You do not have permission to perform this action."}""") } // read-only token
        assertEquals(PingOutcome.NoPermission, r.ping(2))
        answerPing { json(404, """{"ip_address": "IP address 99 not found."}""") }
        assertEquals(PingOutcome.IpNotFound, r.ping(99))
        assertTrue(r.pingAvailable.value) // an unknown IP doesn't hide ping
        answerPing { json(503, """{"detail": "Jump host unreachable"}""") }
        assertEquals(PingOutcome.PingerUnavailable, r.ping(2))
        answerPing { json(401, """{"detail": "Invalid token."}""") }
        assertEquals(PingOutcome.Failed(FieldError.Unauthorized), r.ping(2))
        answerPing { json(400, """{"ip_address": "An IP address ID (integer) is required."}""") }
        assertEquals(PingOutcome.Failed(FieldError.Server(400)), r.ping(2))
        answerPing { json(200, """{"not": "a ping result"}""") }
        assertEquals(PingOutcome.Failed(FieldError.Server()), r.ping(2))
        assertTrue(r.pingAvailable.value)
    }

    @Test fun aMissingPluginOrRouteHidesPing() = runBlocking {
        // No netbox-ping at all: Django's 404 page, not the plugin's JSON.
        val missing = repo()
        answerPing { MockResponse().setResponseCode(404).setHeader("Content-Type", "text/html").setBody("<h1>Page not found</h1>") }
        assertEquals(PingOutcome.NotSupported, missing.ping(2))
        assertFalse(missing.pingAvailable.value)
        // netbox-ping without ping-now: the path reaches the detail view, which has no POST.
        val old = repo()
        answerPing { json(405, """{"detail": "Method \"POST\" not allowed."}""") }
        assertEquals(PingOutcome.NotSupported, old.ping(2))
        assertFalse(old.pingAvailable.value)
        // A JSON 404 without the plugin's ip_address key is a missing route too.
        val other = repo()
        answerPing { json(404, """{"detail": "Not found."}""") }
        assertEquals(PingOutcome.NotSupported, other.ping(2))
    }

    @Test fun aSlowPingTimesOutAsOffline() = runBlocking {
        answerPing { MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) }
        val started = System.nanoTime()
        assertEquals(PingOutcome.Failed(FieldError.Offline), repo(pingTimeoutMillis = 500).ping(2))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000) // its own timeout, not the call default
    }

    @Test fun theDefaultPingTimeoutIsLongerThanTheReadTimeout() {
        assertEquals(60_000L, NetBoxClient.PING_TIMEOUT_MILLIS)
    }

    @Test fun cancellingAPingStopsItWithoutAnOutcome() = runBlocking {
        answerPing { MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) }
        val r = repo()
        val thrown = CompletableDeferred<Throwable?>()
        val job = scope.launch {
            try { r.ping(2); thrown.complete(null) } catch (t: Throwable) { thrown.complete(t); throw t }
        }
        delay(200)
        job.cancelAndJoin()
        assertTrue(thrown.await() is CancellationException)
    }

    @Test fun offlineThereIsNoPingAndNoRequest() = runBlocking {
        val r = repo()
        online.value = false
        val sent = netbox.requests.size
        assertEquals(PingOutcome.Failed(FieldError.Offline), r.ping(2))
        assertEquals(sent, netbox.requests.size)
    }

    @Test fun onlyTheAppsThreeWritesAreAllowed() {
        val api = https.baseUrl.toHttpUrl().resolve("api/")!!
        fun url(path: String) = api.resolve(path)!!
        // Signed in with a token this app created (id 7).
        val own = NetBoxClient(https.baseUrl, TOKEN, https.transport, ownedTokenId = 7)
        assertTrue(own.isAllowed("GET", url("dcim/devices/")))
        assertTrue(own.isAllowed("POST", url(PING_PATH)))
        assertTrue(own.isAllowed("DELETE", url("users/tokens/7/")))
        assertFalse(own.isAllowed("DELETE", url("users/tokens/8/")))          // another user's or a pasted token
        assertFalse(own.isAllowed("DELETE", url("users/tokens/7/?x=1")))
        assertFalse(own.isAllowed("DELETE", url("users/tokens/")))
        assertFalse(own.isAllowed("POST", url("users/tokens/provision/")))     // only the sign-in client provisions
        for (method in listOf("PUT", "PATCH")) {
            assertFalse(own.isAllowed(method, url(PING_PATH)))
            assertFalse(own.isAllowed(method, url("users/tokens/7/")))
        }
        assertFalse(own.isAllowed("DELETE", url(PING_PATH)))
        for (path in listOf("dcim/devices/", "plugins/netbox-ping/ping-results/", "plugins/netbox-ping/ping-results/3/reset-uptime/",
            "plugins/netbox-ping/ping-results/ping-now/extra/", "ipam/ip-addresses/2/", "users/tokens/")) {
            assertFalse(path, own.isAllowed("POST", url(path)))
        }
        assertFalse(own.isAllowed("POST", url("$PING_PATH?ip_address=2")))
        assertFalse(own.isAllowed("POST", "https://elsewhere.invalid/api/$PING_PATH".toHttpUrl()))
        // A pasted token (no owned id) can't delete any token.
        val pasted = https.client(TOKEN)
        assertFalse(pasted.isAllowed("DELETE", url("users/tokens/7/")))
        assertTrue(pasted.isAllowed("POST", url(PING_PATH)))
        // The sign-in client (no token) may only provision this device's token.
        val signIn = NetBoxClient(https.baseUrl, "", https.transport, anonymous = true)
        assertTrue(signIn.isAllowed("POST", url("users/tokens/provision/")))
        assertFalse(signIn.isAllowed("POST", url("users/tokens/provision/?x=1")))
        assertFalse(signIn.isAllowed("GET", url("status/")))
        assertFalse(signIn.isAllowed("POST", url(PING_PATH)))
        assertFalse(signIn.isAllowed("DELETE", url("users/tokens/7/")))
    }

    @Test fun thePrimaryIpIsMarkedByIdNotByAddress() = runBlocking {
        // The same address in two VRFs: only NetBox's primary IP id (2) is the primary.
        netbox.override = { req ->
            if (req.requestUrl!!.encodedPath == "/api/ipam/ip-addresses/") json(200, """{"count": 2, "next": null, "previous": null, "results": [
                {"id": 9, "address": "192.0.2.2/24", "assigned_object_type": "dcim.interface", "assigned_object": {"id": 1011, "name": "y", "device": {"id": 101, "name": "SW-01"}}},
                {"id": 2, "address": "192.0.2.2/24", "assigned_object_type": "dcim.interface", "assigned_object": {"id": 1010, "name": "x", "device": {"id": 101, "name": "SW-01"}}}]}""")
            else null
        }
        val r = repo()
        val beforeDetail = r.deviceIps(101) // may load before the detail: still by id
        assertEquals(listOf(2L), beforeDetail.filter { it.isPrimary }.map { it.id })
        r.deviceDetail(101)
        assertEquals(listOf(2L), r.deviceIps(101).filter { it.isPrimary }.map { it.id })
    }

    @Test fun repeatedAddressesKeepTheirVrfsAndPingTheirExactRecords() = runBlocking {
        val records = listOf(
            """{"id": 9, "address": "2001:0DB8:0000:0000:0000:0000:0000:0002/65", "vrf": {"id": 11, "name": "Branch"},
                "assigned_object_type": "dcim.interface", "assigned_object": {"id": 1011, "device": {"id": 101}}}""",
            """{"id": 7, "address": "2001:db8::2/64", "vrf": null,
                "assigned_object_type": "dcim.interface", "assigned_object": {"id": 1012, "device": {"id": 101}}}""",
            """{"id": 2, "address": "2001:db8::2/64", "vrf": {"id": 12, "name": "Branch"},
                "assigned_object_type": "dcim.interface", "assigned_object": {"id": 1010, "device": {"id": 101}}}""",
        )
        netbox.override = { request ->
            val url = checkNotNull(request.requestUrl)
            when {
                request.isPingNow() -> json(200, answered)
                url.encodedPath == "/api/ipam/ip-addresses/" -> {
                    val offset = checkNotNull(url.queryParameter("offset")).toInt()
                    val limit = checkNotNull(url.queryParameter("limit")).toInt()
                    val results = records.drop(offset).take(limit).joinToString(",")
                    json(200, """{"count": ${records.size}, "results": [$results]}""")
                }
                else -> null
            }
        }
        val repository = repo()
        val ips = repository.deviceIps(101)
        val expected = listOf(
            DeviceIp(2, "2001:db8::2", isPrimary = true, vrf = DeviceIp.Vrf(12, "Branch")),
            DeviceIp(9, "2001:db8::2", isPrimary = false, vrf = DeviceIp.Vrf(11, "Branch")),
            DeviceIp(7, "2001:db8::2", isPrimary = false),
        )
        assertEquals(expected.associateBy { it.id }, ips.associateBy { it.id })
        for (ip in ips) assertTrue(repository.ping(ip.id) is PingOutcome.Done)
        assertEquals(
            ips.map { """{"ip_address":${it.id}}""" },
            netbox.requests.filter { it.isPingNow() }.map { it.body.readUtf8() },
        )
    }

    @Test fun aWholeSessionSendsNoWriteButTheOnePing() = runBlocking {
        answerPing { json(200, answered) }
        val store = InMemoryLocalStore()
        val r = repo(store = store)
        val done = scope.async(start = CoroutineStart.UNDISPATCHED) { r.downloadEvents.first() }
        r.runDownload(1)
        assertTrue(withTimeout(5_000) { done.await() } is DownloadEvent.Completed)
        val before = store.site(1)
        r.searchDevices("sw", br.com.fieldcompanion.data.model.DeviceFilters(), 50, 0)
        r.deviceDetail(101)!!
        val ips = r.deviceIps(101)
        assertEquals(listOf(2L, 3L), ips.map { it.id })
        assertTrue(ips.first { it.id == 2L }.isPrimary)                 // known from the detail
        r.trace(1000, br.com.fieldcompanion.data.model.PortKind.INTERFACE)
        r.ping(ips.first { it.isPrimary }.id)
        val writes = netbox.requests.filter { it.method != "GET" }
        assertEquals(1, writes.size)
        assertTrue(writes.single().isPingNow())
        assertEquals(before, store.site(1))                             // the ping is not in the offline copy
        online.value = false
        assertEquals(FieldError.Offline, runCatching { r.deviceIps(101) }.exceptionOrNull()) // offline: no IPs to ping
    }

    /* ---------- review fixes ---------- */

    @Test fun withoutIpamAccessOnlyThePingSectionDegrades() = runBlocking {
        netbox.override = { req -> if (req.requestUrl!!.encodedPath == "/api/ipam/ip-addresses/") json(403, """{"detail": "no ipam"}""") else null }
        val r = repo()
        val detail = r.deviceDetail(100)!!
        assertEquals("RT-01", detail.device.name)
        assertEquals("R-01", detail.item.rackName)
        assertTrue(detail.interfaces!!.isNotEmpty())   // ports (and trace) still there
        assertTrue(detail.mapRef != null)
        assertEquals(FieldError.Unauthorized, runCatching { r.deviceIps(100) }.exceptionOrNull()) // only the Ping section fails
    }

    @Test fun aSlowIpamNeverHoldsBackTheDetail() = runBlocking {
        netbox.override = { req -> if (req.requestUrl!!.encodedPath == "/api/ipam/ip-addresses/") MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) else null }
        val r = repo()
        val started = System.nanoTime()
        val detail = withTimeout(2_000) { r.deviceDetail(101)!! } // arrives without touching IPAM
        assertEquals("SW-01", detail.device.name)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
        assertTrue(netbox.requests.none { it.requestUrl!!.encodedPath == "/api/ipam/ip-addresses/" })
        // The IPs load on their own and may take long; the detail was already there.
        val ips = scope.async { runCatching { r.deviceIps(101) } }
        withTimeout(2_000) { while (netbox.requests.none { it.requestUrl!!.encodedPath == "/api/ipam/ip-addresses/" }) delay(10) }
        assertFalse(ips.isCompleted)
        ips.cancel()
    }

    @Test fun anIpListOverItsBudgetDoesNotTakeTheDetailDown() = runBlocking {
        val big = buildString { append("{\"count\": 1, \"next\": null, \"previous\": null, \"results\": [{\"id\": 2, \"address\": \"192.0.2.2/24\", \"description\": \""); append("x".repeat(150_000)); append("\"}]}") }
        netbox.override = { req -> if (req.requestUrl!!.encodedPath == "/api/ipam/ip-addresses/") json(200, big) else null }
        val limited = NetBoxFieldRepository(
            https.client(TOKEN), InMemoryLocalStore(), scope, connection = online, clock = { 1_000L }, pageSize = 2,
            readLimits = FetchLimits.READ.copy(maxBytes = 100_000),
        ).also { it.awaitReady() }
        val detail = limited.deviceDetail(101)!!
        assertEquals("SW-01", detail.device.name)
        assertEquals(FieldError.Server(), runCatching { limited.deviceIps(101) }.exceptionOrNull())
    }

    @Test fun aCut404BodyIsAFailureAndKeepsPing() = runBlocking {
        val r = repo()
        answerPing {
            MockResponse().setResponseCode(404).setHeader("Content-Type", "application/json")
                .setBody("""{"ip_address": "IP address 2 not fou""" + "x".repeat(4_000))
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        }
        val outcome = r.ping(2)
        assertTrue(outcome.toString(), outcome is PingOutcome.Failed)
        assertTrue(r.pingAvailable.value) // the button stays
        // An oversized 404 body is a failure too, not a missing route.
        answerPing { json(404, "x".repeat(300_000)) }
        assertTrue(r.ping(2) is PingOutcome.Failed)
        assertTrue(r.pingAvailable.value)
    }

    @Test fun atMostTwoPingsRunAtOnce() = runBlocking {
        answerPing { MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) }
        val r = repo()
        val first = scope.async { r.ping(2) }
        val second = scope.async { r.ping(3) }
        withTimeout(2_000) { while (netbox.requests.count { it.isPingNow() } < 2) delay(10) }
        assertEquals(PingOutcome.Busy, r.ping(2)) // not even sent
        assertEquals(2, netbox.requests.count { it.isPingNow() })
        first.cancel(); second.cancel()
        runCatching { first.await() }; runCatching { second.await() }
        answerPing { json(200, answered) }
        assertTrue(r.ping(2) is PingOutcome.Done) // slots are free again
    }

    @Test fun invalidIpIdsAreDroppedAndNeverSent() = runBlocking {
        netbox.override = { req ->
            if (req.requestUrl!!.encodedPath == "/api/ipam/ip-addresses/") json(200, """{"count": 2, "next": null, "previous": null, "results": [
                {"id": 0, "address": "192.0.2.9/24", "assigned_object_type": "dcim.interface", "assigned_object": {"id": 1010, "name": "x", "device": {"id": 101, "name": "SW-01"}}},
                {"id": 2, "address": "192.0.2.2/24", "assigned_object_type": "dcim.interface", "assigned_object": {"id": 1010, "name": "x", "device": {"id": 101, "name": "SW-01"}}}]}""")
            else null
        }
        val r = repo()
        assertEquals(listOf(2L), r.deviceIps(101).map { it.id })
        val sent = netbox.requests.count { it.isPingNow() }
        assertTrue(r.ping(0) is PingOutcome.Failed)  // a controlled failure, not an exception
        assertTrue(r.ping(-5) is PingOutcome.Failed)
        assertTrue(https.client(TOKEN).pingNow(0) is PingOutcome.Failed)
        assertEquals(sent, netbox.requests.count { it.isPingNow() })
    }

    private companion object {
        const val TOKEN = "fedcba9876543210fedcba9876543210fedcba98" // fictitious v1 token
        const val PING_PATH = "plugins/netbox-ping/ping-results/ping-now/"
    }
}
