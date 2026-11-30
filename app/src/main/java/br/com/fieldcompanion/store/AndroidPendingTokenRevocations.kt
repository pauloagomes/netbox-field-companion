package br.com.fieldcompanion.store

import android.content.Context
import android.util.Base64
import br.com.fieldcompanion.data.local.PendingRevocation
import br.com.fieldcompanion.data.local.PendingTokenRevocations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Tokens this app created and must still delete from NetBox, encrypted with their own Keystore
 * AES-GCM key in noBackupFilesDir (never in backups). Deliberately not removed by sign-out: an entry
 * leaves only when NetBox confirms the token is gone, or after the token's lifetime.
 */
internal class AndroidPendingTokenRevocations(context: Context) : PendingTokenRevocations {
    private val file = KeystoreFile(context.applicationContext, "field_companion_pending_revocations_key", "field_companion_pending_revocations.bin")
    private val lock = Mutex()

    override suspend fun all(): List<PendingRevocation> = lock.withLock { withContext(Dispatchers.IO) { readAll() } }

    override suspend fun add(revocation: PendingRevocation) = lock.withLock {
        withContext(Dispatchers.IO) {
            writeAll(readAll().filterNot { it.url == revocation.url && it.tokenId == revocation.tokenId } + revocation)
        }
    }

    override suspend fun remove(url: String, tokenId: Long) = lock.withLock {
        withContext(Dispatchers.IO) {
            val left = readAll().filterNot { it.url == url && it.tokenId == tokenId }
            if (left.isEmpty()) file.delete() else writeAll(left)
        }
    }

    private fun readAll(): List<PendingRevocation> {
        val plain = try {
            file.read() ?: return emptyList()
        } catch (_: UnreadableKeystoreFile) {
            return emptyList() // key lost: the tokens expire on their own
        }
        return plain.decodeToString().lineSequence().filter { it.isNotBlank() }.mapNotNull { line ->
            val f = line.split('\t')
            if (f.size != 5) return@mapNotNull null
            runCatching {
                PendingRevocation(dec(f[0]), dec(f[1]), f[2].toLong(), dec(f[3]).ifEmpty { null }, f[4].toLong())
            }.getOrNull()
        }.toList()
    }

    private fun writeAll(entries: List<PendingRevocation>) {
        val text = entries.joinToString("\n") { e ->
            listOf(enc(e.url), enc(e.token), e.tokenId.toString(), enc(e.certificateSha256.orEmpty()), e.createdAtMillis.toString()).joinToString("\t")
        }
        file.write(text.encodeToByteArray())
    }

    private fun enc(value: String) = Base64.encodeToString(value.encodeToByteArray(), Base64.NO_WRAP)
    private fun dec(value: String) = Base64.decode(value, Base64.NO_WRAP).decodeToString()
}
