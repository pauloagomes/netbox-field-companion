package br.com.fieldcompanion.ui.photos

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.printToString
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoActivityOverlayTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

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
        val activity = compose.activity
        val names = labels.map(activity::getString)
        var backed = false
        compose.activityRule.scenario.onActivity { it.enableEdgeToEdge() }
        compose.setContent {
            FieldTheme {
                ActivityOverlayLayout {
                    PresentActivityOverlay { content { backed = true } }
                }
            }
        }

        try {
            val counts = names.associateWith { name -> compose.onAllNodes(hasText(name)).fetchSemanticsNodes().size }
            val unmatched = counts.filterValues { it != 1 }
            assertTrue("Expected one node per label. Missing or ambiguous labels (match counts): $unmatched", unmatched.isEmpty())
            compose.onAllNodes(isDialog()).assertCountEquals(0)
            val controls = names.associateWith { name ->
                compose.onNode(hasText(name)).assertIsDisplayed().fetchSemanticsNode().boundsInWindow
            }

            compose.runOnIdle {
                val decor = activity.window.decorView
                val insets = requireNotNull(ViewCompat.getRootWindowInsets(decor))
                    .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                val left = insets.left
                val top = insets.top
                val right = decor.width - insets.right
                val bottom = decor.height - insets.bottom
                controls.forEach { (name, bounds) ->
                    assertTrue(
                        "$name bounds $bounds overlap system bars or cutout. Visible window: ($left, $top) to ($right, $bottom)",
                        bounds.left >= left && bounds.top >= top && bounds.right <= right && bounds.bottom <= bottom,
                    )
                }
                activity.onBackPressedDispatcher.onBackPressed()
                assertTrue("Back closes the photo overlay", backed)
            }
        } catch (failure: AssertionError) {
            val hierarchy = runCatching { compose.onAllNodes(isRoot(), useUnmergedTree = true).printToString() }
                .getOrElse { "Unavailable: ${it.message}" }
            throw AssertionError("Expected photo controls: $names\n${failure.message}\nCompose hierarchy:\n$hierarchy", failure)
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
