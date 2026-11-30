package br.com.fieldcompanion.data.local

import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionRecoveryTest {
    private val marker = MemoryMarker()
    private val credentials = InMemoryCredentialStore()
    private val owner = NetBoxCredentials("https://example.invalid/", "fixture-token", SessionGeneration.create())
    private var cacheExists = true

    private fun recovery(delete: suspend (SessionCleanupTarget) -> Unit = { cacheExists = false }) =
        SessionRecovery(marker, credentials, { cacheExists }, delete)

    @Test fun cacheWithoutCredentialsStaysLockedUntilConfirmedCleanup() = runTest {
        assertTrue(runCatching { recovery().restoreCredentials() }.exceptionOrNull() is MissingCacheOwner)
        assertTrue(cacheExists)
        assertNull(marker.read())

        recovery().cleanUp(SessionCleanupTarget.ALL)

        assertFalse(cacheExists)
        assertNull(recovery().restoreCredentials())
    }

    @Test fun interruptedLogoutResumesBeforeOldCredentialsCanBeRead() = runTest {
        credentials.save(owner)
        val initial = recovery { target ->
            assertEquals(SessionCleanupTarget.ALL, target)
            assertEquals(target, marker.read())
            throw IOException("fixture interruption before deletion")
        }
        assertTrue(runCatching { initial.cleanUp(SessionCleanupTarget.ALL) }.isFailure)
        assertSame(owner, credentials.read())
        assertTrue(cacheExists)

        val reopened = recovery { target ->
            assertEquals(SessionCleanupTarget.ALL, target)
            cacheExists = false
        }
        assertNull(reopened.restoreCredentials())
        assertFalse(cacheExists)
        assertNull(credentials.read())
        assertNull(marker.read())
    }

    @Test fun interruptedAccountChangeDoesNotResumeOldSessionOrClearSampleData() = runTest {
        credentials.save(owner)
        marker.write(SessionCleanupTarget.SIGNED_IN)
        var samplePresent = true
        val reopened = recovery { target ->
            if (target == SessionCleanupTarget.ALL) samplePresent = false
            cacheExists = false
        }
        assertNull(reopened.restoreCredentials())
        assertTrue(samplePresent)
        assertFalse(cacheExists)
        assertNull(marker.read())
    }

    @Test fun validOwnerReopensLocalCacheAndOnlyAcceptsItsOwnGeneration() = runTest {
        credentials.save(owner)
        assertSame(owner, recovery().restoreCredentials())
        assertTrue(cacheExists)
        val generation = requireNotNull(owner.generation)
        val restored = requireNotNull(SessionGeneration.parse(generation.value))
        assertTrue(restored.accepts(generation.value))
        assertFalse(restored.accepts(SessionGeneration.create().value))
        assertFalse(restored.accepts(null))
        assertNull(SessionGeneration.parse("legacy"))
    }

    private class MemoryMarker : SessionCleanupMarker {
        private var pending: SessionCleanupTarget? = null

        override suspend fun read() = pending

        override suspend fun write(target: SessionCleanupTarget) {
            pending = target
        }

        override suspend fun clear() {
            pending = null
        }
    }
}
