package br.com.fieldcompanion.screenshots

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.ConnectionCheck
import br.com.fieldcompanion.data.ConnectionRetry
import br.com.fieldcompanion.ui.components.OfflineBanner
import br.com.fieldcompanion.ui.components.OfflineNote
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The offline banner and an offline note with "Try to reconnect": idle, checking and failed. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class OfflineRetryScreenshotTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val res get() = ApplicationProvider.getApplicationContext<Application>().resources

    @Before fun setUp() = fixEnvironment()

    @After fun tearDown() = scope.cancel()

    private fun show(variant: ScreenVariant, retry: ConnectionRetry, locale: String = "en", check: () -> Unit) = showScreen(variant, {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            OfflineBanner(retry)
            Column(Modifier.padding(horizontal = 16.dp)) {
                OfflineNote(stringResource(R.string.ping_offline), Icons.Filled.CloudOff, retry)
            }
        }
    }, localeQualifier = locale) { check() }

    @Test fun offlineNoticesOfferToReconnect() = ScreenVariant.entries.forEach { variant ->
        val answer = CompletableDeferred<Boolean>()
        val retry = ConnectionRetry(scope, { answer.await() })
        show(variant, retry) {
            compose.waitForIdle()
            captureScreen("offline-retry", variant)

            // Checking: a progress indicator replaces both buttons, and taps are ignored.
            compose.mainClock.autoAdvance = false
            compose.onAllNodes(hasContentDescription(res.getString(R.string.offline_retry)))[0].performClick()
            compose.mainClock.advanceTimeBy(350) // a visible arc of the indeterminate spinner, the same on every run
            assertEquals(ConnectionCheck.CHECKING, retry.state.value)
            assertEquals(0, compose.onAllNodes(hasContentDescription(res.getString(R.string.offline_retry))).fetchSemanticsNodes().size)
            captureScreen("offline-retry-checking", variant)

            // Failed: the notices stay and say so.
            answer.complete(false)
            compose.mainClock.advanceTimeBy(100)
            compose.mainClock.autoAdvance = true
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(res.getString(R.string.offline_retry_failed))).fetchSemanticsNodes().size == 2 }
            captureScreen("offline-retry-failed", variant)
        }
    }

    /** The failed state shows all three new texts: in pt-BR none may stay in English. */
    @Test fun offlineNoticesInPtBr() {
        val retry = ConnectionRetry(scope, { false })
        show(ScreenVariant.PHONE, retry, locale = "pt-rBR") {
            compose.waitForIdle()
            compose.onAllNodes(hasContentDescription(res.getString(R.string.offline_retry)))[0].performClick()
            compose.waitUntil(5_000) { retry.state.value == ConnectionCheck.FAILED }
            compose.waitForIdle()
            for (english in listOf("Try to reconnect", "Still can't reach NetBox", "Checking the connection to NetBox")) {
                assertEquals(english, 0, compose.onAllNodes(hasText(english) or hasContentDescription(english)).fetchSemanticsNodes().size)
            }
            assertEquals(2, compose.onAllNodes(hasText("Ainda sem conexão com o NetBox")).fetchSemanticsNodes().size)
            assertEquals(2, compose.onAllNodes(hasContentDescription("Tentar reconectar")).fetchSemanticsNodes().size)
            captureScreen("pt-br-offline-retry-failed", ScreenVariant.PHONE)
        }
    }
}
