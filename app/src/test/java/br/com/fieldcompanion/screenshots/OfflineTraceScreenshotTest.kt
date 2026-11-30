package br.com.fieldcompanion.screenshots

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ApplicationProvider
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.ui.LocalRepository
import br.com.fieldcompanion.ui.screens.TraceScreen
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #2: offline, the trace screen asks the repository, which follows the downloaded copy (the
 * sample's HQ is saved as a full copy) and says "needs NetBox" only for a site that isn't saved.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class OfflineTraceScreenshotTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val res get() = ApplicationProvider.getApplicationContext<Application>().resources

    @Before fun setUp() = fixEnvironment()

    /** The sample inventory, offline (HQ and Downtown Branch are saved; Warehouse is not). */
    private fun offlineSample() = FakeFieldRepository(connection = MutableStateFlow(false))

    @Test fun anOfflineTraceComesFromTheDownloadedCopy() = ScreenVariant.entries.forEach { variant ->
        val repository = offlineSample()
        showScreen(variant, {
            CompositionLocalProvider(LocalRepository provides repository) {
                TraceScreen(ROUTER_GI00, PortKind.INTERFACE, onOpenDevice = {})
            }
        }) {
            compose.waitUntil(10_000) { compose.onAllNodes(hasText("SW-CORE-01", substring = true)).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, compose.onAllNodes(hasText(res.getString(R.string.trace_needs_netbox))).fetchSemanticsNodes().size)
            compose.waitForIdle()
            captureScreen("trace-offline", variant)
        }
    }

    @Test fun aSiteThatIsNotDownloadedStillNeedsNetBox() {
        val repository = offlineSample()
        showScreen(ScreenVariant.PHONE, {
            CompositionLocalProvider(LocalRepository provides repository) {
                TraceScreen(WAREHOUSE_SWITCH_PORT, PortKind.INTERFACE, onOpenDevice = {})
            }
        }) {
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(res.getString(R.string.trace_needs_netbox))).fetchSemanticsNodes().isNotEmpty() }
        }
    }

    private companion object {
        /** Router 100 Gi0/0 in the sample (FakeData.portId(R100, 0)), traced through PP-A-03. */
        const val ROUTER_GI00 = 100_001L

        /** SW-WH-01 Gi0/1 (FakeData.portId(SWW1, 0)): the Warehouse site is not downloaded. */
        const val WAREHOUSE_SWITCH_PORT = 118_001L
    }
}
