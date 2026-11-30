package br.com.fieldcompanion.store

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.fieldcompanion.data.local.AesGcmPlanImageCipher
import br.com.fieldcompanion.data.local.DirectoryPlanImages
import br.com.fieldcompanion.data.local.PlanImageRevocation
import br.com.fieldcompanion.data.local.PlanImageType
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Plan images under a real Android Keystore key: encrypted on disk, unreadable once the key is gone. */
@RunWith(AndroidJUnit4::class)
class PlanImageKeyTest {

    private fun png(w: Int, h: Int): ByteArray {
        fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
        return byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + be32(13) + "IHDR".toByteArray() +
            be32(w) + be32(h) + byteArrayOf(8, 6, 0, 0, 0) + ByteArray(4)
    }

    @Test fun aResetOfTheOfflineCopyRevokesTheImageKeyAndFiles() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tag = UUID.randomUUID().toString()
        val key = PlanImageKey("test_plan_images_reset_$tag")
        val dir = File(context.filesDir, "test-images-$tag")
        val marker = File(context.noBackupFilesDir, "test-$tag.revoke")
        fun store() = RoomLocalStore(
            context, "test-$tag.db", "test_key_$tag", "test-$tag.key", dir,
            PlanImageRevocation(marker, key::delete, { check(dir.deleteRecursively()) }),
        )
        try {
            val first = store()
            first.workList() // opens the database
            val files = DirectoryPlanImages(dir, AesGcmPlanImageCipher(key::getOrCreate))
            val path = files.save(1, 50, PlanImageType.PNG, png(64, 64))
            val sealed = File(path).readBytes() // as if a copy of the file survived somewhere
            first.close()
            java.io.RandomAccessFile(context.getDatabasePath("test-$tag.db"), "rw").use { it.setLength(512) } // corrupt
            val reopened = store()
            assertTrue(reopened.workList().isEmpty())
            assertTrue(reopened.offlineResetPending.value)
            assertFalse(File(path).exists())
            assertFalse(marker.exists())
            dir.mkdirs(); File(path).writeBytes(sealed) // the old file put back: its key is gone
            assertNull(DirectoryPlanImages(dir, AesGcmPlanImageCipher(key::getOrCreate)).read(1, path))
            reopened.clearAll()
        } finally {
            key.delete()
            dir.deleteRecursively()
            marker.delete()
        }
    }

    @Test fun keystoreEncryptedImagesRoundTripAndDieWithTheKey() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tag = UUID.randomUUID().toString()
        val key = PlanImageKey("test_plan_images_$tag")
        val dir = File(context.cacheDir, "plan-images-$tag")
        try {
            val files = DirectoryPlanImages(dir, AesGcmPlanImageCipher(key::getOrCreate))
            val image = png(640, 480)
            val path = files.save(1, 50, PlanImageType.PNG, image)
            assertFalse(PlanImageType.PNG.matches(File(path).readBytes()))
            assertArrayEquals(image, files.read(1, path))
            assertNull(files.read(2, path))
            key.delete()
            assertNull(DirectoryPlanImages(dir, AesGcmPlanImageCipher(key::getOrCreate)).read(1, path))
        } finally {
            key.delete()
            dir.deleteRecursively()
        }
    }
}
