package br.com.fieldcompanion.screenshots

import android.app.Application
import java.time.ZoneId
import java.time.ZonedDateTime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import br.com.fieldcompanion.AppLanguageChoice
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.PingTracker
import br.com.fieldcompanion.data.local.InMemoryPendingTokenRevocations
import br.com.fieldcompanion.data.local.NetBoxCredentials
import br.com.fieldcompanion.data.local.SignInAttempts
import br.com.fieldcompanion.data.local.SignInCooldown
import br.com.fieldcompanion.data.model.PhotoInventory
import br.com.fieldcompanion.data.model.PhotoObject
import br.com.fieldcompanion.data.model.PhotoStampField
import br.com.fieldcompanion.data.model.PhotoStampLabels
import br.com.fieldcompanion.data.model.PhotoStampTime
import br.com.fieldcompanion.data.model.composePhotoStamp
import br.com.fieldcompanion.netbox.NetBoxClient
import br.com.fieldcompanion.ui.LocalRepository
import br.com.fieldcompanion.ui.screens.DeviceScreen
import br.com.fieldcompanion.ui.screens.SignInScreen
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "pt-rBR")
class PtBrScreenshotTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val res get() = ApplicationProvider.getApplicationContext<Application>().resources

    @Before fun setUp() {
        Locale.setDefault(Locale.forLanguageTag("pt-BR"))
        TimeZone.setDefault(TimeZone.getTimeZone("America/Sao_Paulo"))
    }

    @After fun tearDown() = scope.cancel()

    private fun attempts(refusalStartsWait: Boolean) = SignInAttempts<NetBoxClient.VerifiedConnection>(
        scope, SignInCooldown(baseMillis = 30_000), { 0L }, isRefusal = { refusalStartsWait },
    )

    @Composable
    private fun SignIn(
        attempts: SignInAttempts<NetBoxClient.VerifiedConnection>,
        credentials: NetBoxCredentials? = null,
        signedIn: Boolean = false,
        selectedLanguage: AppLanguageChoice = AppLanguageChoice.SYSTEM_DEFAULT,
    ) = SignInScreen(
        credentials = credentials,
        signedIn = signedIn,
        busy = false,
        cleanupRequired = false,
        error = null,
        pendingRevocations = InMemoryPendingTokenRevocations(),
        passwordSignIn = attempts,
        onSave = {},
        onSampleData = null,
        onSignOut = {},
        onBack = {},
        selectedLanguage = selectedLanguage,
        onSelectLanguage = {},
        appVersion = "1.0.0" to 1,
    )

    private fun assertNoKnownEnglishText() {
        for (text in listOf("Sign in", "Cancel", "Send", "Photos")) {
            assertTrue(
                "Unexpected English text in pt-BR screenshot: $text",
                compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isEmpty(),
            )
        }
    }

    @Test fun generatedPhotoStampUsesPtBrResourcesAndDeviceLocale() {
        RuntimeEnvironment.setQualifiers("pt-rBR")
        val labels = PhotoStampLabels(
            defaultAttachmentName = res.getString(R.string.photo_attachment_default_name),
            sentAt = res.getString(R.string.photo_stamp_sent_at_prefix),
            site = res.getString(R.string.photo_stamp_site_prefix),
            location = res.getString(R.string.photo_stamp_location_prefix),
            rack = res.getString(R.string.photo_stamp_rack_prefix),
            assetTag = res.getString(R.string.photo_stamp_asset_tag_prefix),
            serial = res.getString(R.string.photo_stamp_serial_prefix),
            tenant = res.getString(R.string.photo_stamp_tenant_prefix),
            technician = res.getString(R.string.photo_stamp_technician_prefix),
            gps = res.getString(R.string.photo_stamp_gps_prefix),
            locale = res.configuration.locales[0],
        )
        val time = PhotoStampTime(
            ZonedDateTime.of(2026, 11, 28, 18, 45, 0, 0, ZoneId.of("America/Sao_Paulo")),
            captured = false,
        )
        val stamp = composePhotoStamp(
            PhotoObject.DEVICE, PhotoInventory(), time,
            setOf(PhotoStampField.TIME, PhotoStampField.TECHNICIAN), technician = "Ana", labels = labels,
        )
        assertTrue(stamp.lines[0].startsWith("Enviada em 28/11/2026 18:45"))
        assertEquals("Técnico Ana", stamp.lines[1])
        assertEquals("Foto de campo", composePhotoStamp(PhotoObject.DEVICE, PhotoInventory(), time, emptySet(), labels = labels).attachment.name)
    }

    @Test fun signInPtBr() {
        val tries = attempts(refusalStartsWait = false)
        showScreen(ScreenVariant.PHONE, { SignIn(tries) }, localeQualifier = "pt-rBR", check = {
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(res.getString(R.string.sign_in_qr_scan))).fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(compose.onAllNodes(hasText(res.getString(R.string.sign_in_qr_help_link))).fetchSemanticsNodes().isNotEmpty())
            assertNoKnownEnglishText()
            captureScreen("pt-br-sign-in", ScreenVariant.PHONE)
        })
    }

    @Test fun devicePingPtBr() {
        val repository = ScreenshotRepository()
        val pings = PingTracker(scope, ScreenshotRepository::pingOutcome) { ScreenshotRepository.CHECKED_AT }
        showScreen(
            ScreenVariant.PHONE,
            { CompositionLocalProvider(LocalRepository provides repository) {
                DeviceScreen(ScreenshotTest.SW_CORE_01, pings, onOpenRack = { _, _ -> }, onOpenMap = {}, onTrace = {})
            } },
            localeQualifier = "pt-rBR",
            check = {
            compose.waitUntil(10_000) { compose.onAllNodes(hasText("192.0.2.12", substring = true)).fetchSemanticsNodes().isNotEmpty() }
            pings.ping(ScreenshotRepository.PRIMARY_IP_ID)
            pings.ping(ScreenshotRepository.MGMT_IP_ID)
            val answered = res.getString(R.string.ping_answered_ms, "1,4")
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(answered)).fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText(res.getString(R.string.ping_title)))
            compose.waitForIdle()
            assertNoKnownEnglishText()
            captureScreen("pt-br-device-ping", ScreenVariant.PHONE)
            },
        )
    }

    @Test fun photosPtBr() {
        val repository = ScreenshotRepository()
        showScreen(
            ScreenVariant.PHONE,
            { CompositionLocalProvider(LocalRepository provides repository) {
                DeviceScreen(ScreenshotTest.SW_CORE_01, PingTracker(scope, ScreenshotRepository::pingOutcome) { ScreenshotRepository.CHECKED_AT }, onOpenRack = { _, _ -> }, onOpenMap = {}, onTrace = {})
            } },
            localeQualifier = "pt-rBR",
            check = {
            compose.waitUntil(10_000) { compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty() }
            val last = ScreenshotRepository.PHOTOS.last().name
            compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText(last))
            compose.waitUntil(10_000) {
                compose.onAllNodes(androidx.compose.ui.test.hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate))
                    .fetchSemanticsNodes().isEmpty()
            }
            compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText(res.getString(R.string.photo_add)))
            compose.waitForIdle()
            assertNoKnownEnglishText()
            captureScreen("pt-br-photos", ScreenVariant.PHONE)
            },
        )
    }

    @Test fun photoPreviewPtBr() {
        showScreen(ScreenVariant.PHONE, { StampedPreview() }, localeQualifier = "pt-rBR", check = {
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(res.getString(R.string.photo_send)) and androidx.compose.ui.test.isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertNoKnownEnglishText()
            captureScreen("pt-br-photo-preview", ScreenVariant.PHONE)
        })
    }

    @Test fun accountPtBr() {
        ScreenVariant.entries.forEach { variant ->
            showScreen(
                variant,
                {
                    SignIn(
                        attempts(false),
                        ScreenshotTest.SAVED_ACCOUNT,
                        signedIn = true,
                        selectedLanguage = AppLanguageChoice.PORTUGUESE_BRAZIL,
                    )
                },
                localeQualifier = "pt-rBR",
            ) {
                compose.waitForIdle()
                assertNoKnownEnglishText()
                compose.onNodeWithText(res.getString(R.string.app_full_name)).assertExists()
                compose.onNodeWithText(res.getString(R.string.brand_notice)).assertExists()
                for (option in listOf("Idioma", "Padrão do sistema", "English", "Português (Brasil)")) {
                    assertTrue("Account language option missing: $option", compose.onAllNodes(hasText(option)).fetchSemanticsNodes().isNotEmpty())
                }
                captureScreen("pt-br-account", variant)
            }
        }
    }
}
