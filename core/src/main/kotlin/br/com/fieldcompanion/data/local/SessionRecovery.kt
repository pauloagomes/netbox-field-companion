package br.com.fieldcompanion.data.local

import java.util.UUID

/** A random, non-secret identifier. It changes whenever a new session is established. */
@JvmInline
value class SessionGeneration private constructor(val value: String) {
    fun accepts(workGeneration: String?): Boolean = workGeneration == value

    companion object {
        fun create(): SessionGeneration = SessionGeneration(UUID.randomUUID().toString())

        fun parse(value: String?): SessionGeneration? {
            if (value == null || value.length != 36) return null
            val canonical = try {
                UUID.fromString(value).toString()
            } catch (_: IllegalArgumentException) {
                return null
            }
            return if (canonical == value) SessionGeneration(value) else null
        }
    }
}

enum class SessionCleanupTarget { ALL, SIGNED_IN }

interface SessionCleanupMarker {
    suspend fun read(): SessionCleanupTarget?
    suspend fun write(target: SessionCleanupTarget)
    suspend fun clear()
}

class MissingCacheOwner : IllegalStateException("The saved inventory has no recoverable owner")

/**
 * The token of the saved session could neither be recorded for revocation nor confirmed deleted by
 * NetBox. The credentials and the cleanup marker are kept, so the session stays locked and the next
 * try (Clear local data, or the next start) can still revoke it.
 */
class RevocationNotSecured : IllegalStateException("The token could not be recorded or revoked")

/** Restores an owner only after finishing any previously confirmed cleanup. */
class SessionRecovery(
    private val marker: SessionCleanupMarker,
    private val credentials: CredentialStore,
    private val hasSignedInCache: suspend () -> Boolean,
    private val deleteSessionData: suspend (SessionCleanupTarget) -> Unit,
    /**
     * Must return only once the token of the given credentials (if the app created it) is durably
     * recorded for revocation or confirmed deleted; it throws otherwise, and nothing is cleared.
     */
    private val secureRevocation: suspend (NetBoxCredentials) -> Unit = {},
) {
    suspend fun restoreCredentials(): NetBoxCredentials? {
        marker.read()?.let { finish(it) }
        val stored = credentials.read()
        if (stored == null && hasSignedInCache()) throw MissingCacheOwner()
        return stored
    }

    suspend fun cleanUp(target: SessionCleanupTarget) {
        marker.write(target)
        finish(target)
    }

    private suspend fun finish(target: SessionCleanupTarget) {
        val stored = try {
            credentials.read()
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            null // unreadable: no token is left to revoke, and it must not prevent local sign-out
        }
        deleteSessionData(target)
        // Keep the token (and the marker that locks the session) until its revocation is safe.
        stored?.let { secureRevocation(it) }
        credentials.clear()
        marker.clear()
    }
}
