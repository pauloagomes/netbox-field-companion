package br.com.fieldcompanion.store

import android.content.Context
import android.util.AtomicFile
import br.com.fieldcompanion.data.local.SessionCleanupMarker
import br.com.fieldcompanion.data.local.SessionCleanupTarget
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A private journal that records only the scope of an already confirmed cleanup. */
internal class AndroidSessionCleanupMarker(
    context: Context,
    name: String = "field_session_cleanup",
) : SessionCleanupMarker {
    private val path = File(context.noBackupFilesDir, name)
    private val file = AtomicFile(path)
    private val journalFiles = listOf(path, File(path.parentFile, "$name.new"), File(path.parentFile, "$name.bak"))

    override suspend fun read(): SessionCleanupTarget? = withContext(Dispatchers.IO) {
        val value = try {
            file.readFully().decodeToString()
        } catch (error: FileNotFoundException) {
            if (journalFiles.any { it.exists() }) throw error
            return@withContext null
        }
        SessionCleanupTarget.entries.firstOrNull { it.name == value }
            ?: throw IOException("Unrecognized session cleanup marker")
    }

    override suspend fun write(target: SessionCleanupTarget) = withContext(Dispatchers.IO) {
        val bytes = target.name.encodeToByteArray()
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            file.finishWrite(stream)
        } catch (error: IOException) {
            file.failWrite(stream)
            throw error
        }
        check(file.readFully().contentEquals(bytes)) { "Could not record session cleanup." }
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        file.delete()
        check(journalFiles.none { it.exists() }) { "Could not clear the session cleanup marker." }
    }
}
