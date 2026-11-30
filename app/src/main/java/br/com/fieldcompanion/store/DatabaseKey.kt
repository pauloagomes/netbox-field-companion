package br.com.fieldcompanion.store

import android.content.Context
import java.security.SecureRandom

/** A random 32-byte SQLCipher passphrase encrypted in the app's no-backup directory. */
internal class DatabaseKey(context: Context, alias: String, fileName: String) {
    private val file = KeystoreFile(context, alias, fileName)

    fun read(): ByteArray? = file.read()?.also {
        if (it.size != PASSPHRASE_BYTES) {
            it.fill(0)
            throw UnreadableKeystoreFile()
        }
    }

    fun create(): ByteArray {
        val passphrase = ByteArray(PASSPHRASE_BYTES).also(SecureRandom()::nextBytes)
        try {
            file.write(passphrase)
            return passphrase
        } catch (error: Exception) {
            passphrase.fill(0)
            throw error
        }
    }

    fun delete() = file.delete()

    private companion object {
        const val PASSPHRASE_BYTES = 32
    }
}
