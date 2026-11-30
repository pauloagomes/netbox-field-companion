package br.com.fieldcompanion.netbox

import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSession
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient
import okhttp3.internal.tls.OkHostnameVerifier

/**
 * Thrown only by [NetBoxClient.verifyConnection] when the system does not trust the server's
 * certificate (unknown issuer, self-signed, expired or another host name). The screen shows
 * [certificate] and may retry with its [CertificateDetails.sha256] pinned. Never logged.
 */
class UntrustedCertificate internal constructor(val certificate: CertificateDetails) :
    Exception("The server certificate is not trusted")

/** What the user sees before trusting a certificate. [sha256] is the pin (lowercase hex). */
class CertificateDetails internal constructor(
    val sha256: String,
    val subject: String,
    val issuer: String,
    val notBefore: Instant,
    val notAfter: Instant,
    val selfSigned: Boolean,
    val matchesHost: Boolean,
) {
    /** Upper-case, colon-separated, as browsers and `openssl x509 -fingerprint -sha256` print it. */
    val fingerprint: String get() = sha256.uppercase().chunked(2).joinToString(":")

    fun isCurrent(now: Instant = Instant.now()): Boolean = !now.isBefore(notBefore) && !now.isAfter(notAfter)

    internal companion object {
        fun of(certificate: X509Certificate, host: String) = CertificateDetails(
            sha256 = sha256(certificate),
            subject = certificate.subjectX500Principal.name,
            issuer = certificate.issuerX500Principal.name,
            notBefore = certificate.notBefore.toInstant(),
            notAfter = certificate.notAfter.toInstant(),
            selfSigned = certificate.subjectX500Principal == certificate.issuerX500Principal,
            matchesHost = OkHostnameVerifier.verify(host, certificate),
        )
    }
}

internal fun sha256(certificate: X509Certificate): String =
    MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) }

/**
 * Trust for one NetBox URL.
 * - No pin: system trust (on Android, the app's network security config), as before.
 * - Pin saved for the URL: every handshake requires that exact leaf certificate (SHA-256), within
 *   its validity dates. Any other certificate is refused, even one the system trusts, so a
 *   substitute valid for the host can't receive the token without the warning.
 * In both cases the host name (or IP) must match the certificate. The last refused certificate is
 * kept for [NetBoxClient.verifyConnection].
 */
internal class CertificateTrust(private val system: X509TrustManager, private val pin: String?) {
    private val refused = AtomicReference<X509Certificate?>(null)

    fun takeRefused(): X509Certificate? = refused.getAndSet(null)

    private fun pinned(certificate: X509Certificate?) = pin != null && certificate != null && sha256(certificate) == pin

    private inline fun check(chain: Array<out X509Certificate>?, systemCheck: () -> Unit) {
        val leaf = chain?.firstOrNull()
        if (pin != null) {
            // Pinned: only the exact leaf, whatever the system thinks of the chain.
            if (!pinned(leaf)) {
                leaf?.let { refused.set(it) }
                throw CertificateException("The server certificate is not the one trusted for this NetBox")
            }
            try {
                leaf!!.checkValidity() // an expired pinned certificate is refused (and stays reported)
            } catch (error: CertificateException) {
                refused.set(leaf)
                throw error
            }
            return
        }
        try {
            systemCheck()
        } catch (error: CertificateException) {
            leaf?.let { refused.set(it) }
            throw error
        }
    }

    private val manager = object : X509ExtendedTrustManager() {
        private val extended = system as? X509ExtendedTrustManager

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
            check(chain) { extended?.checkServerTrusted(chain, authType, socket) ?: system.checkServerTrusted(chain, authType) }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
            check(chain) { extended?.checkServerTrusted(chain, authType, engine) ?: system.checkServerTrusted(chain, authType) }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            check(chain) { system.checkServerTrusted(chain, authType) }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = refuseClients()
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = refuseClients()
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = refuseClients()
        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers

        private fun refuseClients(): Nothing = throw CertificateException("Client certificates are not accepted")
    }

    /** The host name or IP must match the certificate, pinned or not. */
    private fun verifyHost(host: String, session: SSLSession): Boolean {
        if (OkHostnameVerifier.verify(host, session)) return true
        val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull()
        leaf?.let { refused.set(it) }
        return false
    }

    fun applyTo(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }
        return builder.sslSocketFactory(context.socketFactory, manager).hostnameVerifier(::verifyHost)
    }

    companion object {
        fun systemTrustManager(): X509TrustManager =
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                .apply { init(null as KeyStore?) }
                .trustManagers.filterIsInstance<X509TrustManager>().single()
    }
}
