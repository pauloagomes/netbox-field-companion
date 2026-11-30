package br.com.fieldcompanion.store

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class UnreadableKeystoreFile : IOException("Encrypted local data could not be decrypted")

/** Private AES-GCM file. Format: version (1 byte), IV length (1 byte), IV, ciphertext and tag. */
internal class KeystoreFile(context: Context, private val alias: String, fileName: String) {
    private val path = File(context.noBackupFilesDir, fileName)
    private val file = AtomicFile(path)

    fun read(): ByteArray? {
        val blob = try {
            file.readFully()
        } catch (error: FileNotFoundException) {
            if (path.exists()) throw error
            return null
        }
        if (blob.size < 2 || blob[0] != FORMAT_VERSION) throw UnreadableKeystoreFile()
        val ivLength = blob[1].toInt()
        if (ivLength != 12 || blob.size < 2 + ivLength + TAG_BITS / 8) throw UnreadableKeystoreFile()
        try {
            val key = existingKey() ?: throw UnreadableKeystoreFile()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, blob, 2, ivLength))
            return cipher.doFinal(blob, 2 + ivLength, blob.size - 2 - ivLength)
        } catch (_: GeneralSecurityException) {
            throw UnreadableKeystoreFile()
        }
    }

    fun write(plain: ByteArray) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: createKey())
        val iv = cipher.iv
        val sealed = byteArrayOf(FORMAT_VERSION, iv.size.toByte()) + iv + cipher.doFinal(plain)
        val stream = file.startWrite()
        try {
            stream.write(sealed)
            file.finishWrite(stream)
        } catch (error: IOException) {
            file.failWrite(stream)
            throw error
        }
        check(file.readFully().contentEquals(sealed)) { "Could not save encrypted local data." }
    }

    fun delete() {
        file.delete()
        val legacyTemp = File(path.parentFile, "${path.name}.tmp")
        check(legacyTemp.delete() || !legacyTemp.exists()) { "Could not delete encrypted local data." }
        check(!path.exists() && listOf(".bak", ".new").none { File(path.parentFile, path.name + it).exists() }) {
            "Could not delete encrypted local data."
        }
        keyStore().deleteEntry(alias)
    }

    private fun keyStore() = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun existingKey(): SecretKey? =
        (keyStore().getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey

    private fun createKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val FORMAT_VERSION: Byte = 1
    }
}
