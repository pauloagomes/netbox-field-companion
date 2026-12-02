package br.com.fieldcompanion.ui.screens

import android.app.Application
import android.os.Bundle
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.lifecycleScope
import br.com.fieldcompanion.data.local.InMemoryPendingTokenRevocations
import br.com.fieldcompanion.data.local.SignInAttempts
import br.com.fieldcompanion.data.local.SignInCooldown
import br.com.fieldcompanion.data.scan.SignInQrCode
import br.com.fieldcompanion.netbox.NetBoxClient
import br.com.fieldcompanion.ui.components.ActivityOverlayLayout
import br.com.fieldcompanion.ui.theme.FieldTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "en-rUS")
class SignInDraftTest {
    @get:Rule val compose = createEmptyComposeRule()

    open class DraftActivity : ComponentActivity() {
        internal val draft by viewModels<SignInDraftViewModel>()
        internal open val signedIn: Boolean get() = false

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val attempts = SignInAttempts<NetBoxClient.VerifiedConnection>(
                lifecycleScope, SignInCooldown(), { 0L }, isRefusal = { false },
            )
            val revocations = InMemoryPendingTokenRevocations()
            setContent {
                FieldTheme {
                    ActivityOverlayLayout {
                        SignInScreen(
                            credentials = null, signedIn = signedIn, busy = false, cleanupRequired = false,
                            error = null, pendingRevocations = revocations, passwordSignIn = attempts,
                            onSave = {}, onSampleData = null, onSignOut = {}, onBack = {}, draft = draft,
                        )
                    }
                }
            }
        }
    }

    @Test fun activityRecreationKeepsTheDraftInMemoryAndOmitsSecretsFromTheBundle() {
        val activity = Robolectric.buildActivity(DraftActivity::class.java).setup()
        try {
            val original = activity.get().draft
            // Synthetic values exercise the same editable fields used in Account.
            val password = "recreation_fixture_password_123!"
            val token = "recreation_fixture_token_456"
            compose.onNode(hasText("Password")).performTextInput(password)
            compose.runOnIdle {
                original.url.value = "https://netbox.example"
                original.username.value = "example-user"
                original.token.value = token
            }
            val saved = Bundle()
            activity.saveInstanceState(saved)
            assertNoSecrets(saved, password, token)

            activity.recreate()
            compose.waitForIdle()
            val retained = activity.get().draft
            assertSame(original, retained)
            assertEquals("https://netbox.example", retained.url.value)
            assertEquals("example-user", retained.username.value)
            assertEquals(password, retained.password.value)
            assertEquals(token, retained.token.value)

            val fresh = Robolectric.buildActivity(DraftActivity::class.java).setup(saved)
            try {
                assertEquals("", fresh.get().draft.password.value)
                assertEquals("", fresh.get().draft.token.value)
            } finally {
                fresh.pause().stop().destroy()
            }
        } finally {
            activity.pause().stop().destroy()
        }
    }


    @Test fun scannedPasswordIsRetainedOnlyInTheActivityViewModelAndDiscardClearsIt() {
        val activity = Robolectric.buildActivity(DraftActivity::class.java).setup()
        try {
            val draft = activity.get().draft
            val scanned = SignInQrCode.parse(
                "nfc-login:v1?url=https%3A%2F%2Fnetbox.example.com&user=field.user&password=fixture-secret",
            )
            draft.applyScanned(scanned)
            val saved = Bundle()
            activity.saveInstanceState(saved)
            assertNoSecrets(saved, "fixture-secret")
            activity.recreate()
            compose.waitForIdle()
            assertSame(draft, activity.get().draft)
            assertEquals("fixture-secret", activity.get().draft.password.value)
            val fresh = Robolectric.buildActivity(DraftActivity::class.java).setup(saved)
            try {
                assertEquals("", fresh.get().draft.password.value)
                assertFalse(fresh.get().draft.hasScannedCredential)
            } finally {
                fresh.pause().stop().destroy()
            }
            activity.get().draft.discardScannedCredential()
            assertEquals("", activity.get().draft.password.value)
            assertFalse(activity.get().draft.hasScannedCredential)
        } finally {
            activity.pause().stop().destroy()
        }
    }

    @Test fun scannedCredentialsKeepTheirProvenanceUntilClearedAndCannotBeRevealed() {
        val activity = Robolectric.buildActivity(DraftActivity::class.java).setup()
        try {
            val draft = activity.get().draft
            draft.applyScanned(
                SignInQrCode.parse(
                    "nfc-login:v1?url=https%3A%2F%2Fnetbox.example.com&user=field.user&password=fixture-secret",
                ),
            )
            draft.username.value = "changed-user"
            assertEquals(true, draft.hasScannedCredential)
            assertFalse(draft.canRevealCredential)
            draft.password.value = ""
            draft.markScannedCredentialCleared()
            assertEquals(false, draft.hasScannedCredential)
            assertEquals(true, draft.canRevealCredential)
        } finally {
            activity.pause().stop().destroy()
        }
    }

    private fun assertNoSecrets(saved: Bundle, vararg secrets: String) {
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(saved)
            val snapshot = parcel.marshall().toString(Charsets.ISO_8859_1)
            for (secret in secrets) {
                assertFalse(snapshot.contains(secret))
                assertFalse(snapshot.contains(secret.toByteArray(Charsets.UTF_16LE).toString(Charsets.ISO_8859_1)))
            }
        } finally {
            parcel.recycle()
        }
    }
}
