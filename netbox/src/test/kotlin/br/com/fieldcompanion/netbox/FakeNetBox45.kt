package br.com.fieldcompanion.netbox

import java.io.File
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest

/** A localhost HTTPS MockWebServer with an ephemeral certificate that only [client] trusts. */
class HttpsTestServer(dir: File) {
    val server = MockWebServer()
    val transport: OkHttpClient

    init {
        val password = "fixture-password"
        val file = File(dir, "localhost.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool")
        val process = ProcessBuilder(
            keytool.path, "-genkeypair", "-alias", "localhost", "-keyalg", "EC",
            "-dname", "CN=localhost", "-ext", "SAN=dns:localhost", "-validity", "2",
            "-storetype", "PKCS12", "-keystore", file.path, "-storepass", password, "-noprompt",
        ).redirectErrorStream(true).start()
        check(process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0) { "Could not generate the test certificate" }
        val keys = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, password.toCharArray()) } }
        val keyFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, password.toCharArray()) }
        val trustFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
        val trust = trustFactory.trustManagers.single() as X509TrustManager
        val ssl = SSLContext.getInstance("TLS").apply { init(keyFactory.keyManagers, arrayOf(trust), null) }
        server.useHttps(ssl.socketFactory, false)
        server.start()
        transport = OkHttpClient.Builder()
            .sslSocketFactory(ssl.socketFactory, trust)
            .callTimeout(1500, TimeUnit.MILLISECONDS)
            .build()
    }

    val baseUrl: String get() = server.url("/").toString()

    /** Waits a throttled read asked for, instead of sleeping (see [client]). */
    val retrySleeps = CopyOnWriteArrayList<Long>()

    fun client(
        token: String,
        pingTimeoutMillis: Long = NetBoxClient.PING_TIMEOUT_MILLIS,
        uploadTimeoutMillis: Long = 1_000L,
        retryPolicy: RetryPolicy = RetryPolicy(sleep = { retrySleeps += it }),
    ) = NetBoxClient(baseUrl, token, transport, pingTimeoutMillis = pingTimeoutMillis, uploadTimeoutMillis = uploadTimeoutMillis, retryPolicy = retryPolicy)

    fun shutdown() = server.shutdown()
}

/**
 * A fictitious NetBox 4.5 with the netbox-map 0.12 plugin. Responses follow the documented
 * serializers (full objects in lists, brief objects when nested, `{value, label}` choices, decimal
 * positions and heights, `count`/`next`/`previous`/`results` pages). Only documentation IP ranges
 * and invented names; no real network data.
 */
class FakeNetBox45 : Dispatcher() {

    companion object {
        private fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

        /** PNG signature and IHDR with a chosen size: enough for the type and size checks. */
        fun png(w: Int, h: Int): ByteArray =
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + be32(13) + "IHDR".toByteArray() +
                be32(w) + be32(h) + byteArrayOf(8, 6, 0, 0, 0) + ByteArray(4)

        /** JPEG with an APP0 and a SOF0 segment of a chosen size. */
        fun jpeg(w: Int, h: Int): ByteArray = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xE0.toByte(), 0, 16, 0x4A, 0x46, 0x49, 0x46, 0, 1, 1, 0, 0, 1, 0, 1, 0, 0,
            0xFF.toByte(), 0xC0.toByte(), 0, 11, 8, (h shr 8).toByte(), h.toByte(), (w shr 8).toByte(), w.toByte(), 1, 1, 0x11, 0,
            0xFF.toByte(), 0xD9.toByte(),
        )

        val PNG = png(1200, 600)
    }

    /** Every API request received, in order (path and query only; headers are checked apart). */
    val requests = CopyOnWriteArrayList<RecordedRequest>()

    /** Checked first: return a response to override the fake (errors, timeouts). */
    @Volatile var override: (RecordedRequest) -> MockResponse? = { null }

    @Volatile var mapPluginInstalled = true

    /** NetBox's MAX_PAGE_SIZE: a larger `limit` gets this many results (0: no cap). */
    @Volatile var maxPageSize = 0

    /** Attachments a test adds (e.g. one NetBox stored before the connection dropped). */
    val storedAttachments = CopyOnWriteArrayList<JsonObject>()

    var siteName = "HQ Test"

    /** `background_image` of plan 50: a path on this host, or any URL a test wants. */
    @Volatile var backgroundImage: String? = "/media/netbox-map/plan-50.png"

    /** What the media URL serves. Default: a small valid PNG. */
    @Volatile var image: () -> MockResponse = {
        MockResponse().setHeader("Content-Type", "image/png").setBody(okio.Buffer().write(PNG))
    }

    data class Dev(
        val id: Long, val name: String, val role: Long, val site: Long, val type: Long,
        val rack: Long? = null, val position: Double? = null, val face: String? = null,
        val ip: Long? = null, val assetTag: String? = null,
    )

    val roles = mapOf(1L to ("router" to "Router"), 2L to ("switch" to "Switch"), 3L to ("patch-panel" to "Patch panel"), 4L to ("access-point" to "Access point"))
    val types = mapOf(10L to 1.0, 11L to 2.0, 12L to 0.0)
    val sites = mutableMapOf(1L to "HQ Test", 2L to "Branch Test")
    val racks = mutableMapOf(11L to Triple("R-01", 1L, 42.0))

    val devices = mutableListOf(
        Dev(100, "RT-01", 1, 1, 10, rack = 11, position = 40.0, face = "front", ip = 1, assetTag = "TAG-100"),
        Dev(101, "SW-01", 2, 1, 11, rack = 11, position = 38.0, face = "rear", ip = 2),
        Dev(102, "PP-01", 3, 1, 10, rack = 11, position = 20.0, face = null), // face not documented
        Dev(103, "AP-01", 4, 1, 10, ip = 5, assetTag = "TAG-103"),
        Dev(104, "SW-02", 2, 1, 10, rack = 11, position = 30.5, face = "front"),
        Dev(200, "SW-B1", 2, 2, 10),
    )

    /** id → address, interface id, device id (null device: a VM interface), dns name. */
    data class Ip(val id: Long, val address: String, val iface: Long, val device: Long?, val dns: String = "")

    val ips = mutableListOf(
        Ip(1, "192.0.2.1/24", 1000, 100),
        Ip(2, "192.0.2.2/24", 1010, 101),
        Ip(3, "198.51.100.7/24", 1011, 101, dns = "sw-01.example.test"),
        Ip(4, "198.51.100.8/24", 1040, 104),
        Ip(5, "192.0.2.10/24", 1030, 103),
        Ip(6, "198.51.100.9/32", 9000, null), // virtualization.vminterface
        Ip(7, "192.0.2.200/24", 2000, 200),
    )

    private fun dev(id: Long) = devices.first { it.id == id }

    /* ---------- dispatcher ---------- */

    override fun dispatch(request: RecordedRequest): MockResponse {
        requests += request
        override(request)?.let { return it }
        val url = request.requestUrl ?: return notFound()
        if (url.encodedPath.startsWith("/media/")) return image()
        val path = url.encodedPath.removePrefix("/api/")
        if (path.startsWith("plugins/map/") && !mapPluginInstalled) return notFound()
        Regex("dcim/(sites|devices|racks)/(\\d+)/").matchEntire(path)?.let { m ->
            val id = m.groupValues[2].toLong()
            val obj = when (m.groupValues[1]) {
                "sites" -> sites[id]?.let { site(id) }
                "devices" -> devices.firstOrNull { it.id == id }?.let(::device)
                else -> racks[id]?.let { rack(id) }
            } ?: return notFound()
            return ok(obj)
        }
        return when (path) {
            "extras/image-attachments/" -> when (request.method) {
                "GET" -> list(url, (listOf(
                    attachment(1, "dcim.device", 100), attachment(2, "dcim.device", 100),
                    attachment(3, "dcim.rack", 11), attachment(4, "dcim.device", 101),
                ) + storedAttachments).filter { it["object_type"] == JsonPrimitive(url.queryParameter("object_type")) &&
                    it["object_id"] == JsonPrimitive(url.queryParameter("object_id")?.toLongOrNull()) })
                "POST" -> ok(attachment(5, "dcim.device", 100)).setResponseCode(201)
                else -> notFound()
            }
            "dcim/sites/" -> list(url, sites.keys.sorted().filter { url.matches("region_id", if (it == 1L) 31 else 33) }.map(::site))
            "dcim/device-roles/" -> list(url, roles.keys.sorted().map(::role))
            "dcim/device-types/" -> list(url, types.keys.filter { it in url.ids("id") }.map(::deviceType))
            "dcim/racks/" -> list(url, racks.keys.filter { url.matches("site_id", racks.getValue(it).second) }.map(::rack))
            "dcim/devices/" -> list(url, devices(url).map(::device))
            "ipam/ip-addresses/" -> list(url, ipAddresses(url).map(::ipAddress))
            "dcim/interfaces/" -> list(url, when {
                url.queryParameter("device_id") == "100" -> listOf(interfaceGi00())
                url.queryParameter("site_id") == "1" -> listOf(interfaceGi00(), interfaceGi101()) + extraInterfaces.map(::extraInterface)
                else -> emptyList()
            })
            "dcim/front-ports/" -> list(url, if (url.queryParameter("device_id") == "102" || url.queryParameter("site_id") == "1") listOf(frontPort()) else emptyList())
            "dcim/rear-ports/" -> list(url, if (url.queryParameter("device_id") == "102" || url.queryParameter("site_id") == "1") listOf(rearPort()) else emptyList())
            "dcim/cables/" -> list(url, if (url.queryParameter("site_id") == "1") listOf(fullCable500(), fullCable501()) else emptyList())
            "dcim/locations/" -> list(url, if (url.queryParameter("site_id") == "1") listOf(location(7, "1st floor", null), location(8, "Comms room", 7)) else emptyList())
            "dcim/regions/" -> list(url, listOf(region(31, "North", null), region(33, "North-East", 31)))
            "dcim/interfaces/1000/trace/" -> ok(traceFromGi00())
            "dcim/front-ports/3000/paths/" -> ok(buildJsonArray { add(cablePath()) })
            "plugins/map/floorplans/" -> list(url, listOf(floorPlan()).filter { url.matches("site_id", 1) })
            "plugins/map/floorplan-tiles/" -> list(url, tiles().filter { 50L in url.ids("floorplan_id") })
            else -> notFound()
        }
    }

    fun attachment(
        id: Long, type: String, objectId: Long,
        name: String = "Foto $id", width: Int = 1200, height: Int = 600,
    ) = buildJsonObject {
        put("id", id)
        put("object_type", type)
        put("object_id", objectId)
        put("name", name)
        put("image", "/media/photo-$id.png")
        put("image_width", width)
        put("image_height", height)
    }

    private fun HttpUrl.ids(name: String) = queryParameterValues(name).mapNotNull { it?.toLongOrNull() }.toSet()
    private fun HttpUrl.matches(name: String, value: Long) = queryParameter(name)?.let { it.toLong() == value } ?: true

    /** NetBox device search: name, asset tag (icontains) and primary IPv4 (startswith). */
    private fun devices(url: HttpUrl): List<Dev> {
        val q = url.queryParameter("q")?.lowercase()
        val ids = url.ids("id")
        return devices.filter { d ->
            (ids.isEmpty() || d.id in ids) &&
                url.matches("site_id", d.site) && url.matches("role_id", d.role) && url.matches("rack_id", d.rack ?: -1) &&
                (url.queryParameter("role") == null || roles.getValue(d.role).first == url.queryParameter("role")) &&
                (q == null || d.name.lowercase().contains(q) || d.assetTag?.lowercase()?.contains(q) == true ||
                    d.ip?.let { ip -> ips.first { it.id == ip }.address.startsWith(q) } == true)
        }.let { list -> if (url.queryParameter("ordering") == "name") list.sortedBy { it.name } else list.sortedBy { it.id } }
    }

    /** NetBox IP search: address (istartswith), dns name and description (icontains); `device_id`. */
    private fun ipAddresses(url: HttpUrl): List<Ip> {
        val q = url.queryParameter("q")?.lowercase()
        val byDevice = url.ids("device_id")
        return ips.filter { ip ->
            (byDevice.isEmpty() || ip.device in byDevice) &&
                (q == null || ip.address.startsWith(q) || ip.dns.contains(q))
        }
    }

    private fun list(url: HttpUrl, all: List<JsonObject>): MockResponse {
        val asked = url.queryParameter("limit")?.toInt() ?: 50
        val limit = if (maxPageSize > 0) minOf(asked, maxPageSize) else asked
        val offset = url.queryParameter("offset")?.toInt() ?: 0
        val page = all.drop(offset).take(limit)
        return ok(buildJsonObject {
            put("count", all.size)
            put("next", if (offset + page.size < all.size) JsonPrimitive("https://elsewhere.invalid/api/next") else JsonNull)
            put("previous", JsonNull)
            put("results", JsonArray(page))
        })
    }

    private fun ok(body: JsonElement) = MockResponse().setHeader("Content-Type", "application/json").setBody(body.toString())

    private fun notFound() = MockResponse().setResponseCode(404).setBody("""{"detail":"Not found."}""")

    /* ---------- documented shapes ---------- */

    private fun api(path: String) = "https://netbox.example.test/api/$path"

    fun briefSite(id: Long) = buildJsonObject {
        put("id", id); put("url", api("dcim/sites/$id/")); put("display", sites.getValue(id)); put("name", sites.getValue(id))
        put("slug", sites.getValue(id).lowercase().replace(' ', '-')); put("description", "")
    }

    fun site(id: Long) = buildJsonObject {
        put("id", id); put("url", api("dcim/sites/$id/")); put("display_url", "https://netbox.example.test/dcim/sites/$id/")
        put("display", sites.getValue(id)); put("name", sites.getValue(id)); put("slug", "site-$id")
        put("status", buildJsonObject { put("value", "active"); put("label", "Active") })
        put("facility", "Building $id"); put("description", if (id == 1L) "Comms room, 1st floor" else "")
        put("physical_address", ""); put("tags", JsonArray(emptyList())); put("custom_fields", JsonObject(emptyMap()))
        put("region", region(if (id == 1L) 31 else 33, if (id == 1L) "North" else "North-East", null))
        put("group", buildJsonObject { put("id", 5); put("name", "Offices"); put("display", "Offices"); put("slug", "offices") })
    }

    fun region(id: Long, name: String, parent: Long?) = buildJsonObject {
        put("id", id); put("url", api("dcim/regions/$id/")); put("display", name); put("name", name); put("slug", name.lowercase())
        put("parent", parent?.let { p -> buildJsonObject { put("id", p); put("name", "North"); put("display", "North"); put("slug", "north") } } ?: JsonNull)
    }

    private fun location(id: Long, name: String, parent: Long?) = buildJsonObject {
        put("id", id); put("url", api("dcim/locations/$id/")); put("display", name); put("name", name); put("slug", name.lowercase().replace(' ', '-'))
        put("site", briefSite(1))
        put("parent", parent?.let { p -> buildJsonObject { put("id", p); put("name", "1st floor"); put("display", "1st floor"); put("slug", "1st-floor") } } ?: JsonNull)
    }

    /** Interfaces added by a test (many pages), on SW-02 (104), without cables. */
    val extraInterfaces = CopyOnWriteArrayList<Long>()

    private fun extraInterface(id: Long) = buildJsonObject {
        put("id", id); put("url", api("dcim/interfaces/$id/")); put("display", "eth$id"); put("device", briefDevice(104)); put("name", "eth$id")
        put("cable", JsonNull); put("cable_end", ""); put("link_peers", JsonArray(emptyList())); put("link_peers_type", JsonNull)
        put("connected_endpoints", JsonNull)
    }

    fun role(id: Long) = buildJsonObject {
        val (slug, name) = roles.getValue(id)
        put("id", id); put("url", api("dcim/device-roles/$id/")); put("display", name); put("name", name); put("slug", slug)
        put("description", ""); put("device_count", devices.count { it.role == id }); put("virtualmachine_count", 0); put("_depth", 0)
    }

    private fun deviceType(id: Long) = buildJsonObject {
        put("id", id); put("url", api("dcim/device-types/$id/")); put("display", "Model $id"); put("model", "Model $id")
        put("slug", "model-$id"); put("u_height", types.getValue(id)); put("is_full_depth", true)
        put("manufacturer", buildJsonObject { put("id", 1); put("name", "Example Corp"); put("slug", "example") })
    }

    private fun briefRack(id: Long) = buildJsonObject {
        put("id", id); put("url", api("dcim/racks/$id/")); put("display", racks.getValue(id).first)
        put("name", racks.getValue(id).first); put("description", ""); put("device_count", devices.count { it.rack == id })
    }

    private fun rack(id: Long) = buildJsonObject {
        val (name, site, height) = racks.getValue(id)
        put("id", id); put("url", api("dcim/racks/$id/")); put("display", name); put("name", name)
        put("site", briefSite(site)); put("location", JsonNull); put("u_height", height.toInt()); put("starting_unit", 1)
        put("status", buildJsonObject { put("value", "active"); put("label", "Active") })
    }

    /** A device a test removed is still named in the fixed port and cable answers. */
    fun briefDevice(id: Long) = buildJsonObject {
        val name = devices.firstOrNull { it.id == id }?.name ?: "Device $id"
        put("id", id); put("url", api("dcim/devices/$id/")); put("display", name); put("name", name); put("description", "")
    }

    private fun briefIp(id: Long) = buildJsonObject {
        val ip = ips.first { it.id == id }
        put("id", id); put("url", api("ipam/ip-addresses/$id/")); put("display", ip.address); put("family", buildJsonObject { put("value", 4); put("label", "IPv4") })
        put("address", ip.address); put("description", "")
    }

    fun device(d: Dev) = buildJsonObject {
        put("id", d.id); put("url", api("dcim/devices/${d.id}/")); put("display", d.name); put("name", d.name)
        put("device_type", buildJsonObject { put("id", d.type); put("url", api("dcim/device-types/${d.type}/")); put("display", "Model ${d.type}"); put("model", "Model ${d.type}"); put("slug", "model-${d.type}") })
        put("role", buildJsonObject { put("id", d.role); put("url", api("dcim/device-roles/${d.role}/")); put("display", roles.getValue(d.role).second); put("name", roles.getValue(d.role).second); put("slug", roles.getValue(d.role).first) })
        put("serial", ""); put("asset_tag", d.assetTag?.let(::JsonPrimitive) ?: JsonNull)
        put("site", briefSite(d.site)); put("location", JsonNull)
        put("rack", d.rack?.let(::briefRack) ?: JsonNull)
        put("position", d.position?.let(::JsonPrimitive) ?: JsonNull)
        put("face", d.face?.let { f -> buildJsonObject { put("value", f); put("label", f.replaceFirstChar { it.uppercase() }) } } ?: JsonNull)
        put("status", buildJsonObject { put("value", "active"); put("label", "Active") })
        put("primary_ip", d.ip?.let(::briefIp) ?: JsonNull); put("primary_ip4", d.ip?.let(::briefIp) ?: JsonNull); put("primary_ip6", JsonNull)
        put("description", ""); put("comments", ""); put("tags", JsonArray(emptyList())); put("custom_fields", JsonObject(emptyMap()))
    }

    private fun briefPort(kind: String, id: Long, device: Long, name: String) = buildJsonObject {
        put("id", id); put("url", api("dcim/$kind/$id/")); put("display", name); put("device", briefDevice(device))
        put("name", name); put("description", ""); put("cable", JsonNull); put("_occupied", true)
    }

    private fun ipAddress(ip: Ip) = buildJsonObject {
        put("id", ip.id); put("url", api("ipam/ip-addresses/${ip.id}/")); put("display", ip.address); put("address", ip.address)
        put("status", buildJsonObject { put("value", "active"); put("label", "Active") }); put("dns_name", ip.dns)
        if (ip.device == null) {
            put("assigned_object_type", "virtualization.vminterface"); put("assigned_object_id", ip.iface)
            put("assigned_object", buildJsonObject { put("id", ip.iface); put("name", "eth0"); put("virtual_machine", buildJsonObject { put("id", 1); put("name", "vm-1") }) })
        } else {
            put("assigned_object_type", "dcim.interface"); put("assigned_object_id", ip.iface)
            put("assigned_object", briefPort("interfaces", ip.iface, ip.device, "eth${ip.iface}"))
        }
    }

    private fun briefCable(id: Long, label: String) = buildJsonObject {
        put("id", id); put("url", api("dcim/cables/$id/")); put("display", label); put("label", label); put("description", "")
    }

    private fun tracedCable(id: Long, label: String, color: String, length: Double) = buildJsonObject {
        put("id", id); put("url", api("dcim/cables/$id/")); put("type", "cat6"); put("label", label)
        put("status", buildJsonObject { put("value", "connected"); put("label", "Connected") })
        put("color", color); put("length", length); put("length_unit", buildJsonObject { put("value", "m"); put("label", "Meters") })
        put("description", "")
    }

    /** RT-01 Gi0/0 → cable C-500 → PP-01 Port 1 (front) | Rear 1 → cable C-501 → SW-01 Gi1/0/1. */
    private fun interfaceGi00() = buildJsonObject {
        put("id", 1000); put("url", api("dcim/interfaces/1000/")); put("display", "Gi0/0"); put("device", briefDevice(100)); put("name", "Gi0/0")
        put("type", buildJsonObject { put("value", "1000base-t"); put("label", "1000BASE-T (1GE)") })
        put("cable", briefCable(500, "C-500")); put("cable_end", "A")
        put("link_peers", buildJsonArray { add(briefPort("front-ports", 3000, 102, "Port 1")) }); put("link_peers_type", "dcim.frontport")
        put("connected_endpoints", buildJsonArray { add(briefPort("interfaces", 1010, 101, "Gi1/0/1")) })
        put("connected_endpoints_type", "dcim.interface"); put("connected_endpoints_reachable", true)
    }

    /** SW-01 Gi1/0/1, the far end of RT-01 Gi0/0 through PP-01. */
    private fun interfaceGi101() = buildJsonObject {
        put("id", 1010); put("url", api("dcim/interfaces/1010/")); put("display", "Gi1/0/1"); put("device", briefDevice(101)); put("name", "Gi1/0/1")
        put("cable", briefCable(501, "C-501")); put("cable_end", "B")
        put("link_peers", buildJsonArray { add(briefPort("rear-ports", 4000, 102, "Rear 1")) }); put("link_peers_type", "dcim.rearport")
        put("connected_endpoints", buildJsonArray { add(briefPort("interfaces", 1000, 100, "Gi0/0")) })
        put("connected_endpoints_type", "dcim.interface"); put("connected_endpoints_reachable", true)
    }

    /** NetBox 4.5: the front port lists its rear port positions in `rear_ports`. */
    private fun frontPort() = buildJsonObject {
        put("id", 3000); put("url", api("dcim/front-ports/3000/")); put("display", "Port 1"); put("device", briefDevice(102)); put("name", "Port 1")
        put("cable", briefCable(500, "C-500")); put("cable_end", "B")
        put("link_peers", buildJsonArray { add(briefPort("interfaces", 1000, 100, "Gi0/0")) })
        put("link_peers_type", "dcim.interface"); put("positions", 1)
        put("rear_ports", buildJsonArray { add(buildJsonObject { put("position", 1); put("rear_port", 4000); put("rear_port_position", 1) }) })
    }

    private fun rearPort() = buildJsonObject {
        put("id", 4000); put("url", api("dcim/rear-ports/4000/")); put("display", "Rear 1"); put("device", briefDevice(102)); put("name", "Rear 1")
        put("cable", briefCable(501, "C-501")); put("cable_end", "A")
        put("link_peers", buildJsonArray { add(briefPort("interfaces", 1010, 101, "Gi1/0/1")) }); put("link_peers_type", "dcim.interface")
        put("positions", 1)
        put("front_ports", buildJsonArray { add(buildJsonObject { put("position", 1); put("front_port", 3000); put("front_port_position", 1) }) })
    }

    private fun termination(type: String, kind: String, id: Long, device: Long, name: String) = buildJsonObject {
        put("object_type", type); put("object_id", id); put("object", briefPort(kind, id, device, name))
    }

    /** `dcim/cables/` list entries: full cable with both ends (GenericObjectSerializer). */
    private fun fullCable500() = buildJsonObject {
        put("id", 500); put("url", api("dcim/cables/500/")); put("display", "C-500"); put("type", "cat6"); put("label", "C-500")
        put("a_terminations", buildJsonArray { add(termination("dcim.interface", "interfaces", 1000, 100, "Gi0/0")) })
        put("b_terminations", buildJsonArray { add(termination("dcim.frontport", "front-ports", 3000, 102, "Port 1")) })
        put("status", buildJsonObject { put("value", "connected"); put("label", "Connected") })
        put("color", "2196f3"); put("length", 2.0); put("length_unit", buildJsonObject { put("value", "m"); put("label", "Meters") })
        put("description", "")
    }

    private fun fullCable501() = buildJsonObject {
        put("id", 501); put("url", api("dcim/cables/501/")); put("display", "C-501"); put("type", "cat6"); put("label", "C-501")
        put("a_terminations", buildJsonArray { add(termination("dcim.rearport", "rear-ports", 4000, 102, "Rear 1")) })
        put("b_terminations", buildJsonArray { add(termination("dcim.interface", "interfaces", 1010, 101, "Gi1/0/1")) })
        put("status", buildJsonObject { put("value", "connected"); put("label", "Connected") })
        put("color", ""); put("length", 1.5); put("length_unit", buildJsonObject { put("value", "m"); put("label", "Meters") })
        put("description", "")
    }

    private fun traceFromGi00() = buildJsonArray {
        add(buildJsonArray {
            add(buildJsonArray { add(briefPort("interfaces", 1000, 100, "Gi0/0")) })
            add(tracedCable(500, "C-500", "2196f3", 2.0))
            add(buildJsonArray { add(briefPort("front-ports", 3000, 102, "Port 1")) })
        })
        add(buildJsonArray {
            add(buildJsonArray { add(briefPort("rear-ports", 4000, 102, "Rear 1")) })
            add(tracedCable(501, "C-501", "", 1.5))
            add(buildJsonArray { add(briefPort("interfaces", 1010, 101, "Gi1/0/1")) })
        })
    }

    private fun cablePath() = buildJsonObject {
        put("id", 1)
        put("path", buildJsonArray {
            add(buildJsonArray { add(briefPort("interfaces", 1000, 100, "Gi0/0")) })
            add(buildJsonArray { add(briefCable(500, "C-500")) })
            add(buildJsonArray { add(briefPort("front-ports", 3000, 102, "Port 1")) })
            add(buildJsonArray { add(briefPort("rear-ports", 4000, 102, "Rear 1")) })
            add(buildJsonArray { add(briefCable(501, "C-501")) })
            add(buildJsonArray { add(briefPort("interfaces", 1010, 101, "Gi1/0/1")) })
        })
        put("is_active", true); put("is_complete", true); put("is_split", false)
    }

    private fun briefFloorPlan(id: Long) = buildJsonObject {
        put("id", id); put("url", api("plugins/map/floorplans/$id/")); put("display", "Ground floor"); put("name", "Ground floor"); put("site", briefSite(1))
    }

    fun floorPlan() = buildJsonObject {
        put("id", 50); put("url", api("plugins/map/floorplans/50/")); put("display", "Ground floor")
        put("site", briefSite(1)); put("location", buildJsonObject { put("id", 7); put("name", "1st floor"); put("display", "1st floor"); put("slug", "1st-floor") })
        put("name", "Ground floor"); put("grid_width", 20); put("grid_height", 10); put("tile_size", 60)
        put("background_image", backgroundImage?.let(::JsonPrimitive) ?: JsonNull); put("description", "")
    }

    fun tiles() = listOf(
        buildJsonObject {
            put("id", 60); put("floorplan", briefFloorPlan(50)); put("x_position", 1); put("y_position", 2); put("width", 2); put("height", 1)
            put("assigned_object_type", "dcim.rack"); put("assigned_object_id", 11); put("assigned_object", briefRack(11))
            put("label", ""); put("tile_type", "rack"); put("status", "active"); put("orientation", 0); put("linked_floorplan", JsonNull); put("utilization", 9.5)
        },
        buildJsonObject {
            put("id", 61); put("floorplan", briefFloorPlan(50)); put("x_position", 8); put("y_position", 4); put("width", 1); put("height", 1)
            put("assigned_object_type", "dcim.device"); put("assigned_object_id", 103); put("assigned_object", briefDevice(103))
            put("label", ""); put("tile_type", "ap"); put("status", "planned"); put("orientation", 90); put("linked_floorplan", JsonNull); put("utilization", JsonNull)
        },
    )
}
