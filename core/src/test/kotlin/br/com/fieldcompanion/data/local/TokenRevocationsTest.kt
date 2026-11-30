package br.com.fieldcompanion.data.local

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenRevocationsTest {
    private val url = "https://netbox.example.test/"
    private fun owned(id: Long) = NetBoxCredentials(url, "nbt_key$id.secret$id", ownedTokenId = id)

    @Test fun aRevokedTokenLeavesTheListAndAFailedOneStaysForTheNextStart() = runTest {
        val store = InMemoryPendingTokenRevocations()
        var fail = true
        val revoked = mutableListOf<Long>()
        val revocations = TokenRevocations(store, { if (fail) throw java.io.IOException("offline") else revoked += it.tokenId }, 10_000, clock = { 1_000 })
        revocations.remember(owned(7))
        revocations.retryAll(inUse = null)
        assertEquals(listOf(7L), store.all().map { it.tokenId }) // offline: kept
        fail = false
        revocations.retryAll(inUse = null) // next start
        assertEquals(listOf(7L), revoked)
        assertTrue(store.all().isEmpty())
    }

    @Test fun theSessionsOwnTokenIsNeverRevokedAndOldEntriesAreDropped() = runTest {
        val store = InMemoryPendingTokenRevocations()
        val revoked = mutableListOf<Long>()
        var now = 1_000L
        val revocations = TokenRevocations(store, { revoked += it.tokenId }, 10_000, clock = { now })
        revocations.remember(owned(7)) // adopted by the session, removal didn't happen
        store.add(PendingRevocation(url, "nbt_old.x", 8, null, createdAtMillis = 0))
        now = TokenRevocations.DEFAULT_MAX_AGE_MILLIS + 10
        revocations.retryAll(inUse = owned(7))
        assertTrue(revoked.isEmpty())                                  // 7 in use, 8 long expired
        assertEquals(listOf(7L), store.all().map { it.tokenId })
        revocations.adopt(owned(7))
        assertTrue(store.all().isEmpty())
        assertFalse(PendingRevocation(url, "secret-token", 9, null, 0).toString().contains("secret"))
    }

    @Test fun aSaveFailureRevokesTheNewTokenAndASuccessAdoptsIt() = runTest {
        val store = InMemoryPendingTokenRevocations()
        val revoked = mutableListOf<Long>()
        val revocations = TokenRevocations(store, { revoked += it.tokenId }, 1_000)
        val failed = owned(7)
        val saved = owned(8)
        revocations.remember(failed)
        revocations.remember(saved)

        val error = java.io.IOException("could not save")
        assertEquals(error, runCatching { revocations.saveForSession(failed) { throw error } }.exceptionOrNull())
        revocations.saveForSession(saved) {
            assertEquals(listOf(8L), store.all().map { it.tokenId })
        }

        assertEquals(listOf(7L), revoked)
        assertTrue(store.all().isEmpty())
    }

    @Test fun aTryIsNotCutShortByCancellingTheCaller() = runTest {
        val store = InMemoryPendingTokenRevocations()
        val gate = CompletableDeferred<Unit>()
        val revocations = TokenRevocations(store, { gate.await() }, 10_000)
        val entry = PendingRevocation.of(owned(7), 0)!!
        store.add(entry)
        val job = launch { revocations.tryNow(entry) }
        runCurrent()
        job.cancel() // e.g. the sign-in screen was closed
        gate.complete(Unit)
        job.join()
        assertTrue(store.all().isEmpty()) // it finished and removed the entry anyway
    }

    @Test fun signOutWritesTheMarkerBeforeAnyCallAndTheNextStartFinishes() = runTest {
        val events = mutableListOf<String>()
        val marker = RecordingMarker(events)
        val credentials = InMemoryCredentialStore().apply { save(owned(7)) }
        var deleteData = 0
        val store = InMemoryPendingTokenRevocations()
        var interrupted = true
        val revocations = TokenRevocations(store, { events += "DELETE" }, 1_000)
        val recovery = SessionRecovery(
            marker, credentials, { false }, { events += "local cleanup"; deleteData++ },
            secureRevocation = {
                events += "record"
                if (interrupted) throw kotlinx.coroutines.CancellationException()
                revocations.secure(it)
            },
        )
        val signingOut = launch { recovery.cleanUp(SessionCleanupTarget.ALL) }
        signingOut.join()
        assertEquals(listOf("marker", "local cleanup", "record"), events)
        assertEquals(SessionCleanupTarget.ALL, marker.value)
        interrupted = false
        assertEquals(null, recovery.restoreCredentials())
        assertEquals(listOf(7L), store.all().map { it.tokenId })
        assertEquals(2, deleteData)
        revocations.retryAll(inUse = null)
        assertEquals(listOf("marker", "local cleanup", "record", "local cleanup", "record", "DELETE"), events)
    }

    @Test fun anUnwritableListAndAFailedDeleteKeepTheSessionLockedUntilARestartSecuresIt() = runTest {
        val marker = RecordingMarker(mutableListOf())
        val credentials = InMemoryCredentialStore().apply { save(owned(7)) }
        val store = FlakyPendingStore()
        var online = false
        val revoked = mutableListOf<Long>()
        val revocations = TokenRevocations(store, {
            if (!online) throw java.io.IOException("offline")
            revoked += it.tokenId
        }, 1_000)
        var cache = true
        fun recovery() = SessionRecovery(marker, credentials, { cache }, { cache = false }, revocations::secure)

        store.writable = false
        val signOut = runCatching { recovery().cleanUp(SessionCleanupTarget.ALL) }.exceptionOrNull()
        assertTrue(signOut is RevocationNotSecured)
        assertFalse(cache)                                   // local data is gone
        assertEquals(7L, credentials.read()?.ownedTokenId)   // the token is not abandoned
        assertEquals(SessionCleanupTarget.ALL, marker.value) // and the session stays locked

        // Restart, still nothing works: the session is not restored and nothing is lost.
        assertTrue(runCatching { recovery().restoreCredentials() }.exceptionOrNull() is RevocationNotSecured)
        assertEquals(7L, credentials.read()?.ownedTokenId)
        assertEquals(SessionCleanupTarget.ALL, marker.value)

        // Restart with the encrypted list writable again: recorded, then cleared; revoked later.
        store.writable = true
        assertEquals(null, recovery().restoreCredentials())
        assertEquals(null, credentials.read())
        assertEquals(null, marker.value)
        assertEquals(listOf(7L), store.all().map { it.tokenId })
        online = true
        revocations.retryAll(inUse = null)
        assertEquals(listOf(7L), revoked)
        assertTrue(store.all().isEmpty())
    }

    @Test fun anUnwritableListStillClearsOnceNetBoxConfirmsTheDeletion() = runTest {
        val marker = RecordingMarker(mutableListOf())
        val credentials = InMemoryCredentialStore().apply { save(owned(7)) }
        val store = FlakyPendingStore().apply { writable = false }
        val revoked = mutableListOf<Long>()
        val revocations = TokenRevocations(store, { revoked += it.tokenId }, 1_000)
        SessionRecovery(marker, credentials, { false }, { }, revocations::secure).cleanUp(SessionCleanupTarget.ALL)
        assertEquals(listOf(7L), revoked)
        assertEquals(null, credentials.read())
        assertEquals(null, marker.value)
    }

    @Test fun aPastedTokenNeedsNoRevocationAndAFailedRevokeIsKept() = runTest {
        val store = InMemoryPendingTokenRevocations()
        val revocations = TokenRevocations(store, { throw br.com.fieldcompanion.data.FieldError.NotFound }, 1_000)
        revocations.secure(NetBoxCredentials(url, "pasted")) // nothing to record
        assertTrue(store.all().isEmpty())
        val entry = PendingRevocation.of(owned(7), 0)!!
        store.add(entry)
        assertFalse(revocations.tryNow(entry)) // revoke threw (e.g. a proxy's 404): kept for the next start
        assertEquals(listOf(7L), store.all().map { it.tokenId })
    }

    private class RecordingMarker(val events: MutableList<String>) : SessionCleanupMarker {
        var value: SessionCleanupTarget? = null
        override suspend fun read() = value
        override suspend fun write(target: SessionCleanupTarget) { events += "marker"; value = target }
        override suspend fun clear() { value = null }
    }

    private class FlakyPendingStore : PendingTokenRevocations {
        private val inner = InMemoryPendingTokenRevocations()
        var writable = true
        override suspend fun all() = inner.all()
        override suspend fun add(revocation: PendingRevocation) {
            if (!writable) throw java.io.IOException("keystore unavailable")
            inner.add(revocation)
        }
        override suspend fun remove(url: String, tokenId: Long) = inner.remove(url, tokenId)
    }
}
