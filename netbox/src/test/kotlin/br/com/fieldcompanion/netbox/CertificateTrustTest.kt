package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.local.NetBoxCredentials
import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A self-signed server certificate that the system (JVM default trust store) does not trust. */
class CertificateTrustTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var leaf: X509Certificate
    private lateinit var ssl: SSLContext

    @Before fun startHttpsServer() {
        val keys = selfSigned("fixture", "SAN=dns:localhost")
        leaf = keys.getCertificate("fixture") as X509Certificate
        ssl = serverContext(keys)
        server.useHttps(ssl.socketFactory, false)
        server.start()
    }

    @After fun stopServer() {
        server.shutdown()
    }

    private fun selfSigned(alias: String, san: String): KeyStore {
        val file = File(temp.root, "$alias.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool")
        val process = ProcessBuilder(
            keytool.path, "-genkeypair", "-alias", alias, "-keyalg", "EC",
            "-dname", "CN=$alias", "-ext", san, "-validity", "2",
            "-storetype", "PKCS12", "-keystore", file.path, "-storepass", PASSWORD, "-noprompt",
        ).redirectErrorStream(true).start()
        check(process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0) { "Could not generate the test certificate" }
        return KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASSWORD.toCharArray()) } }
    }

    private fun serverContext(keys: KeyStore): SSLContext {
        val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        factory.init(keys, PASSWORD.toCharArray())
        return SSLContext.getInstance("TLS").apply { init(factory.keyManagers, null, null) }
    }

    private fun client(
        pin: String?,
        url: String = server.url("/").toString(),
        system: X509TrustManager = CertificateTrust.systemTrustManager(),
    ) = NetBoxClient(
        url, TOKEN,
        OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build(),
        CertificateTrust(system, pin),
        pin,
    )

    /** A "system" trust store that trusts [certificate], like a public CA would trust a valid substitute. */
    private fun systemTrusting(certificate: X509Certificate): X509TrustManager {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("trusted", certificate) }
        return TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
            .trustManagers.filterIsInstance<X509TrustManager>().single()
    }

    private fun enqueueVerification(target: MockWebServer = server) {
        target.enqueue(MockResponse().setBody("""{"netbox-version":"4.5.3","plugins":{}}"""))
        target.enqueue(MockResponse().setBody("""{"id":1,"username":"fixture-user"}"""))
    }

    @Test fun verifyReportsTheUntrustedCertificateWithoutSendingTheToken() = runBlocking {
        val error = runCatching { client(pin = null).verifyConnection() }.exceptionOrNull()
        val details = (error as UntrustedCertificate).certificate
        assertEquals(sha256(leaf), details.sha256)
        assertTrue(details.selfSigned)
        assertTrue(details.matchesHost)
        assertTrue(details.isCurrent())
        assertEquals(64 + 31, details.fingerprint.length)
        assertEquals(0, server.requestCount) // the handshake failed before any request
    }

    @Test fun otherCallsStillReportOffline() = runBlocking {
        assertEquals(FieldError.Offline, runCatching { client(pin = null).status() }.exceptionOrNull())
    }

    @Test fun thePinnedCertificateIsAcceptedAndKeptInTheVerifiedCredentials() = runBlocking {
        val pin = sha256(leaf)
        enqueueVerification()
        val verified = client(pin).verifyConnection()
        assertEquals(pin, verified.credentials.certificateSha256)
        assertEquals("Token $TOKEN", server.takeRequest(2, TimeUnit.SECONDS)!!.getHeader("Authorization"))
    }

    @Test fun anotherCertificateIsRefusedEvenWithAPin() = runBlocking {
        val wrong = "0".repeat(64)
        val error = runCatching { client(wrong).verifyConnection() }.exceptionOrNull()
        assertEquals(sha256(leaf), (error as UntrustedCertificate).certificate.sha256)
        assertEquals(FieldError.Offline, runCatching { client(wrong).status() }.exceptionOrNull())
    }

    @Test fun aPinnedCertificateMustStillMatchTheHost() = runBlocking {
        // Same certificate (issued for "localhost"), reached by IP: it names another host.
        val byIp = server.url("/").newBuilder().host("127.0.0.1").build().toString()
        val error = runCatching { client(pin = null, url = byIp).verifyConnection() }.exceptionOrNull()
        assertFalse((error as UntrustedCertificate).certificate.matchesHost) // the screen offers no "Trust"
        // Even pinned, the host check stays on: refused, reported again, no token sent.
        val pinned = runCatching { client(sha256(leaf), byIp).verifyConnection() }.exceptionOrNull()
        assertEquals(sha256(leaf), (pinned as UntrustedCertificate).certificate.sha256)
        assertFalse(pinned.certificate.matchesHost)
        assertEquals(FieldError.Offline, runCatching { client(sha256(leaf), byIp).status() }.exceptionOrNull())
        assertEquals(0, server.requestCount)
    }

    @Test fun withAPinOnlyThatCertificateIsAcceptedEvenIfTheSystemTrustsAnother() = runBlocking {
        // A substitute certificate, valid for the host and trusted by the "system".
        val otherKeys = selfSigned("substitute", "SAN=dns:localhost")
        val substitute = otherKeys.getCertificate("substitute") as X509Certificate
        val impostor = MockWebServer().apply { useHttps(serverContext(otherKeys).socketFactory, false); start() }
        try {
            val system = systemTrusting(substitute)
            val url = impostor.url("/").toString()
            // Without a pin the system decides, as before.
            enqueueVerification(impostor)
            assertNull(client(pin = null, url = url, system = system).verifyConnection().credentials.certificateSha256)
            val before = impostor.requestCount
            // With the pin of the accepted certificate, the substitute is refused and reported.
            val error = runCatching { client(sha256(leaf), url, system).verifyConnection() }.exceptionOrNull()
            assertEquals(sha256(substitute), (error as UntrustedCertificate).certificate.sha256)
            assertEquals(FieldError.Offline, runCatching { client(sha256(leaf), url, system).status() }.exceptionOrNull())
            assertEquals(before, impostor.requestCount) // the token never reached it
        } finally {
            impostor.shutdown()
        }
        // The pinned certificate itself still works, whatever the system trusts.
        enqueueVerification()
        assertEquals(sha256(leaf), client(sha256(leaf), system = systemTrusting(substitute)).verifyConnection().credentials.certificateSha256)
    }

    @Test fun theSameUrlKeepsTheAcceptedCertificateAndAnotherUrlDropsIt() {
        val saved = NetBoxCredentials(server.url("/").toString(), TOKEN, certificateSha256 = sha256(leaf))
        assertEquals(sha256(leaf), NetBoxClient.credentialsForSettings(server.url("/api/").toString(), "", saved).certificateSha256)
        val other = server.url("/").newBuilder().host("127.0.0.1").build().toString()
        assertNull(NetBoxClient.credentialsForSettings(other, "nbt_other.fixture", saved).certificateSha256)
    }

    @Test fun malformedFingerprintsAreRejected() {
        for (pin in listOf("", "ABC", "G".repeat(64), "A".repeat(64))) {
            assertThrows(IllegalArgumentException::class.java) { NetBoxCredentials("https://example.invalid/", TOKEN, certificateSha256 = pin) }
        }
    }

    private companion object {
        const val PASSWORD = "fixture-password"
        const val TOKEN = "legacy-fixture"
    }
}
