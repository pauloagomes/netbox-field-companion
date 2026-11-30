package br.com.fieldcompanion.ui.photos

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.PhotoInventory
import br.com.fieldcompanion.data.model.PhotoObject
import br.com.fieldcompanion.data.model.PhotoStampField
import br.com.fieldcompanion.data.model.PhotoTarget
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoCaptureRestoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val options = PhotoStampPreferences.Options(enabled = false, fields = emptySet())

    @After fun stop() = scope.cancel()

    private fun captureFile(): File {
        val file = File.createTempFile("photo-", ".jpg", photoCaptureDirectory(context).apply { mkdirs() })
        val bitmap = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        try {
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        } finally {
            bitmap.recycle()
        }
        return file
    }

    private fun savedCapture(fileName: String) = SavedStateHandle(mapOf(
        "photo.capture.type" to "RACK", "photo.capture.id" to 11L, "photo.capture.file" to fileName,
    ))

    @Test fun aCaptureFromAKilledProcessIsResumedFromTheSavedState() = runBlocking {
        val file = captureFile()
        val saved = savedCapture(file.name)
        val repository = FakeFieldRepository(appScope = scope, seedSampleData = false)
        val model = withContext(Dispatchers.Main) { PhotosViewModel(saved) }
        withContext(Dispatchers.Main) { model.captured(true, context, repository, options, null) }
        val state = withTimeout(10_000) { model.state.first { it.preview != null || it.message != null } }
        assertTrue(requireNotNull(state.preview).stampIncomplete)
        assertFalse(file.exists())
        assertNull(saved.get<String>("photo.capture.file"))
    }

    @Test fun aRestoredCaptureUsesTheSavedInventoryBeforeTheDetailLoads() = runBlocking {
        val saved = SavedStateHandle()
        val repository = FakeFieldRepository(appScope = scope, seedSampleData = false)
        val stampOptions = PhotoStampPreferences.Options(true, setOf(PhotoStampField.OBJECT, PhotoStampField.LOCATION))
        val file = withContext(Dispatchers.Main) {
            val original = PhotosViewModel(saved)
            assertTrue(original.begin(repository, PhotoTarget(PhotoObject.RACK, 11), stampOptions,
                PhotoInventory(
                    name = "Rack teste", location = "Sala teste", site = "Site teste", assetTag = "Patrimônio teste",
                    serial = "Série teste", tenant = "Tenant teste",
                ),
            ))
            requireNotNull(original.cameraFile(context)).also {
                val inventory = requireNotNull(saved.get<Bundle>("photo.capture.inventory"))
                assertTrue(inventory.keySet() == setOf("name", "location"))
            }
        }
        try {
            val jpeg = captureFile()
            try {
                jpeg.copyTo(file, overwrite = true)
            } finally {
                jpeg.delete()
            }
            val model = withContext(Dispatchers.Main) {
                val restored = PhotosViewModel(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
                restored.captured(true, context, repository, stampOptions, inventory = null)
                restored
            }
            val state = withTimeout(10_000) { model.state.first { it.preview != null || it.message != null } }
            val preview = requireNotNull(state.preview)
            assertFalse(preview.stampIncomplete)
            assertTrue(preview.selected.text.description.orEmpty().contains("Rack teste"))
            assertTrue(preview.selected.text.description.orEmpty().contains("Sala teste"))
        } finally {
            file.delete()
        }
    }

    @Test fun aCancelledResumedCaptureDeletesItsFile() = runBlocking {
        val file = captureFile()
        val saved = savedCapture(file.name)
        val repository = FakeFieldRepository(appScope = scope, seedSampleData = false)
        val model = withContext(Dispatchers.Main) { PhotosViewModel(saved) }
        withContext(Dispatchers.Main) { model.captured(false, context, repository, options, null) }
        assertFalse(file.exists())
        assertFalse(model.state.value.busy)
        assertNull(saved.get<Long>("photo.capture.id"))
    }

    @Test fun aFileNameOutsideTheCaptureFolderIsIgnored() = runBlocking {
        val outside = File(context.cacheDir, "keep-me.jpg").apply { writeText("x") }
        try {
            val saved = savedCapture("../keep-me.jpg")
            val repository = FakeFieldRepository(appScope = scope, seedSampleData = false)
            val model = withContext(Dispatchers.Main) { PhotosViewModel(saved) }
            withContext(Dispatchers.Main) { model.captured(false, context, repository, options, null) }
            assertTrue(outside.exists())
            assertFalse(model.state.value.busy)
            assertNull(saved.get<String>("photo.capture.file"))
        } finally {
            outside.delete()
        }
    }

    @Test fun sessionCleanupClearsCaptureKeysAcrossRetainedScreens() = runBlocking {
        val first = savedCapture("photo-1.jpg")
        val second = savedCapture("photo-2.jpg").apply { set("other.setting", true) }
        withContext(Dispatchers.Main) {
            PhotosViewModel(first)
            PhotosViewModel(second)
            PhotosViewModel.clearSessionCaptureState()
        }
        assertTrue(first.keys().isEmpty())
        assertTrue(second.keys() == setOf("other.setting"))
    }

    @Test fun startupCleanupKeepsARecentCaptureOnly() {
        val now = System.currentTimeMillis()
        val recent = captureFile().apply { setLastModified(now - 10 * 60 * 1000L) }
        val old = captureFile().apply { setLastModified(now - PHOTO_CAPTURE_MAX_AGE_MILLIS - 60_000L) }
        try {
            cleanOldPhotoCaptures(context, now)
            assertTrue(recent.exists())
            assertFalse(old.exists())
        } finally {
            recent.delete()
            old.delete()
        }
    }
}
