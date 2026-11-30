package br.com.fieldcompanion.store

import android.content.Context
import br.com.fieldcompanion.data.local.CredentialStore
import br.com.fieldcompanion.data.local.NetBoxCredentials
import br.com.fieldcompanion.data.local.SessionGeneration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class AndroidCredentialStore(
    context: Context,
    alias: String = "field_companion_credentials",
    fileName: String = "field_companion_credentials.bin",
) : CredentialStore {
    private val file = KeystoreFile(context.applicationContext, alias, fileName)
    private val lock = Mutex()

    override suspend fun read(): NetBoxCredentials? = withContext(Dispatchers.IO) {
        lock.withLock {
            val bytes = file.read() ?: return@withLock null
            try {
                // url, token, then optionally the session generation, a trusted certificate's SHA-256
                // and the id of a token this app created. Older files have fewer lines.
                val fields = bytes.decodeToString().split('\n', limit = 5)
                if (fields.size < 2) throw UnreadableKeystoreFile()
                val generation = fields.getOrNull(2)?.takeIf { it.isNotEmpty() }?.let {
                    SessionGeneration.parse(it) ?: throw UnreadableKeystoreFile()
                }
                val certificate = fields.getOrNull(3)?.takeIf { it.isNotEmpty() }
                val tokenId = fields.getOrNull(4)?.takeIf { it.isNotEmpty() }?.let { it.toLongOrNull() ?: throw UnreadableKeystoreFile() }
                try {
                    NetBoxCredentials(fields[0], fields[1], generation, certificate, tokenId)
                } catch (_: IllegalArgumentException) {
                    throw UnreadableKeystoreFile()
                }
            } finally {
                bytes.fill(0)
            }
        }
    }

    override suspend fun save(credentials: NetBoxCredentials) = withContext(Dispatchers.IO) {
        lock.withLock {
            require('\n' !in credentials.url && '\n' !in credentials.token)
            val bytes = buildString {
                append(credentials.url)
                append('\n')
                append(credentials.token)
                if (credentials.generation != null || credentials.certificateSha256 != null || credentials.ownedTokenId != null) {
                    append('\n').append(credentials.generation?.value.orEmpty())
                }
                if (credentials.certificateSha256 != null || credentials.ownedTokenId != null) {
                    append('\n').append(credentials.certificateSha256.orEmpty())
                }
                credentials.ownedTokenId?.let { append('\n').append(it) }
            }.encodeToByteArray()
            try {
                file.write(bytes)
            } finally {
                bytes.fill(0)
            }
        }
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        lock.withLock { file.delete() }
    }
}
