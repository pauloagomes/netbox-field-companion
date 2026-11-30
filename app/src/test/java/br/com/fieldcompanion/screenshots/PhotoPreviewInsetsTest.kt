package br.com.fieldcompanion.screenshots

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import br.com.fieldcompanion.R
import br.com.fieldcompanion.ui.components.ActivityOverlayLayout
import br.com.fieldcompanion.ui.components.PresentActivityOverlay
import br.com.fieldcompanion.ui.photos.FullScreenPhoto
import br.com.fieldcompanion.ui.photos.PhotoSendPreview
import br.com.fieldcompanion.ui.photos.PhotoVariant
import br.com.fieldcompanion.ui.photos.PhotosViewModel
import br.com.fieldcompanion.ui.photos.PreparedPhoto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Simulate system bars at the Activity decor, exactly where the app receives real insets. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PhotoPreviewInsetsTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val res get() = ApplicationProvider.getApplicationContext<Application>().resources

    @Before fun setUp() = fixEnvironment()

    @Test fun stampCancelAndSendStayAboveTheActivityNavigationBar() = ScreenVariant.entries.forEach { variant ->
        showScreen(variant, { StampedPreview() }, edgeToEdge = true) { scenario ->
            val send = res.getString(R.string.photo_send)
            // The preview decodes on the composition's thread in tests.
            compose.waitForIdle()
            compose.onNode(hasText(send) and isEnabled()).assertExists()
            compose.onAllNodes(isDialog()).assertCountEquals(0)
            val viewport = applySystemBars(scenario)
            assertInside(viewport, res.getString(R.string.photo_stamp_this_photo), res.getString(R.string.photo_cancel), send)
            captureScreen("photo-preview-nav-insets", variant)
        }
    }

    @Test fun viewerCloseStaysAboveTheActivityNavigationBar() = ScreenVariant.entries.forEach { variant ->
        val repository = ScreenshotRepository()
        showScreen(variant, { Viewer(repository) }, edgeToEdge = true) { scenario ->
            val close = res.getString(R.string.photo_close)
            compose.waitForIdle()
            compose.onNode(hasText(close)).assertExists()
            compose.onAllNodes(isDialog()).assertCountEquals(0)
            assertInside(applySystemBars(scenario), close)
        }
    }

    @Composable
    private fun Viewer(repository: ScreenshotRepository) = ActivityOverlayLayout {
        PresentActivityOverlay {
            FullScreenPhoto(repository, ScreenshotRepository.PHOTOS.first(), onClose = {})
        }
    }

    private fun applySystemBars(scenario: ActivityScenario<ComponentActivity>): IntRange {
        var viewport = IntRange.EMPTY
        scenario.onActivity { activity ->
            val decor = activity.window.decorView
            val density = decor.resources.displayMetrics.density
            val navigation = (48 * density).toInt()
            val status = (24 * density).toInt()
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, navigation))
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, status, 0, 0))
                .setVisible(WindowInsetsCompat.Type.navigationBars(), true)
                .setVisible(WindowInsetsCompat.Type.statusBars(), true)
                .build()
            ViewCompat.dispatchApplyWindowInsets(decor, insets)
            viewport = status..(decor.height - navigation)
        }
        ShadowLooper.idleMainLooper()
        compose.waitForIdle()
        return viewport
    }

    private fun assertInside(viewport: IntRange, vararg labels: String) {
        for (label in labels) {
            val bounds = compose.onAllNodes(hasText(label)).fetchSemanticsNodes().single().boundsInWindow
            assertTrue("$label ($bounds) overlaps the Activity system bars ($viewport)", bounds.top >= viewport.first && bounds.bottom <= viewport.last)
        }
    }

    @Test fun failedStampShowsTheWarningAndRetryWhileBlockingSend() {
        val photo = PreparedPhoto(PhotoVariant(samplePhotoJpeg(1)), stamped = null)
        val preview = PhotosViewModel.Preview(
            photo, stampEnabled = true, stampIncomplete = false, technicianUnavailable = false,
            stampFailed = true,
        )
        var retries = 0
        showScreen(ScreenVariant.PHONE, {
            ActivityOverlayLayout {
                PresentActivityOverlay {
                    PhotoSendPreview(
                        preview, online = true, onStamp = {}, onSend = {}, onCancel = {},
                        onRetryStamp = { retries++ },
                    )
                }
            }
        }) {
            compose.onNode(hasText(res.getString(R.string.photo_stamp_render_failed))).assertExists()
            compose.onNode(hasText(res.getString(R.string.photo_send))).assertIsNotEnabled()
            compose.onNode(hasText(res.getString(R.string.photo_stamp_retry))).assertIsEnabled().performScrollTo().performClick()
            compose.runOnIdle { assertEquals(1, retries) }
        }
    }
}
