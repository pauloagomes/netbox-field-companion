package br.com.fieldcompanion.ui.photos

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.PhotoAttachment
import br.com.fieldcompanion.ui.components.ActivityOverlayLayout
import br.com.fieldcompanion.ui.components.PresentActivityOverlay
import br.com.fieldcompanion.ui.theme.FieldTheme
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoActivityOverlayTest {
    @Test fun previewControlsFitTheActivityAndBackCancels() {
        val image = PhotoVariant(testJpeg())
        assertActivityOverlay(R.string.photo_stamp_this_photo, R.string.photo_cancel, R.string.photo_send) { onBack ->
            PhotoSendPreview(
                preview = PhotosViewModel.Preview(
                    PreparedPhoto(clean = image, stamped = image),
                    stampEnabled = true,
                    stampIncomplete = true,
                    technicianUnavailable = true,
                ),
                online = true,
                onStamp = {},
                onSend = {},
                onCancel = onBack,
            )
        }
    }

    @Test fun viewerCloseFitsTheActivityAndBackCloses() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val jpeg = testJpeg()
        val repository = object : FieldRepository by FakeFieldRepository(appScope = scope, seedSampleData = false) {
            override suspend fun photoImage(photo: PhotoAttachment): ByteArray = jpeg
        }
        try {
            assertActivityOverlay(R.string.photo_close) { onBack ->
                FullScreenPhoto(repository, PhotoAttachment(1, "Sample photo", "/media/test.jpg"), onClose = onBack)
            }
        } finally {
            scope.cancel()
        }
    }

    private fun assertActivityOverlay(vararg labels: Int, content: @Composable (() -> Unit) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val names = labels.map(instrumentation.targetContext::getString)
        var backed = false
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.enableEdgeToEdge()
                activity.setContent {
                    FieldTheme {
                        ActivityOverlayLayout {
                            PresentActivityOverlay { content { backed = true } }
                        }
                    }
                }
            }

            var controls = emptyList<Rect>()
            val deadline = SystemClock.uptimeMillis() + 5_000
            do {
                instrumentation.waitForIdleSync()
                val root = instrumentation.uiAutomation.rootInActiveWindow
                controls = names.mapNotNull { name ->
                    root?.findAccessibilityNodeInfosByText(name)?.firstOrNull()?.let { node ->
                        Rect().also(node::getBoundsInScreen)
                    }
                }
                if (controls.size != names.size) SystemClock.sleep(50)
            } while (controls.size != names.size && SystemClock.uptimeMillis() < deadline)

            scenario.onActivity { activity ->
                assertTrue("The Activity shows all photo controls", controls.size == names.size)
                val decor = activity.window.decorView
                val location = IntArray(2).also(decor::getLocationOnScreen)
                val nav = requireNotNull(ViewCompat.getRootWindowInsets(decor))
                    .getInsets(WindowInsetsCompat.Type.navigationBars())
                val top = location[1]
                val bottom = top + decor.height - nav.bottom
                assertTrue("The photo controls are above the navigation bar", controls.all { it.top >= top && it.bottom <= bottom })
                activity.onBackPressedDispatcher.onBackPressed()
                assertTrue("Back closes the photo overlay", backed)
            }
        }
    }

    private fun testJpeg(): ByteArray {
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output))
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
