package br.com.fieldcompanion.data.local

import java.io.File
import java.security.GeneralSecurityException
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Image formats accepted for floor-plan backgrounds. */
enum class PlanImageType(val mimeType: String, val extension: String) {
    PNG("image/png", "png"),
    JPEG("image/jpeg", "jpg"),
    WEBP("image/webp", "webp");

    /** True when [bytes] start with this format's signature (the header alone is not trusted). */
    fun matches(bytes: ByteArray): Boolean = when (this) {
        PNG -> bytes.startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        JPEG -> bytes.startsWith(0xFF, 0xD8, 0xFF)
        WEBP -> bytes.size >= 12 && bytes.startsWith(0x52, 0x49, 0x46, 0x46) &&
            bytes.copyOfRange(8, 12).contentEquals(byteArrayOf(0x57, 0x45, 0x42, 0x50))
    }

    companion object {
        fun fromMimeType(value: String?): PlanImageType? {
            val type = value?.substringBefore(';')?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.mimeType == type }
        }

        /** The format whose signature [bytes] carry, or null. */
        fun sniff(bytes: ByteArray): PlanImageType? = entries.firstOrNull { it.matches(bytes) }

        private fun ByteArray.startsWith(vararg prefix: Int) =
            size >= prefix.size && prefix.indices.all { this[it] == prefix[it].toByte() }
    }
}

/**
 * Pixel limits for plan backgrounds, read from the file header before anything is decoded: a small
 * file can declare a huge bitmap. Checked before saving and again before decoding a saved copy.
 */
object PlanImageLimits {
    const val MAX_SIDE_PX = 8192
    const val MAX_PIXELS = 40_000_000L

    fun ok(width: Int, height: Int): Boolean =
        width in 1..MAX_SIDE_PX && height in 1..MAX_SIDE_PX && width.toLong() * height <= MAX_PIXELS

    /** True when [bytes] are a [type] image whose header declares a size within the limits. */
    fun accepts(type: PlanImageType, bytes: ByteArray): Boolean =
        type.matches(bytes) && dimensions(type, bytes)?.let { (w, h) -> ok(w, h) } == true

    /** Width and height declared in the header; null when it can't be read. */
    fun dimensions(type: PlanImageType, b: ByteArray): Pair<Int, Int>? = when (type) {
        PlanImageType.PNG -> if (b.size >= 24 && String(b, 12, 4, Charsets.ISO_8859_1) == "IHDR") be32(b, 16) to be32(b, 20) else null
        PlanImageType.JPEG -> jpeg(b)
        PlanImageType.WEBP -> webp(b)
    }?.takeIf { (w, h) -> w > 0 && h > 0 }

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun be16(b: ByteArray, i: Int) = (u8(b, i) shl 8) or u8(b, i + 1)
    private fun be32(b: ByteArray, i: Int) = (u8(b, i) shl 24) or (u8(b, i + 1) shl 16) or (u8(b, i + 2) shl 8) or u8(b, i + 3)
    private fun le16(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun le24(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8) or (u8(b, i + 2) shl 16)

    /** Walks the JPEG markers to the first start-of-frame (SOF0–SOF15 except DHT, JPG, DAC). */
    private fun jpeg(b: ByteArray): Pair<Int, Int>? {
        var i = 2
        while (i + 9 < b.size) {
            if (u8(b, i) != 0xFF) return null
            val marker = u8(b, i + 1)
            when {
                marker == 0xFF -> { i++; continue }
                marker == 0x01 || marker in 0xD0..0xD9 -> { i += 2; continue }
                marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC -> return be16(b, i + 7) to be16(b, i + 5)
            }
            val length = be16(b, i + 2)
            if (length < 2) return null
            i += 2 + length
        }
        return null
    }

    private fun webp(b: ByteArray): Pair<Int, Int>? {
        if (b.size < 30) return null
        return when (String(b, 12, 4, Charsets.ISO_8859_1)) {
            "VP8 " -> if (u8(b, 23) == 0x9D && u8(b, 24) == 0x01 && u8(b, 25) == 0x2A) (le16(b, 26) and 0x3FFF) to (le16(b, 28) and 0x3FFF) else null
            "VP8L" -> if (u8(b, 20) == 0x2F) {
                val b1 = u8(b, 22); val b2 = u8(b, 23); val b3 = u8(b, 24)
                (1 + (((b1 and 0x3F) shl 8) or u8(b, 21))) to (1 + (((b3 and 0x0F) shl 10) or (b2 shl 2) or ((b1 and 0xC0) shr 6)))
            } else null
            "VP8X" -> (1 + le24(b, 24)) to (1 + le24(b, 27))
            else -> null
        }
    }
}

/**
 * AES-GCM for plan image files (RFC §8.1: the offline inventory stays encrypted). Each file gets a
 * fresh nonce from the cipher, and [aad] (site id and file name) is authenticated, so a file moved
 * to another name or site doesn't decrypt. Format: version, nonce length, nonce, ciphertext + tag.
 * The app passes a non-exportable Android Keystore key; tests pass a software key.
 */
class AesGcmPlanImageCipher(private val key: () -> SecretKey) {

    fun encrypt(plain: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val nonce = cipher.iv
        check(nonce != null && nonce.size == NONCE_BYTES) { "Unexpected GCM nonce" }
        cipher.updateAAD(aad)
        return byteArrayOf(VERSION, NONCE_BYTES.toByte()) + nonce + cipher.doFinal(plain)
    }

    /** The plain bytes, or null when the file is not ours, was changed, or the key is gone. */
    fun decrypt(sealed: ByteArray, aad: ByteArray): ByteArray? {
        if (sealed.size < 2 + NONCE_BYTES + TAG_BITS / 8 || sealed[0] != VERSION || sealed[1].toInt() != NONCE_BYTES) return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed, 2, NONCE_BYTES))
            cipher.updateAAD(aad)
            cipher.doFinal(sealed, 2 + NONCE_BYTES, sealed.size - 2 - NONCE_BYTES)
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalStateException) {
            null // e.g. the Keystore key was removed
        }
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
        private const val VERSION: Byte = 1

        /** Size of [encrypt]'s output for [plainBytes]: header (2), nonce, ciphertext and tag. */
        fun sealedSize(plainBytes: Long): Long = 2L + NONCE_BYTES + plainBytes + TAG_BITS / 8
    }
}

/**
 * Where downloaded plan backgrounds are kept (RFC §8.1). In the app this is the local store's
 * images folder, which is excluded from backups and deleted with its site and on sign-out.
 */
interface PlanImageFiles {
    /** Saves a new, encrypted file for [floorPlanId] of [siteId] and returns its path. Never overwrites. */
    suspend fun save(siteId: Long, floorPlanId: Long, type: PlanImageType, bytes: ByteArray): String

    /** The decrypted image of a saved file, in memory only; null if unreadable or over the limits. */
    suspend fun read(siteId: Long, path: String): ByteArray?

    /** Deletes files written by [save] that will not be used (e.g. after a failed download). */
    suspend fun delete(paths: Collection<String>)

    /**
     * Deletes every file in the folder that is not in [referenced] (images of a copy that was never
     * saved, half-written `.part` files). Call it only while no download is writing.
     */
    suspend fun reconcile(referenced: Set<String>)

    /** Bytes [save] writes for an image of [plainBytes] (the encrypted file is larger). */
    fun storedSize(plainBytes: Long): Long = plainBytes
}

/** [PlanImageFiles] in [dir], encrypted with [cipher]. Each download gets new file names. */
class DirectoryPlanImages(private val dir: File, private val cipher: AesGcmPlanImageCipher) : PlanImageFiles {

    private fun aad(siteId: Long, name: String) = "field-companion/plan-image/v1|$siteId|$name".toByteArray(Charsets.UTF_8)

    /** Version byte, nonce length byte, nonce, ciphertext (same length as the image) and GCM tag. */
    override fun storedSize(plainBytes: Long): Long = AesGcmPlanImageCipher.sealedSize(plainBytes)

    override suspend fun save(siteId: Long, floorPlanId: Long, type: PlanImageType, bytes: ByteArray): String = withContext(Dispatchers.IO) {
        require(PlanImageLimits.accepts(type, bytes)) { "Not a usable plan image" }
        check(dir.isDirectory || dir.mkdirs()) { "Could not create the plan image folder" }
        val name = "plan-$siteId-$floorPlanId-${UUID.randomUUID()}.${type.extension}.enc"
        val temp = File(dir, "$name$PART")
        val target = File(dir, name)
        try {
            temp.writeBytes(cipher.encrypt(bytes, aad(siteId, name)))
            check(temp.renameTo(target)) { "Could not save the plan image" }
        } finally {
            temp.delete()
        }
        target.path
    }

    override suspend fun read(siteId: Long, path: String): ByteArray? = withContext(Dispatchers.IO) {
        val file = inside(path) ?: return@withContext null
        if (!file.isFile || file.length() > MAX_FILE_BYTES) return@withContext null
        val plain = cipher.decrypt(file.readBytes(), aad(siteId, file.name)) ?: return@withContext null
        val type = PlanImageType.sniff(plain) ?: return@withContext null
        plain.takeIf { PlanImageLimits.accepts(type, it) } // again: a copy saved before the limits existed
    }

    override suspend fun delete(paths: Collection<String>) = withContext(Dispatchers.IO) {
        paths.mapNotNull(::inside).forEach { it.delete() }
    }

    override suspend fun reconcile(referenced: Set<String>) = withContext(Dispatchers.IO) {
        val keep = referenced.mapNotNull(::inside).map { it.path }.toSet()
        dir.listFiles().orEmpty().filter { it.isFile && it.canonicalFile.path !in keep }.forEach { it.delete() }
    }

    /** [path] as a file directly in [dir], or null for anything elsewhere. */
    private fun inside(path: String): File? {
        val file = File(path).canonicalFile
        return file.takeIf { it.parentFile == dir.canonicalFile }
    }

    private companion object {
        const val PART = ".part"
        /** Encrypted size of the largest image the download accepts, with room for the header. */
        const val MAX_FILE_BYTES = 11L * 1024 * 1024
    }
}
