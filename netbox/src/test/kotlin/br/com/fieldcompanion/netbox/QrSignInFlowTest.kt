package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.local.InMemoryPendingTokenRevocations
import br.com.fieldcompanion.data.scan.SignInQrCode
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QrSignInFlowTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun credentialsReadFromQrAreNotSentUntilTheLocalHttpsCertificateIsAccepted() = runBlocking {
        val https = HttpsTestServer(temp.root)
        try {
            val fakeNetBox = FakeNetBox45()
            fakeNetBox.override = { request ->
                when (request.requestUrl?.encodedPath) {
                    "/api/users/tokens/provision/" -> MockResponse().setHeader("Content-Type", "application/json")
                        .setBody("""{"id":91,"version":2,"key":"fixture-key","token":"fixture-secret","user":{"id":2,"username":"field.tech"}}""")
                    "/api/status/" -> MockResponse().setHeader("Content-Type", "application/json")
                        .setBody("""{"netbox-version":"4.7.6","plugins":{}}""")
                    "/api/authentication-check/" -> MockResponse().setHeader("Content-Type", "application/json")
                        .setBody("""{"id":2,"username":"field.tech"}""")
                    else -> null
                }
            }
            https.server.dispatcher = fakeNetBox
            val encode = { value: String -> URLEncoder.encode(value, StandardCharsets.UTF_8) }
            val parsed = SignInQrCode.parse(
                "nfc-login:v1?url=${encode(https.baseUrl)}&user=field.tech&password=${encode("fixture password")}",
            ) as SignInQrCode.Password

            val first = runCatching {
                NetBoxClient.signIn(parsed.url, parsed.username, parsed.password, "Test phone", null, https.transport)
            }.exceptionOrNull() as UntrustedCertificate
            assertEquals(0, https.server.requestCount)

            val pending = InMemoryPendingTokenRevocations()
            val verified = NetBoxClient.signIn(
                parsed.url, parsed.username, parsed.password, "Test phone", first.certificate.sha256,
                https.transport, pending,
            )
            assertEquals("field.tech", verified.authenticatedUsername)
            assertEquals(first.certificate.sha256, verified.credentials.certificateSha256)
            assertFalse(verified.credentials.toString().contains(parsed.password))
            val request = https.server.takeRequest()
            assertEquals("POST", request.method)
            assertTrue(request.body.readUtf8().contains("\"password\":\"fixture password\""))
        } finally {
            https.shutdown()
        }
    }
}
