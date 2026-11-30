package br.com.fieldcompanion.ui.screens

import androidx.compose.runtime.snapshots.Snapshot
import br.com.fieldcompanion.data.local.NetBoxCredentials
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SignInDraftSaveTest {
    /**
     * The draft is written here outside any composition. Without this, those global snapshot
     * changes stay pending and Compose never reports idle in the next tests of the same JVM.
     */
    @After fun flushSnapshotChanges() = Snapshot.sendApplyNotifications()

    @Test fun deliveringTheSameVerifiedAccountClearsThePastedTokenBeforeSaving() {
        // The draft is the Activity-scoped instance kept across recreation (SignInDraftTest), so
        // clearing it here is what a recreated Account screen sees.
        val credentials = NetBoxCredentials("https://netbox.example/", "same_account_fixture")
        val draft = SignInDraftViewModel()
        draft.forAccount(credentials, credentials.generation)
        draft.token.value = credentials.token
        var delivered = false
        draft.deliverVerifiedSave {
            assertEquals("", draft.token.value)
            // Saving the same account leaves the account key unchanged, so nothing else resets it.
            draft.forAccount(credentials, credentials.generation)
            delivered = true
        }
        assertTrue(delivered)
        assertEquals("", draft.token.value)
        assertEquals(credentials.url, draft.url.value)
    }
}
