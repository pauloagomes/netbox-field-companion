package br.com.fieldcompanion.ui.photos

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.PhotoAttachmentText
import br.com.fieldcompanion.data.model.PhotoInventory
import br.com.fieldcompanion.data.model.PhotoObject
import br.com.fieldcompanion.data.model.PhotoStampField
import br.com.fieldcompanion.data.model.PhotoStampLabels
import br.com.fieldcompanion.data.model.PhotoTarget
import br.com.fieldcompanion.data.model.PhotoUpload
import br.com.fieldcompanion.data.model.PhotoUploadRef
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PhotoPreviewLanguageTest {
    @Test fun aNewLanguageRestampsThePreviewAndPreservesTheUploadReferenceAndChoice() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val delivered = AtomicReference<Pair<PhotoUploadRef, PhotoAttachmentText>>()
        val repository = object : FieldRepository by FakeFieldRepository(appScope = scope, seedSampleData = false) {
            override suspend fun uploadPhoto(
                target: PhotoTarget,
                jpeg: ByteArray,
                text: PhotoAttachmentText,
                reference: PhotoUploadRef,
                confirmBeforeSending: Boolean,
            ): PhotoUpload {
                delivered.set(reference to text)
                return PhotoUpload.SENT
            }
        }
        val saved = SavedStateHandle()
        val model = PhotosViewModel(saved)
        val target = PhotoTarget(PhotoObject.DEVICE, 11)
        val options = PhotoStampPreferences.Options(true, setOf(PhotoStampField.OBJECT, PhotoStampField.LOCATION))
        val inventory = PhotoInventory(name = "Switch test", location = "Room test")
        val english = PhotoStampLabels(locale = Locale.US)
        val portuguese = english.copy(
            location = "Localização", defaultAttachmentName = "Foto de campo", locale = Locale.forLanguageTag("pt-BR"),
        )

        try {
            assertTrue(model.begin(repository, target, options, inventory))
            val file = requireNotNull(model.cameraFile(context))
            val reference = requireNotNull(saved.get<String>("photo.capture.reference"))
            val bitmap = Bitmap.createBitmap(480, 320, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.GREEN)
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            } finally {
                bitmap.recycle()
            }
            model.captured(true, context, repository, options, inventory, english)
            awaitMain { model.state.value.preview?.labels == english }
            val original = requireNotNull(model.state.value.preview)
            assertTrue(requireNotNull(original.photo.stamped).text.description.contains("Location Room test"))
            model.setStamp(false)

            model.updateStampLabels(portuguese)
            awaitMain { model.state.value.preview?.labels == portuguese }
            val updated = requireNotNull(model.state.value.preview)
            assertFalse(updated.stampEnabled)
            assertTrue(original.photo.clean.jpeg.contentEquals(updated.photo.clean.jpeg))
            assertEquals("Foto de campo", updated.selected.text.name)
            val translated = requireNotNull(updated.photo.stamped)
            assertFalse(requireNotNull(original.photo.stamped).jpeg.contentEquals(translated.jpeg))
            assertTrue(translated.text.description.contains("Switch test"))
            assertTrue(translated.text.description.contains("Localização Room test"))

            model.setStamp(true)
            model.sendPreview()
            awaitMain { delivered.get() != null }
            assertEquals(reference, delivered.get().first.value)
            assertEquals(translated.text, delivered.get().second)
        } finally {
            model.cancel()
            scope.cancel()
        }
    }

    @Test fun aFailedRestampBlocksSendingUntilRetrySucceeds() = withFailedRestamp { model, delivered, fail ->
        fail.set(false)
        model.retryStamp()
        awaitMain { model.state.value.preview?.stampFailed == false }
        assertTrue(requireNotNull(model.state.value.preview).canSend)
        model.sendPreview()
        awaitMain { delivered.get() != null }
        assertTrue(delivered.get().description.contains("Localização Room test"))
    }

    @Test fun aFailedRestampAllowsAnExplicitChoiceToSendTheCleanPhoto() = withFailedRestamp { model, delivered, _ ->
        model.setStamp(false)
        assertTrue(requireNotNull(model.state.value.preview).canSend)
        model.sendPreview()
        awaitMain { delivered.get() != null }
        assertEquals("", delivered.get().description)
    }

    private fun withFailedRestamp(
        afterFailure: (PhotosViewModel, AtomicReference<PhotoAttachmentText>, AtomicBoolean) -> Unit,
    ) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val delivered = AtomicReference<PhotoAttachmentText>()
        val fail = AtomicBoolean(true)
        val repository = object : FieldRepository by FakeFieldRepository(appScope = scope, seedSampleData = false) {
            override suspend fun uploadPhoto(
                target: PhotoTarget,
                jpeg: ByteArray,
                text: PhotoAttachmentText,
                reference: PhotoUploadRef,
                confirmBeforeSending: Boolean,
            ): PhotoUpload {
                delivered.set(text)
                return PhotoUpload.SENT
            }
        }
        val model = PhotosViewModel(SavedStateHandle()) { clean, stamp ->
            if (fail.get()) null else clean.withStamp(stamp)
        }
        val target = PhotoTarget(PhotoObject.DEVICE, 11)
        val options = PhotoStampPreferences.Options(true, setOf(PhotoStampField.LOCATION))
        val english = PhotoStampLabels(locale = Locale.US)
        val portuguese = english.copy(location = "Localização", locale = Locale.forLanguageTag("pt-BR"))

        try {
            assertTrue(model.begin(repository, target, options, PhotoInventory(location = "Room test")))
            val bitmap = Bitmap.createBitmap(480, 320, Bitmap.Config.ARGB_8888)
            val jpeg = try {
                ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }.toByteArray()
            } finally {
                bitmap.recycle()
            }
            model.prepare(english, jpeg::inputStream)
            awaitMain { model.state.value.preview?.labels == english }

            model.updateStampLabels(portuguese)
            awaitMain { model.state.value.preview?.labels == portuguese }
            val preview = requireNotNull(model.state.value.preview)
            assertTrue(preview.stampEnabled)
            assertTrue(preview.stampFailed)
            assertTrue(preview.canStamp)
            assertFalse(preview.canSend)

            model.sendPreview()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(preview, model.state.value.preview)
            assertNull(delivered.get())
            afterFailure(model, delivered, fail)
        } finally {
            model.cancel()
            scope.cancel()
        }
    }

    private fun awaitMain(done: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!done()) {
            check(System.nanoTime() < deadline) { "Photo preview did not reach the expected state." }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }
}
