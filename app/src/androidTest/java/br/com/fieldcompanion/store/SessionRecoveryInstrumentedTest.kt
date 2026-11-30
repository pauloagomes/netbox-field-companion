package br.com.fieldcompanion.store

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.fieldcompanion.data.local.MissingCacheOwner
import br.com.fieldcompanion.data.local.NetBoxCredentials
import br.com.fieldcompanion.data.local.Samples
import br.com.fieldcompanion.data.local.SessionCleanupTarget
import br.com.fieldcompanion.data.local.SessionGeneration
import br.com.fieldcompanion.data.local.SessionRecovery
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionRecoveryInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "session-test-${UUID.randomUUID()}"
    private val store = RoomLocalStore(context, "$name.db", name, "$name.key", File(context.filesDir, name))
    private val credentials = AndroidCredentialStore(context, "$name-credential", "$name-credential")
    private fun marker() = AndroidSessionCleanupMarker(context, "$name-cleanup")

    @Test fun missingCredentialsCannotReopenExistingEncryptedCache() = runBlocking {
        try {
            store.replaceSite(Samples.siteA(syncedAt = 1_000L))
            store.close()
            val recovery = SessionRecovery(marker(), credentials, store::hasLocalArtifacts, deleteSessionData = { store.clearAll() })

            assertTrue(runCatching { recovery.restoreCredentials() }.exceptionOrNull() is MissingCacheOwner)
            assertTrue(store.hasLocalArtifacts())

            recovery.cleanUp(SessionCleanupTarget.ALL)
            assertNull(recovery.restoreCredentials())
            assertFalse(store.hasLocalArtifacts())
        } finally {
            cleanUp()
        }
    }

    @Test fun corruptedCredentialsKeepExistingCacheLocked() = runBlocking {
        try {
            credentials.save(NetBoxCredentials("https://example.invalid/", "fixture-token"))
            store.replaceSite(Samples.siteA(syncedAt = 1_000L))
            store.close()
            File(context.noBackupFilesDir, "$name-credential").writeBytes(byteArrayOf(1, 12, 0))
            val recovery = SessionRecovery(marker(), credentials, store::hasLocalArtifacts, deleteSessionData = { store.clearAll() })

            assertTrue(runCatching { recovery.restoreCredentials() }.exceptionOrNull() is UnreadableKeystoreFile)
            assertTrue(store.hasLocalArtifacts())
            assertNull(marker().read())

            recovery.cleanUp(SessionCleanupTarget.ALL)
            assertNull(recovery.restoreCredentials())
            assertFalse(store.hasLocalArtifacts())
        } finally {
            cleanUp()
        }
    }

    @Test fun newProcessResumesCleanupFromPrivateMarker() = runBlocking {
        val generation = SessionGeneration.create()
        try {
            credentials.save(NetBoxCredentials("https://example.invalid/", "fixture-token", generation))
            val restored = AndroidCredentialStore(context, "$name-credential", "$name-credential").read()
            assertEquals(generation, restored?.generation)
            store.replaceSite(Samples.siteA(syncedAt = 1_000L))
            val interrupted = SessionRecovery(marker(), credentials, store::hasLocalArtifacts, deleteSessionData = {
                store.close()
                throw IOException("fixture interruption")
            })
            assertTrue(runCatching { interrupted.cleanUp(SessionCleanupTarget.ALL) }.isFailure)
            assertEquals(SessionCleanupTarget.ALL, marker().read())
            assertTrue(File(context.noBackupFilesDir, "$name-cleanup").exists())

            val restarted = SessionRecovery(marker(), credentials, store::hasLocalArtifacts, deleteSessionData = { store.clearAll() })
            assertNull(restarted.restoreCredentials())
            assertNull(marker().read())
            assertFalse(store.hasLocalArtifacts())
        } finally {
            cleanUp()
        }
    }

    private suspend fun cleanUp() {
        store.clearAll()
        credentials.clear()
        marker().clear()
    }
}
