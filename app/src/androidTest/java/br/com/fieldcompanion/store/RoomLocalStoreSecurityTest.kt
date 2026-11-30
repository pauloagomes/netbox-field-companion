package br.com.fieldcompanion.store

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.fieldcompanion.data.local.Samples
import br.com.fieldcompanion.data.model.DeviceFilters
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.util.UUID

/** Encryption, atomic replacement and sign-out of the Room store, beyond the shared contract. */
@RunWith(AndroidJUnit4::class)
class RoomLocalStoreSecurityTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val tag = UUID.randomUUID().toString()
    private val store = newTestStore(tag)

    @After fun cleanUp() = runBlocking { store.clearAll() }

    private val dbFile: File get() = context.getDatabasePath("test-$tag.db")
    private val keyFile: File get() = File(context.noBackupFilesDir, "test-$tag.key")

    @Test fun databaseFileIsEncrypted() = runBlocking {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        assertTrue(dbFile.exists())
        val header = dbFile.inputStream().use { input -> ByteArray(16).also { input.read(it) } }
        // A plain SQLite file starts with "SQLite format 3\0".
        assertFalse(String(header, Charsets.US_ASCII).startsWith("SQLite format 3"))
        val bytes = dbFile.readBytes()
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("RT-A-01"))
    }

    @Test fun passphraseIsStoredEncryptedOutsideBackups() = runBlocking {
        store.workList() // opens the database and creates the key
        assertTrue(keyFile.exists())
        assertEquals(context.noBackupFilesDir.canonicalPath, keyFile.parentFile!!.canonicalPath)
        // version + IV length + 12-byte IV + 32-byte passphrase + 16-byte GCM tag
        assertTrue(keyFile.length() >= 2 + 12 + 32 + 16)
        assertTrue(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias("test_key_$tag"))
    }

    @Test fun anUnreadableDatabaseWithAValidKeyIsResetInsteadOfCrashing() = runBlocking {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        store.saveWorkList(listOf(Samples.work(1)))
        store.close()
        assertTrue(keyFile.exists()) // the key is fine; only the file is broken
        val size = dbFile.length()
        java.io.RandomAccessFile(dbFile, "rw").use { it.setLength(minOf(size / 2, 512)) } // truncated
        val reopened = newTestStore(tag) // like the next app start
        assertTrue(reopened.downloads().isEmpty()) // used to throw on the first query, every start
        assertTrue(reopened.workList().isEmpty())
        assertTrue(reopened.offlineResetPending.value) // the user is told once
        reopened.replaceSite(Samples.siteB(syncedAt = 2_000))
        assertEquals(listOf(Samples.SITE_B), newTestStore(tag).downloads().map { it.siteId })
    }

    @Test fun dataSurvivesANewStoreInstance() = runBlocking {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        store.saveWorkList(listOf(Samples.work(1), Samples.work(2, checked = true)))
        val reopened = newTestStore(tag) // same files: like an app restart
        assertEquals(Samples.siteA(1_000).normalized(), reopened.site(Samples.SITE_A))
        assertEquals(listOf(Samples.work(1), Samples.work(2, checked = true)), reopened.workList())
    }

    @Test fun failedTransactionKeepsThePreviousCopy() = runBlocking {
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        store.replaceSite(Samples.siteB(syncedAt = 2_000))
        // Device IDs can appear in multiple snapshots. Inject a write failure after the old
        // rows are removed to exercise SQLite rollback instead of relying on a key collision.
        val failure = runCatching {
            store.replaceSiteForTest(Samples.siteB(syncedAt = 9_000)) {
                assertNull("The old site has been deleted inside the transaction", store.site(Samples.SITE_B))
                throw SimulatedReplacementFailure()
            }
        }.exceptionOrNull()
        if (failure !is SimulatedReplacementFailure) {
            throw AssertionError("Expected the injected failure after deleting the old site", failure)
        }
        assertEquals(Samples.siteB(2_000).normalized(), store.site(Samples.SITE_B))
        assertEquals(2_000L, store.downloads().single { it.siteId == Samples.SITE_B }.syncedAtMillis)
        assertEquals(1, store.searchDevices("SW-B-01", DeviceFilters(), 10, 0).total)
    }

    private class SimulatedReplacementFailure : RuntimeException()

    @Test fun clearAllDeletesDatabaseKeyAndImages() = runBlocking {
        val images = File(context.filesDir, "test-images-$tag").apply { mkdirs() }
        val plan = File(images, "22.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        store.replaceSite(Samples.siteA(syncedAt = 1_000).copy(backgroundFiles = mapOf(22L to plan.path)))
        store.clearAll()
        assertFalse(dbFile.exists())
        assertFalse(keyFile.exists())
        assertFalse(images.exists())
        assertFalse(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias("test_key_$tag"))
        assertNotNull(store.workList()) // usable again with a new key
    }

    @Test fun missingKeystoreAliasResetsTheOfflineCopyOnce() = runBlocking {
        expectRecovery {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("test_key_$tag")
        }
    }

    @Test fun failedGcmAuthenticationResetsTheOfflineCopyOnce() = runBlocking {
        expectRecovery {
            val bytes = keyFile.readBytes()
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
            keyFile.writeBytes(bytes)
        }
    }

    private suspend fun expectRecovery(invalidate: () -> Unit) {
        val images = File(context.filesDir, "test-images-$tag").apply { mkdirs() }
        File(images, "22.png").writeBytes(byteArrayOf(1))
        store.replaceSite(Samples.siteA(syncedAt = 1_000))
        store.saveWorkList(listOf(Samples.work(1)))
        store.close()
        assertTrue(dbFile.exists())
        assertTrue(keyFile.exists())
        invalidate()

        val reopened = newTestStore(tag)
        try {
            assertTrue(reopened.downloads().isEmpty())
            assertTrue(reopened.workList().isEmpty())
            assertFalse(images.exists())
            assertTrue(reopened.offlineResetPending.value)
            reopened.replaceSite(Samples.siteA(syncedAt = 2_000))
            assertEquals(2_000L, reopened.downloads().single().syncedAtMillis)
        } finally {
            reopened.close()
        }
        val restarted = newTestStore(tag)
        try {
            assertEquals(2_000L, restarted.downloads().single().syncedAtMillis)
            assertTrue(restarted.offlineResetPending.value)
            restarted.acknowledgeOfflineReset()
            assertFalse(restarted.offlineResetPending.value)
            assertFalse(File(context.noBackupFilesDir, "test-$tag.key.reset").exists())
        } finally {
            restarted.close()
        }
    }

    @Test fun removingASiteDeletesItsImagesOnly(): Unit = runBlocking {
        val images = File(context.filesDir, "test-images-$tag").apply { mkdirs() }
        val plan = File(images, "22.png").apply { writeBytes(byteArrayOf(1)) }
        val outside = File(context.cacheDir, "not-ours-$tag.png").apply { writeBytes(byteArrayOf(1)) }
        store.replaceSite(Samples.siteA(syncedAt = 1_000).copy(backgroundFiles = mapOf(22L to plan.path, 21L to outside.path)))
        store.removeSite(Samples.SITE_A)
        assertFalse(plan.exists())
        assertTrue(outside.exists()) // never deletes outside the images folder
        outside.delete()
    }
}
