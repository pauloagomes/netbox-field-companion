package br.com.fieldcompanion.data.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A NetBox token this app created (sign-in with user name and password) that must be deleted from
 * the server: after sign-out, after replacing the account, or after a sign-in that failed once the
 * token existed. Kept encrypted on the phone ([PendingTokenRevocations]) until NetBox confirms.
 * [toString] never shows the token.
 */
class PendingRevocation(
    val url: String,
    val token: String,
    val tokenId: Long,
    val certificateSha256: String?,
    val createdAtMillis: Long,
) {
    init {
        require(tokenId > 0) { "Invalid token id" }
    }

    fun credentials() = NetBoxCredentials(url, token, certificateSha256 = certificateSha256, ownedTokenId = tokenId)

    override fun toString(): String = "PendingRevocation(#$tokenId, [redacted])"

    companion object {
        /** The token of [credentials], if this app created it. */
        fun of(credentials: NetBoxCredentials?, nowMillis: Long): PendingRevocation? {
            val id = credentials?.ownedTokenId ?: return null
            return PendingRevocation(credentials.url, credentials.token, id, credentials.certificateSha256, nowMillis)
        }
    }
}

/**
 * Sign-in failed after NetBox created a token, and NetBox did not confirm its deletion. [retained]
 * says whether it is kept encrypted for the start-up retry; if not, the user has to delete it in
 * NetBox. Carries no token or secret.
 */
class RevocationUnconfirmed(val retained: Boolean) : IllegalStateException("A created token could not be revoked")

/** Encrypted list of [PendingRevocation]s (Android: Keystore AES-GCM file outside backups). */
interface PendingTokenRevocations {
    suspend fun all(): List<PendingRevocation>
    /** Adds or replaces the entry for the same URL and token id. Must be durable when it returns. */
    suspend fun add(revocation: PendingRevocation)
    suspend fun remove(url: String, tokenId: Long)
}

class InMemoryPendingTokenRevocations : PendingTokenRevocations {
    private val entries = mutableListOf<PendingRevocation>()

    @Synchronized override fun toString() = "InMemoryPendingTokenRevocations(${entries.size})"

    override suspend fun all(): List<PendingRevocation> = synchronized(this) { entries.toList() }

    override suspend fun add(revocation: PendingRevocation) = synchronized(this) {
        entries.removeAll { it.url == revocation.url && it.tokenId == revocation.tokenId }
        entries += revocation
        Unit
    }

    override suspend fun remove(url: String, tokenId: Long) = synchronized(this) {
        entries.removeAll { it.url == url && it.tokenId == tokenId }
        Unit
    }
}

/**
 * Deletes the app's own tokens from NetBox, best effort. [revoke] returns normally when NetBox
 * confirms the deletion (2xx) or answers its own JSON 404 for that exact token (already gone);
 * anything else, a 404 from a proxy included, leaves the entry for the next try (at start-up) until
 * the token's lifetime ends. Each try runs under NonCancellable with [timeoutMillis], so a
 * cancelled screen or sign-in never abandons a token halfway.
 */
class TokenRevocations(
    private val store: PendingTokenRevocations,
    private val revoke: suspend (PendingRevocation) -> Unit,
    private val timeoutMillis: Long,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Records the token of [credentials] (if the app created it) before anything else is attempted. */
    suspend fun remember(credentials: NetBoxCredentials?) {
        PendingRevocation.of(credentials, clock())?.let { store.add(it) }
    }

    /**
     * Before the credentials of [credentials] are deleted: records their token for revocation, or,
     * when the encrypted list can't be written, revokes it now. Throws [RevocationNotSecured] when
     * neither worked, so the caller keeps the credentials and retries later.
     */
    suspend fun secure(credentials: NetBoxCredentials?) {
        val entry = PendingRevocation.of(credentials, clock()) ?: return
        val recorded = try {
            store.add(entry)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!recorded && !tryNow(entry)) throw RevocationNotSecured()
    }

    /** Signed in with it: the token is the session's now, no longer an orphan. */
    suspend fun adopt(credentials: NetBoxCredentials) {
        val id = credentials.ownedTokenId ?: return
        store.remove(credentials.url, id)
    }

    suspend fun saveForSession(credentials: NetBoxCredentials, save: suspend () -> Unit) {
        try {
            save()
        } catch (error: Exception) {
            tryNow(credentials)
            throw error
        }
        // If removing the entry fails, startup skips the token in the saved session.
        runCatching { adopt(credentials) }
    }

    suspend fun tryNow(credentials: NetBoxCredentials?) {
        PendingRevocation.of(credentials, clock())?.let { tryNow(it) }
    }

    /** Tries one entry now; true when NetBox confirms that it deleted the token. */
    suspend fun tryNow(revocation: PendingRevocation): Boolean = withContext(NonCancellable) {
        val done = withTimeoutOrNull(timeoutMillis) {
            try {
                revoke(revocation)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        } == true
        if (done) runCatching { store.remove(revocation.url, revocation.tokenId) }
        done
    }

    /**
     * Retries every entry except the token the current session uses ([inUse], adopted but maybe not
     * yet removed). Entries older than [maxAgeMillis] are dropped: such a token has expired anyway.
     */
    suspend fun retryAll(
        inUse: NetBoxCredentials?,
        entries: List<PendingRevocation>? = null,
        maxAgeMillis: Long = DEFAULT_MAX_AGE_MILLIS,
    ) {
        val now = clock()
        for (entry in entries ?: store.all()) {
            if (inUse != null && entry.url == inUse.url && entry.tokenId == inUse.ownedTokenId && entry.token == inUse.token) continue
            if (now - entry.createdAtMillis > maxAgeMillis) {
                runCatching { store.remove(entry.url, entry.tokenId) }
                continue
            }
            tryNow(entry)
        }
    }

    companion object {
        /** A sign-in token lives 90 days; a little more covers clock differences. */
        const val DEFAULT_MAX_AGE_MILLIS = 92L * 24 * 60 * 60 * 1000
    }
}
