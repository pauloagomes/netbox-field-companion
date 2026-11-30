package br.com.fieldcompanion.data.local

/**
 * [certificateSha256] is the SHA-256 (64 lowercase hex digits) of a server certificate the user
 * chose to trust after a warning, for this [url] only. Null means system trust only.
 *
 * [ownedTokenId] is the NetBox id of a token this app created at sign-in with a user name and
 * password. Only such a token is deleted from NetBox on sign-out; a token the user pasted
 * (null here) is never touched.
 */
class NetBoxCredentials(
    val url: String,
    val token: String,
    val generation: SessionGeneration? = null,
    val certificateSha256: String? = null,
    val ownedTokenId: Long? = null,
) {
    init {
        require(certificateSha256 == null || CERTIFICATE_SHA256.matches(certificateSha256)) { "Invalid certificate fingerprint" }
        require(ownedTokenId == null || ownedTokenId > 0) { "Invalid token id" }
    }

    fun withCertificate(pin: String?) = NetBoxCredentials(url, token, generation, pin, ownedTokenId)

    override fun toString(): String = "NetBoxCredentials([redacted])"

    companion object {
        private val CERTIFICATE_SHA256 = Regex("[0-9a-f]{64}")
    }
}

interface CredentialStore {
    suspend fun read(): NetBoxCredentials?
    suspend fun save(credentials: NetBoxCredentials)
    suspend fun clear()
}

class InMemoryCredentialStore : CredentialStore {
    @Volatile private var credentials: NetBoxCredentials? = null

    override suspend fun read(): NetBoxCredentials? = credentials

    override suspend fun save(credentials: NetBoxCredentials) {
        this.credentials = credentials
    }

    override suspend fun clear() {
        credentials = null
    }
}
