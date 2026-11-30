package br.com.fieldcompanion.data.local

import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StoreRecoveryTest {
    @get:Rule val temp = TemporaryFolder()

    // Same simple names as the SQLite/SQLCipher exceptions.
    class SQLiteDatabaseCorruptException(message: String) : RuntimeException(message)
    class SQLiteDiskIOException(message: String) : RuntimeException(message)
    class SQLiteFullException(message: String) : RuntimeException(message)

    @Test fun onlyConfirmedCorruptionResets() {
        assertTrue(StoreFailures.isCorruption(SQLiteDatabaseCorruptException("malformed")))
        assertTrue(StoreFailures.isCorruption(RuntimeException("file is not a database (code 26 SQLITE_NOTADB)")))
        assertTrue(StoreFailures.isCorruption(IllegalStateException("open failed", RuntimeException("database disk image is malformed (code 11)"))))
        assertFalse(StoreFailures.isCorruption(SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)")))
        assertFalse(StoreFailures.isCorruption(SQLiteDiskIOException("disk I/O error (code 4874 SQLITE_IOERR_SHMSIZE)")))
        assertFalse(StoreFailures.isCorruption(RuntimeException("database is locked (code 5 SQLITE_BUSY)")))
    }

    @Test fun sqliteCodesAreComparedByTheirPrimaryCode() {
        fun e(code: Int, name: String) = RuntimeException("error (code $code $name)")
        assertFalse(StoreFailures.isCorruption(e(261, "SQLITE_BUSY_RECOVERY")))  // used to match "(code 26"
        assertTrue(StoreFailures.isCorruption(e(267, "SQLITE_CORRUPT_VTAB")))    // 267 and 0xff = 11
        assertFalse(StoreFailures.isCorruption(e(5, "SQLITE_BUSY")))
        assertFalse(StoreFailures.isCorruption(e(517, "SQLITE_BUSY_SNAPSHOT")))
        assertTrue(StoreFailures.isCorruption(e(11, "SQLITE_CORRUPT")))
        assertTrue(StoreFailures.isCorruption(e(26, "SQLITE_NOTADB")))
        assertFalse(StoreFailures.isCorruption(RuntimeException("database is locked (code 261 SQLITE_BUSY_RECOVERY): file is not a database?")))
        assertTrue(StoreFailures.isCorruption(SQLiteDatabaseCorruptException("no code"))) // the type, when there is one
    }

    @Test fun anyUnfinishedRevocationBlocksTheStoreOnEachOfTheThreePaths() {
        val marker = File(temp.root, "nb2/plan-images.revoke")
        var failDelete = true
        val revocation = PlanImageRevocation(marker, revokeKey = {}, deleteImages = { if (failDelete) throw java.io.IOException("busy") })
        var closed = 0
        fun attempt(open: () -> String) = runCatching { openAfterRevocation(revocation, open, close = { closed++ }) }.exceptionOrNull()

        // 1. Start-up: resumeIfPending() returns false for a marker left by an earlier run.
        assertFalse(revocation.revoke())
        var opened = false
        assertTrue(attempt { opened = true; "db" }?.cause is ImageCleanupPending)
        assertFalse(opened) // the database isn't even opened
        failDelete = false
        assertTrue(revocation.resumeIfPending())
        failDelete = true

        // 2. Destructive migration: Room's callback calls revoke() while opening, and it returns false.
        assertTrue(attempt { check(!revocation.revoke()); "db" }?.cause is ImageCleanupPending)
        assertEquals(1, closed)
        failDelete = false
        assertTrue(revocation.resumeIfPending())
        failDelete = true

        // 3. Reset of a corrupt copy: revoke() returns false inside openOrRecover's reset.
        val reset = attempt {
            openOrRecover(open = { "corrupt" }, check = { false }, close = {}, reset = { check(!revocation.revoke()); "fresh" })
        }
        assertTrue(reset?.cause is ImageCleanupPending)
        assertEquals(2, closed)

        // Once the cleanup can finish, the same call releases the store.
        failDelete = false
        assertEquals("db", openAfterRevocation(revocation, open = { "db" }, close = { closed++ }))
        assertFalse(revocation.pending)
    }

    @Test fun aPendingRevocationBlocksTheStoreUntilItFinishesAndNewImagesThenSurvive() = runTest {
        var key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val dir = File(temp.root, "plans")
        val images = DirectoryPlanImages(dir, AesGcmPlanImageCipher { key })
        val marker = File(temp.root, "nb/plan-images.revoke")
        var failDelete = true
        val revocation = PlanImageRevocation(
            marker,
            revokeKey = { key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() },
            deleteImages = { if (failDelete) throw java.io.IOException("busy") else dir.deleteRecursively() },
        )
        var opens = 0
        fun open() = openAfterRevocation(revocation, open = { opens++; "db" }, close = {})
        assertFalse(revocation.revoke()) // a reset whose delete failed
        val blocked = runCatching { open() }.exceptionOrNull()
        assertTrue(blocked is LocalStoreUnavailable && blocked.cause is ImageCleanupPending) // no store, no downloads
        assertEquals(0, opens)
        failDelete = false
        assertEquals("db", open()) // the retry finishes the revocation first
        val fresh = images.save(1, 50, PlanImageType.PNG, TestImages.png(32, 32))
        assertEquals("db", open()) // next start: nothing pending
        assertTrue(File(fresh).exists())
        assertArrayEquals(TestImages.png(32, 32), images.read(1, fresh))
        // A reset inside open that leaves the revocation pending also keeps the store closed.
        var closed = 0
        failDelete = true
        val again = runCatching { openAfterRevocation(revocation, open = { revocation.revoke(); "db" }, close = { closed++ }) }.exceptionOrNull()
        assertTrue(again is LocalStoreUnavailable)
        assertEquals(1, closed)
    }

    @Test fun aPassingFailureKeepsTheFilesAndIsReported() {
        val db = temp.newFile("field.db").apply { writeText("saved work list and sites") }
        var resets = 0
        val error = runCatching {
            openOrRecover(
                open = { throw SQLiteFullException("database or disk is full (code 13)") },
                check = { true }, close = {}, reset = { resets++; db.delete(); "fresh" },
            )
        }.exceptionOrNull()
        assertTrue(error is LocalStoreUnavailable)
        assertEquals(0, resets)
        assertEquals("saved work list and sites", db.readText()) // nothing deleted
        // Failing during the check (e.g. opening the WAL) is the same.
        val again = runCatching {
            openOrRecover(open = { "db" }, check = { throw SQLiteDiskIOException("disk I/O error") }, close = {}, reset = { resets++; "fresh" })
        }.exceptionOrNull()
        assertTrue(again is LocalStoreUnavailable)
        assertEquals(0, resets)
    }

    @Test fun confirmedCorruptionResets() {
        var closed = 0
        assertEquals("fresh", openOrRecover(open = { "db" }, check = { false }, close = { closed++ }, reset = { "fresh" })) // quick_check not ok
        assertEquals(1, closed)
        assertEquals("fresh", openOrRecover(open = { throw RuntimeException("file is not a database") }, check = { true }, close = {}, reset = { "fresh" }))
        assertEquals("db", openOrRecover(open = { "db" }, check = { true }, close = {}, reset = { "fresh" }))
    }

    @Test fun anInterruptedRevocationFinishesOnTheNextStartAndOldImagesNoLongerDecrypt() = runTest {
        var key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val dir = File(temp.root, "plans")
        val images = DirectoryPlanImages(dir, AesGcmPlanImageCipher { key })
        val png = TestImages.png(64, 64)
        val old = images.save(1, 50, PlanImageType.PNG, png)
        assertArrayEquals(png, images.read(1, old))
        val marker = File(temp.root, "no-backup/plan-images.revoke")
        var failDelete = true
        val revocation = PlanImageRevocation(
            marker,
            revokeKey = { key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() },
            deleteImages = { if (failDelete) throw java.io.IOException("busy") else check(dir.deleteRecursively()) },
        )
        assertFalse(revocation.revoke())         // reset: the key is replaced but deleting fails
        assertTrue(revocation.pending)            // persistent marker
        assertNull(images.read(1, old))           // the old image can't be decrypted any more
        failDelete = false
        assertTrue(revocation.resumeIfPending())  // next start finishes it
        assertFalse(revocation.pending)
        assertFalse(File(old).exists())
        assertTrue(revocation.resumeIfPending())  // nothing pending: no-op
    }
}
