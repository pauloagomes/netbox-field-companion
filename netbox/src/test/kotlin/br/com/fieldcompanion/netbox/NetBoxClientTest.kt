package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.local.NetBoxCredentials
import java.io.File
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NetBoxClientTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var trustedClient: OkHttpClient
    private lateinit var ssl: SSLContext

    @Before fun startHttpsServer() {
        // Generate an ephemeral localhost certificate. Only the test client trusts it.
        val password = "fixture-password"
        val file = File(temp.root, "localhost.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool")
        val process = ProcessBuilder(
            keytool.path, "-genkeypair", "-alias", "localhost", "-keyalg", "EC",
            "-dname", "CN=localhost", "-ext", "SAN=dns:localhost", "-validity", "2",
            "-storetype", "PKCS12", "-keystore", file.path, "-storepass", password, "-noprompt",
        ).redirectErrorStream(true).start()
        check(process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0) {
            "Could not generate the localhost test certificate"
        }
        val keys = KeyStore.getInstance("PKCS12").apply {
            file.inputStream().use { load(it, password.toCharArray()) }
        }
        val keysFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keysFactory.init(keys, password.toCharArray())
        val trustFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trustFactory.init(keys)
        val trust = trustFactory.trustManagers.single() as X509TrustManager
        ssl = SSLContext.getInstance("TLS").apply {
            init(keysFactory.keyManagers, arrayOf(trust), null)
        }
        server.useHttps(ssl.socketFactory, false)
        server.start()
        trustedClient = OkHttpClient.Builder()
            .sslSocketFactory(ssl.socketFactory, trust)
            .callTimeout(3, TimeUnit.SECONDS)
            .build()
    }

    @After fun stopServer() {
        server.shutdown()
    }

    private fun client(token: String = V1, path: String = "/") =
        NetBoxClient(server.url(path).toString(), token, trustedClient)

    @Test fun sendsLegacyTokenAndNormalizesApiSuffix() = runBlocking {
        server.enqueue(status("""{"netbox_map":"0.12.0"}"""))
        assertEquals(NetBoxStatus("4.5.3", true), client(path = "/netbox/api///").status())
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("GET", request.method)
        assertEquals("/netbox/api/status/", request.path)
        assertEquals("Token $V1", request.getHeader("Authorization"))
    }

    @Test fun sendsV2BearerTokenAndReportsPluginPresence() = runBlocking {
        server.enqueue(status("""{"other_plugin":null}"""))
        assertEquals(NetBoxStatus("4.5.3", false), client(V2).status())
        assertEquals("Bearer $V2", server.takeRequest(2, TimeUnit.SECONDS)!!.getHeader("Authorization"))
    }

    @Test fun rejectsHttpMissingHostAndUrlCredentials() {
        for (url in listOf("http://localhost", "https:///localhost", "https://", "https://user@localhost", "https://localhost?q=1")) {
            assertThrows(IllegalArgumentException::class.java) { NetBoxClient(NetBoxCredentials(url, V1)) }
        }
    }

    @Test fun rejectsTheCertificateWhenItIsNotTrusted() = runBlocking {
        assertEquals(FieldError.Offline, errorFrom(NetBoxClient(NetBoxCredentials(server.url("/").toString(), V1))))
    }

    @Test fun mapsHttpErrorsWithoutReturningResponseText() = runBlocking {
        val cases = mapOf(
            401 to FieldError.Unauthorized, 403 to FieldError.Unauthorized,
            404 to FieldError.NotFound, 503 to FieldError.Server(503),
        )
        for ((code, result) in cases) {
            server.enqueue(MockResponse().setResponseCode(code).setBody(V2))
            val error = errorFrom(client(V2))
            assertEquals(result, error)
            assertFalse(error.stackTraceToString().contains(V2))
        }
    }

    @Test fun mapsMalformedStatusAndDoesNotExposeToken() = runBlocking {
        val netbox = client(V2)
        server.enqueue(MockResponse().setBody("""{"plugins":"$V2"}"""))
        val error = errorFrom(netbox)
        assertEquals(FieldError.Server(), error)
        assertFalse(error.stackTraceToString().contains(V2))
        assertFalse(netbox.toString().contains(V2))
        val malformed = assertThrows(IllegalArgumentException::class.java) {
            client("$V2\nextra")
        }
        assertFalse(malformed.stackTraceToString().contains(V2))
    }

    @Test fun mapsTimeoutAndDoesNotFollowRedirects() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/other")))
        assertEquals(FieldError.Server(302), errorFrom(client()))
        assertEquals(1, server.requestCount)
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val fast = trustedClient.newBuilder().callTimeout(250, TimeUnit.MILLISECONDS).build()
        assertEquals(FieldError.Offline, errorFrom(NetBoxClient(server.url("/").toString(), V1, fast)))
    }

    @Test fun publicStatusDoesNotAuthenticateTheToken() = runBlocking {
        for (code in listOf(401, 403)) {
            server.enqueue(status("{}"))
            server.enqueue(MockResponse().setResponseCode(code).setBody(V2))
            val error = runCatching { client(V2, "/netbox").verifyConnection() }.exceptionOrNull()
            assertEquals(FieldError.Unauthorized, error)
            assertFalse(requireNotNull(error).stackTraceToString().contains(V2))
            assertEquals("/netbox/api/status/", server.takeRequest(2, TimeUnit.SECONDS)!!.path)
            val auth = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("/netbox/api/authentication-check/", auth.path)
            assertEquals("GET", auth.method)
            assertEquals("Bearer $V2", auth.getHeader("Authorization"))
        }
    }

    @Test fun authenticatedConnectionRequiresTheNetBoxUserResponse() = runBlocking {
        server.enqueue(status("{}"))
        server.enqueue(MockResponse().setBody("<html>Proxy login</html>"))
        assertEquals(FieldError.Server(), runCatching { client().verifyConnection() }.exceptionOrNull())
        server.enqueue(status("""{"netbox_map":"0.12.0"}"""))
        server.enqueue(authenticatedUser())
        val verified = client().verifyConnection()
        assertEquals(NetBoxStatus("4.5.3", true), verified.status)
        assertEquals(server.url("/").toString(), verified.credentials.url)
        assertFalse(verified.toString().contains(V1))
    }

    @Test fun restoredSessionReadsIdentityDirectlyWithoutUsingPublicStatus() = runBlocking {
        val restored = client(V2, "/netbox")
        server.enqueue(authenticatedUser())
        assertEquals("fixture-user", restored.authenticatedUsername())
        val auth = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/netbox/api/authentication-check/", auth.path)
        assertEquals("GET", auth.method)
        assertEquals("Bearer $V2", auth.getHeader("Authorization"))

        server.enqueue(MockResponse().setBody("""{"id":1,"username":"$V2"}"""))
        assertEquals(null, restored.authenticatedUsername())
        server.enqueue(MockResponse().setResponseCode(403))
        assertEquals(FieldError.Unauthorized, runCatching { restored.authenticatedUsername() }.exceptionOrNull())
        assertEquals(3, server.requestCount)
    }

    @Test fun changingDestinationNeverSendsTheSavedToken() = runBlocking {
        val old = NetBoxCredentials(server.url("/netbox/api/").toString(), V2)
        MockWebServer().use { target ->
            target.useHttps(ssl.socketFactory, false)
            target.start()
            val newUrl = target.url("/netbox").toString()
            for (attempt in listOf("", V2, " $V2 ")) {
                val rejected = assertThrows(IllegalArgumentException::class.java) {
                    NetBoxClient.credentialsForSettings(newUrl, attempt, old)
                }
                assertFalse(rejected.message.orEmpty().contains(V2))
            }
            assertEquals(0, target.requestCount)
            assertThrows(IllegalArgumentException::class.java) {
                NetBoxClient.credentialsForSettings(server.url("/other/").toString(), "", old)
            }

            val equivalent = NetBoxClient.credentialsForSettings(server.url("/netbox/").toString(), "", old)
            assertEquals(V2, equivalent.token)
            assertEquals(server.url("/netbox/").toString(), equivalent.url)

            val replacement = NetBoxClient.credentialsForSettings(newUrl, V1, old)
            target.enqueue(status("{}"))
            target.enqueue(authenticatedUser())
            NetBoxClient(replacement.url, replacement.token, trustedClient).verifyConnection()
            repeat(2) {
                assertEquals("Token $V1", target.takeRequest(2, TimeUnit.SECONDS)!!.getHeader("Authorization"))
            }
            assertEquals(0, server.requestCount)
        }
    }

    private fun authenticatedUser() =
        MockResponse().setBody("""{"id":1,"username":"fixture-user","ignored":true}""")

    private suspend fun errorFrom(client: NetBoxClient): Throwable =
        checkNotNull(runCatching { client.status() }.exceptionOrNull())

    private fun status(plugins: String) =
        MockResponse().setBody("""{"netbox-version":"4.5.3","plugins":$plugins,"unknown":true}""")

    private companion object {
        const val V1 = "legacy-fixture"
        const val V2 = "nbt_fixture.fake-value"
    }
}
