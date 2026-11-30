package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.local.InMemoryPendingTokenRevocations
import br.com.fieldcompanion.data.local.NetBoxCredentials
import br.com.fieldcompanion.data.local.TokenRevocations
import br.com.fieldcompanion.data.local.RevocationUnconfirmed
import br.com.fieldcompanion.data.local.PendingRevocation
import br.com.fieldcompanion.data.local.PendingTokenRevocations
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Sign-in with a NetBox user name and password: the token is created, verified and deletable. */
class PasswordSignInTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var pin: String
    private val transport = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
    private val url get() = server.url("/").toString()

    @Before fun startHttpsServer() {
        val file = File(temp.root, "fixture.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool")
        val process = ProcessBuilder(
            keytool.path, "-genkeypair", "-alias", "fixture", "-keyalg", "EC", "-dname", "CN=fixture",
            "-ext", "SAN=dns:localhost", "-validity", "2", "-storetype", "PKCS12", "-keystore", file.path,
            "-storepass", PASSWORD, "-noprompt",
        ).redirectErrorStream(true).start()
        check(process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0) { "Could not generate the test certificate" }
        val keys = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASSWORD.toCharArray()) } }
        pin = sha256(keys.getCertificate("fixture") as X509Certificate)
        val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, PASSWORD.toCharArray()) }
        server.useHttps(SSLContext.getInstance("TLS").apply { init(factory.keyManagers, null, null) }.socketFactory, false)
        server.start()
    }

    @After fun stopServer() {
        server.shutdown()
    }

    private fun provisioned(id: Int = 7, version: Int = 2) = MockResponse().setBody(
        if (version == 2) """{"id":$id,"version":2,"key":"$KEY","token":"$SECRET","user":{"id":2,"username":"campo"}}"""
        else """{"id":$id,"key":"$SECRET"}""",
    )

    private fun verification() {
        server.enqueue(MockResponse().setBody("""{"netbox-version":"4.7.6","plugins":{}}"""))
        server.enqueue(MockResponse().setBody("""{"id":2,"username":"campo"}"""))
    }

    private suspend fun signIn(password: String = "s3cret!", accepted: String? = pin) =
        NetBoxClient.signIn(url, " campo ", password, "Pixel 6\n", accepted, transport)

    @Test fun createsAnExpiringTokenAndVerifiesIt() = runBlocking {
        server.enqueue(provisioned())
        verification()
        val verified = signIn()
        assertEquals("nbt_$KEY.$SECRET", verified.credentials.token)
        assertEquals(7L, verified.credentials.ownedTokenId)
        assertEquals(pin, verified.credentials.certificateSha256)
        assertEquals("4.7.6", verified.status.version)

        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("POST", request.method)
        assertEquals("/api/users/tokens/provision/", request.path)
        assertNull(request.getHeader("Authorization"))
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("campo", body["username"]!!.jsonPrimitive.content)
        assertEquals("s3cret!", body["password"]!!.jsonPrimitive.content)
        assertEquals("Field Companion - Pixel 6", body["description"]!!.jsonPrimitive.content)
        assertTrue(body["write_enabled"]!!.jsonPrimitive.boolean)
        val expires = Instant.parse(body["expires"]!!.jsonPrimitive.content)
        assertTrue(expires.isAfter(Instant.now().plusSeconds(80L * 86400)) && expires.isBefore(Instant.now().plusSeconds(100L * 86400)))
        // Only now is the new token used, and the password goes nowhere else.
        assertEquals("Bearer nbt_$KEY.$SECRET", server.takeRequest(2, TimeUnit.SECONDS)!!.getHeader("Authorization"))
        assertEquals(3, server.requestCount)
    }

    @Test fun anOlderNetBoxReturnsTheKeyAsTheToken() = runBlocking {
        server.enqueue(provisioned(version = 1))
        verification()
        assertEquals(SECRET, signIn().credentials.token)
    }

    @Test fun aWrongPasswordIsRejectedAndNothingIsKept() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"detail":"Invalid username/password"}"""))
        assertEquals(FieldError.Unauthorized, runCatching { signIn("wrong") }.exceptionOrNull())
        assertEquals(1, server.requestCount)
    }

    @Test fun anUntrustedCertificateIsReportedBeforeThePasswordIsSent() = runBlocking {
        val error = runCatching { signIn(accepted = null) }.exceptionOrNull()
        assertEquals(pin, (error as UntrustedCertificate).certificate.sha256)
        assertEquals(0, server.requestCount)
    }

    @Test fun aTokenThatCannotBeVerifiedIsDeletedAgain() = runBlocking {
        server.enqueue(provisioned())
        server.enqueue(MockResponse().setBody("""{"netbox-version":"4.7.6","plugins":{}}"""))
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(MockResponse().setResponseCode(204))
        assertEquals(FieldError.Unauthorized, runCatching { signIn() }.exceptionOrNull())
        repeat(3) { server.takeRequest(2, TimeUnit.SECONDS) }
        val delete = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("DELETE", delete.method)
        assertEquals("/api/users/tokens/7/", delete.path)
        assertEquals("Bearer nbt_$KEY.$SECRET", delete.getHeader("Authorization"))
    }

    /* ---------- security review: no abandoned token ---------- */

    private suspend fun signInRecording(pending: PendingTokenRevocations, password: String = "s3cret!") =
        NetBoxClient.signIn(url, "campo", password, "Pixel 6", pin, transport, pending, revokeTimeoutMillis = 2_000)

    @Test fun theNewTokenIsRecordedBeforeItIsVerifiedAndAdoptedOnlyBySaving() = runBlocking {
        val pending = InMemoryPendingTokenRevocations()
        server.enqueue(provisioned(id = 7))
        verification()
        val verified = signInRecording(pending)
        // Verified but not yet saved by the session: still a pending revocation until adopted.
        assertEquals(listOf(7L), pending.all().map { it.tokenId })
        assertEquals(7L, verified.credentials.ownedTokenId)
        TokenRevocations(pending, { }, 1_000).adopt(verified.credentials) // what FieldSession.save does
        assertTrue(pending.all().isEmpty())
    }

    @Test fun aFailedSignInRevokesTheTokenAndForgetsIt() = runBlocking {
        val pending = InMemoryPendingTokenRevocations()
        server.enqueue(provisioned(id = 7))
        server.enqueue(MockResponse().setBody("""{"netbox-version":"4.7.6","plugins":{}}"""))
        server.enqueue(MockResponse().setResponseCode(403))            // verification refused
        server.enqueue(MockResponse().setResponseCode(204))            // DELETE users/tokens/7/
        assertTrue(runCatching { signInRecording(pending) }.isFailure)
        repeat(3) { server.takeRequest(2, TimeUnit.SECONDS) }
        val delete = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("DELETE /api/users/tokens/7/", "${delete.method} ${delete.path}")
        assertTrue(pending.all().isEmpty())
    }

    @Test fun ifTheRevocationFailsTheTokenStaysRecordedForTheNextStart() = runBlocking {
        val pending = InMemoryPendingTokenRevocations()
        server.enqueue(provisioned(id = 7))
        server.enqueue(MockResponse().setBody("""{"netbox-version":"4.7.6","plugins":{}}"""))
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(MockResponse().setResponseCode(500))            // DELETE fails
        assertTrue(runCatching { signInRecording(pending) }.isFailure)
        assertEquals(listOf(7L), pending.all().map { it.tokenId })
        assertFalse(pending.all().single().toString().contains(SECRET))
        // Next start: the retry revokes it and removes the record.
        server.enqueue(MockResponse().setResponseCode(204))
        TokenRevocations(pending, { NetBoxClient.revokeWithTransportForTest(it, transport) }, 2_000).retryAll(inUse = null)
        assertTrue(pending.all().isEmpty())
    }

    private class FlakyPending(var failures: Int) : PendingTokenRevocations {
        val inner = InMemoryPendingTokenRevocations()
        override suspend fun all() = inner.all()
        override suspend fun add(revocation: PendingRevocation) {
            if (failures > 0) { failures--; throw java.io.IOException("keystore unavailable") }
            inner.add(revocation)
        }
        override suspend fun remove(url: String, tokenId: Long) = inner.remove(url, tokenId)
    }

    @Test fun anUnrecordableTokenIsDeletedAtOnceAndNothingIsVerified() = runBlocking {
        val pending = FlakyPending(failures = 1)
        server.enqueue(provisioned(id = 7))
        server.enqueue(MockResponse().setResponseCode(204))            // DELETE users/tokens/7/
        assertTrue(runCatching { signInRecording(pending) }.exceptionOrNull() is FieldError.Server)
        server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("DELETE /api/users/tokens/7/", server.takeRequest(2, TimeUnit.SECONDS)!!.let { "${it.method} ${it.path}" })
        assertEquals(2, server.requestCount)                           // one POST, no second provisioning
        assertTrue(pending.all().isEmpty())
    }

    @Test fun aFailedRecordAndAFailedDeleteAreReportedAndTheTokenIsKeptWhenTheListRecovers() = runBlocking {
        val pending = FlakyPending(failures = 1)
        server.enqueue(provisioned(id = 7))
        server.enqueue(MockResponse().setResponseCode(503))            // DELETE fails
        val error = runCatching { signInRecording(pending) }.exceptionOrNull()
        assertTrue((error as RevocationUnconfirmed).retained)
        assertFalse(error.toString().contains(SECRET))
        assertEquals(listOf(7L), pending.all().map { it.tokenId })     // retried at the next start
        assertEquals(2, server.requestCount)
    }

    @Test fun aTokenThatCannotBeKeptAnywhereIsReportedAsNotRevoked() = runBlocking {
        val pending = FlakyPending(failures = 2)
        server.enqueue(provisioned(id = 7))
        server.enqueue(MockResponse().setResponseCode(503))
        val error = runCatching { signInRecording(pending) }.exceptionOrNull()
        assertFalse((error as RevocationUnconfirmed).retained)
        assertFalse(error.message.orEmpty().contains(SECRET))
        assertEquals(2, server.requestCount)                           // no POST retry
    }

    @Test fun netBoxsOwn404OnDeleteCountsAsRevoked() = runBlocking {
        val pending = InMemoryPendingTokenRevocations()
        server.enqueue(provisioned(id = 7))
        server.enqueue(MockResponse().setBody("""{"netbox-version":"4.7.6","plugins":{}}"""))
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(MockResponse().setResponseCode(404).setHeader("Content-Type", "application/json").setBody("""{"detail":"No Token matches the given query."}"""))
        assertTrue(runCatching { signInRecording(pending) }.isFailure)
        assertTrue(pending.all().isEmpty()) // the exact token no longer exists in NetBox
    }

    @Test fun aProxyOrUnreadable404OnDeleteKeepsTheTokenForTheNextStart() = runBlocking {
        val pending = InMemoryPendingTokenRevocations()
        for (notFound in listOf(
            MockResponse().setResponseCode(404).setHeader("Content-Type", "text/html").setBody("<html>Not Found</html>"),
            MockResponse().setResponseCode(404).setHeader("Content-Type", "application/json").setBody("""{"detail":"""),
            MockResponse().setResponseCode(503),
        )) {
            server.enqueue(provisioned(id = 7))
            server.enqueue(MockResponse().setBody("""{"netbox-version":"4.7.6","plugins":{}}"""))
            server.enqueue(MockResponse().setResponseCode(403))
            server.enqueue(notFound)
            assertTrue(runCatching { signInRecording(pending) }.isFailure)
            assertEquals(listOf(7L), pending.all().map { it.tokenId })
        }
        // Next start: NetBox's own 404 finally clears it.
        server.enqueue(MockResponse().setResponseCode(404).setHeader("Content-Type", "application/json").setBody("""{"detail":"Not found."}"""))
        TokenRevocations(pending, { NetBoxClient.revokeWithTransportForTest(it, transport) }, 2_000).retryAll(inUse = null)
        assertTrue(pending.all().isEmpty())
    }

    @Test fun cancellingWhileProvisioningStillRevokesTheReturnedToken() = runBlocking {
        val pending = InMemoryPendingTokenRevocations()
        server.enqueue(provisioned(id = 7).setBodyDelay(1, TimeUnit.SECONDS))
        server.enqueue(MockResponse().setResponseCode(204))
        val job = launch { signInRecording(pending) }
        val provision = withContext(Dispatchers.IO) { server.takeRequest(2, TimeUnit.SECONDS) }
        assertEquals("POST", provision?.method)
        job.cancelAndJoin()

        val deletion = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("DELETE /api/users/tokens/7/", "${deletion.method} ${deletion.path}")
        assertTrue(pending.all().isEmpty())
    }

    @Test fun aCancelledSignInStillRevokesTheToken() = runBlocking {
        val pending = InMemoryPendingTokenRevocations()
        server.enqueue(provisioned(id = 7))
        server.enqueue(MockResponse().setBody("""{"netbox-version":"4.7.6","plugins":{}}""").setBodyDelay(1, TimeUnit.SECONDS))
        server.enqueue(MockResponse().setResponseCode(204))            // DELETE
        val job = launch { runCatching { signInRecording(pending) } }
        val requests = withContext(Dispatchers.IO) {
            List(2) { checkNotNull(server.takeRequest(2, TimeUnit.SECONDS)) }
        }
        assertEquals("/api/status/", requests.last().path)
        job.cancelAndJoin()
        val deletion = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("DELETE /api/users/tokens/7/", "${deletion.method} ${deletion.path}")
        assertTrue(pending.all().isEmpty())
    }

    @Test fun signOutDeletesOnlyATokenTheAppCreated() = runBlocking {
        val pasted = NetBoxClient(NetBoxCredentials(url, "nbt_$KEY.$SECRET", certificateSha256 = pin))
        pasted.revokeOwnToken()
        assertEquals(0, server.requestCount)
    }

    @Test fun blankFieldsAreRefusedBeforeAnyRequest() {
        for ((user, password) in listOf("" to "x", "  " to "x", "campo" to "")) {
            val error = runCatching { runBlocking { NetBoxClient.signIn(url, user, password, "Pixel", pin, transport) } }.exceptionOrNull()
            assertTrue(error is InvalidSettings)
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun theSameTokenKeepsItsIdAndAnotherTokenDropsIt() {
        val saved = NetBoxCredentials(url, "nbt_$KEY.$SECRET", ownedTokenId = 7)
        assertEquals(7L, NetBoxClient.credentialsForSettings(url, "", saved).ownedTokenId)
        assertEquals(7L, NetBoxClient.credentialsForSettings(url, "nbt_$KEY.$SECRET", saved).ownedTokenId)
        assertNull(NetBoxClient.credentialsForSettings(url, "nbt_other.fixture", saved).ownedTokenId)
    }

    private companion object {
        const val PASSWORD = "fixture-password"
        const val KEY = "abcdefABCDEF"
        const val SECRET = "0123456789012345678901234567890123456789"
    }
}
