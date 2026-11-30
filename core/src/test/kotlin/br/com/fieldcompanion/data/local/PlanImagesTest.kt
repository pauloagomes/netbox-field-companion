package br.com.fieldcompanion.data.local

import java.io.File
import javax.crypto.KeyGenerator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlanImagesTest {
    @get:Rule val temp = TemporaryFolder()

    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesGcmPlanImageCipher { key }

    private fun images(dir: File = File(temp.root, "plans")) = DirectoryPlanImages(dir, cipher)

    @Test fun typesComeFromTheHeaderAndMustMatchTheBytes() {
        assertEquals(PlanImageType.PNG, PlanImageType.fromMimeType("image/png"))
        assertEquals(PlanImageType.JPEG, PlanImageType.fromMimeType("Image/JPEG; charset=binary"))
        assertNull(PlanImageType.fromMimeType("image/svg+xml"))
        assertNull(PlanImageType.fromMimeType(null))
        assertTrue(PlanImageType.PNG.matches(TestImages.png(10, 10)))
        assertTrue(PlanImageType.JPEG.matches(TestImages.jpeg(10, 10)))
        assertTrue(PlanImageType.WEBP.matches(TestImages.webpX(10, 10)))
        assertFalse(PlanImageType.PNG.matches("<html>".toByteArray()))
    }

    @Test fun dimensionsAreReadFromEachHeaderAndBounded() {
        assertEquals(800 to 600, PlanImageLimits.dimensions(PlanImageType.PNG, TestImages.png(800, 600)))
        assertEquals(1024 to 768, PlanImageLimits.dimensions(PlanImageType.JPEG, TestImages.jpeg(1024, 768)))
        assertEquals(4000 to 3000, PlanImageLimits.dimensions(PlanImageType.WEBP, TestImages.webpX(4000, 3000)))
        assertTrue(PlanImageLimits.accepts(PlanImageType.PNG, TestImages.png(8192, 4000)))
        assertFalse(PlanImageLimits.accepts(PlanImageType.PNG, TestImages.png(10_000, 10_000))) // 10000×10000
        assertFalse(PlanImageLimits.accepts(PlanImageType.PNG, TestImages.png(8192, 8192)))     // 67 MP
        assertFalse(PlanImageLimits.accepts(PlanImageType.JPEG, TestImages.jpeg(10_000, 100)))
        assertFalse(PlanImageLimits.accepts(PlanImageType.PNG, TestImages.png(-1, 10)))
        assertFalse(PlanImageLimits.accepts(PlanImageType.JPEG, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
    }

    @Test fun filesAreEncryptedAndBoundToSiteAndName() = runTest {
        val dir = File(temp.root, "plans")
        val png = TestImages.png(100, 50)
        val path = images(dir).save(siteId = 1, floorPlanId = 50, type = PlanImageType.PNG, bytes = png)
        val onDisk = File(path).readBytes()
        assertFalse(PlanImageType.PNG.matches(onDisk))                       // no PNG signature in clear
        assertFalse(String(onDisk, Charsets.ISO_8859_1).contains("IHDR"))
        assertArrayEquals(png, images(dir).read(1, path))                    // decrypted in memory only
        assertNull(images(dir).read(2, path))                                // other site: AAD differs
        val renamed = File(dir, "plan-1-50-other.png.enc").also { File(path).copyTo(it) }
        assertNull(images(dir).read(1, renamed.path))                        // other name: AAD differs
        val tampered = File(dir, File(path).name + ".x")
        assertNull(images(dir).read(1, tampered.path))
        onDisk[onDisk.size - 1] = (onDisk[onDisk.size - 1] + 1).toByte()
        File(path).writeBytes(onDisk)
        assertNull(images(dir).read(1, path))                                // tag check
        val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val fresh = images(dir).save(1, 50, PlanImageType.PNG, png)
        assertNull(DirectoryPlanImages(dir, AesGcmPlanImageCipher { otherKey }).read(1, fresh)) // key gone
    }

    @Test fun oversizedImagesAreRefusedOnSaveAndOnReadOfASavedCopy() = runTest {
        val dir = File(temp.root, "plans").apply { mkdirs() }
        assertTrue(runCatching { images(dir).save(1, 50, PlanImageType.PNG, TestImages.png(10_000, 10_000)) }.isFailure)
        assertTrue(dir.listFiles()!!.isEmpty())
        // A file saved before the limits existed (encrypted the same way) is not decoded.
        val name = "plan-1-50-old.png.enc"
        val sealed = cipher.encrypt(TestImages.png(10_000, 10_000), "field-companion/plan-image/v1|1|$name".toByteArray())
        File(dir, name).writeBytes(sealed)
        assertNull(images(dir).read(1, File(dir, name).path))
    }

    @Test fun newFilesNeverOverwriteAndReconcileRemovesOrphans() = runTest {
        val dir = File(temp.root, "plans")
        val files = images(dir)
        val kept = files.save(1, 50, PlanImageType.PNG, TestImages.png(10, 10))
        val orphan = files.save(1, 51, PlanImageType.PNG, TestImages.png(10, 10))
        assertNotEquals(kept, orphan)
        val part = File(dir, "plan-1-52-x.png.enc.part").apply { writeBytes(byteArrayOf(1)) } // killed mid-write
        val outside = temp.newFile("keep.png")
        files.reconcile(setOf(kept, outside.path))
        assertTrue(File(kept).exists())
        assertFalse(File(orphan).exists())
        assertFalse(part.exists())
        assertTrue(outside.exists())
        files.delete(listOf(kept, outside.path, "$dir/../keep.png"))
        assertFalse(File(kept).exists())
        assertTrue(outside.exists())
    }
}

/** Minimal image headers with a chosen size (fictitious content, enough for header parsing). */
object TestImages {
    private fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    fun png(w: Int, h: Int): ByteArray =
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + be32(13) + "IHDR".toByteArray() +
            be32(w) + be32(h) + byteArrayOf(8, 6, 0, 0, 0) + ByteArray(4)

    fun jpeg(w: Int, h: Int): ByteArray = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(),
        0xFF.toByte(), 0xE0.toByte(), 0, 16, 0x4A, 0x46, 0x49, 0x46, 0, 1, 1, 0, 0, 1, 0, 1, 0, 0,
        0xFF.toByte(), 0xC0.toByte(), 0, 11, 8, (h shr 8).toByte(), h.toByte(), (w shr 8).toByte(), w.toByte(), 1, 1, 0x11, 0,
        0xFF.toByte(), 0xD9.toByte(),
    )

    fun webpX(w: Int, h: Int): ByteArray {
        val b = ByteArray(30)
        "RIFF".toByteArray().copyInto(b, 0); "WEBP".toByteArray().copyInto(b, 8); "VP8X".toByteArray().copyInto(b, 12)
        fun le24(v: Int, at: Int) { b[at] = v.toByte(); b[at + 1] = (v shr 8).toByte(); b[at + 2] = (v shr 16).toByte() }
        le24(w - 1, 24); le24(h - 1, 27)
        return b
    }
}
