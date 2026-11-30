package br.com.fieldcompanion.data.local

import java.io.File
import java.io.IOException

/**
 * Whether a failure to open the local database means the file itself is unreadable. Only then is
 * the offline copy reset; any other failure (disk full while opening the WAL, file busy, I/O) keeps
 * the files and is reported, so a passing problem never costs the work list and the saved sites.
 */
object StoreFailures {
    private val corruptTypes = setOf("SQLiteDatabaseCorruptException", "SQLiteNotADatabaseException")
    private val corruptText = listOf("file is not a database", "database disk image is malformed")
    private val code = Regex("""\(code (\d+)""")
    private const val SQLITE_CORRUPT = 11
    private const val SQLITE_NOTADB = 26

    fun isCorruption(error: Throwable): Boolean = generateSequence(error) { it.cause }.take(8).any { e ->
        if (e::class.java.simpleName in corruptTypes) return@any true
        val message = e.message.orEmpty()
        // The whole number, then its primary code: 261 (BUSY_RECOVERY) is 5, 267 (CORRUPT_VTAB) is 11.
        val codes = code.findAll(message).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
        if (codes.isNotEmpty()) codes.any { (it and 0xFF) == SQLITE_CORRUPT || (it and 0xFF) == SQLITE_NOTADB }
        else message.lowercase().let { m -> corruptText.any { it in m } }
    }
}

/** The local store can't be opened right now and its files were kept. Shown to the technician. */
class LocalStoreUnavailable(cause: Throwable) : IOException("The offline copy cannot be opened right now", cause)

/** A discarded copy's images are still being revoked; nothing may be written until that ends. */
class ImageCleanupPending : IOException(
    "Cleanup of the previous offline copy's images did not finish. Free up space and reopen the app.",
)

/**
 * Opens the store only once a pending image revocation is finished: [open] runs after
 * [PlanImageRevocation.resumeIfPending], and if a revocation is still (or newly, e.g. by a reset
 * inside [open]) pending, the database is closed and [LocalStoreUnavailable] with
 * [ImageCleanupPending] is thrown. So no download can save images that a later retry of the
 * revocation would delete; every later read tries again.
 */
fun <T> openAfterRevocation(revocation: PlanImageRevocation?, open: () -> T, close: (T) -> Unit): T {
    if (revocation != null && !revocation.resumeIfPending()) throw LocalStoreUnavailable(ImageCleanupPending())
    val db = open()
    if (revocation != null && revocation.pending && !revocation.resumeIfPending()) {
        runCatching { close(db) }
        throw LocalStoreUnavailable(ImageCleanupPending())
    }
    return db
}

/**
 * Opens a database with [open], confirms it with [check] (e.g. `PRAGMA quick_check` is "ok") and
 * resets it with [reset] only when the file is confirmed unreadable: [check] says so, or the error
 * is a corruption ([StoreFailures]). Other errors close it and throw [LocalStoreUnavailable].
 */
fun <T> openOrRecover(open: () -> T, check: (T) -> Boolean, close: (T) -> Unit, reset: () -> T): T {
    val db = try {
        open()
    } catch (e: RuntimeException) {
        if (StoreFailures.isCorruption(e)) return reset()
        throw LocalStoreUnavailable(e)
    }
    val ok = try {
        check(db)
    } catch (e: RuntimeException) {
        runCatching { close(db) }
        if (StoreFailures.isCorruption(e)) return reset()
        throw LocalStoreUnavailable(e)
    }
    if (ok) return db
    runCatching { close(db) }
    return reset()
}

/**
 * Revokes the plan images of an offline copy that is discarded (reset or destructive migration),
 * like sign-out does: a persistent [marker] is written first, then the image key is replaced
 * ([revokeKey], so any file left behind can't be decrypted) and the files are deleted. If that
 * stops halfway, the marker stays and [resumeIfPending] finishes it on the next start.
 */
class PlanImageRevocation(
    private val marker: File,
    private val revokeKey: () -> Unit,
    private val deleteImages: () -> Unit,
) {
    /** Returns true when finished; false leaves the marker for the next start. */
    fun revoke(): Boolean {
        marker.parentFile?.mkdirs()
        if (!marker.exists() && !marker.createNewFile()) return false
        return finish()
    }

    fun resumeIfPending(): Boolean = !marker.exists() || finish()

    val pending: Boolean get() = marker.exists()

    private fun finish(): Boolean = try {
        revokeKey()
        deleteImages()
        marker.delete() || !marker.exists()
    } catch (_: Exception) {
        false
    }
}
