package br.com.fieldcompanion.store

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.fieldcompanion.data.local.NetBoxCredentials
import br.com.fieldcompanion.data.local.SessionGeneration
import java.io.File
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCredentialStoreTest {
    @Test fun credentialsAreEncryptedOutsideBackupsAndRemovedOnClear() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "credential-test-${UUID.randomUUID()}"
        val store = AndroidCredentialStore(context, name, name)
        val file = File(context.noBackupFilesDir, name)
        val credentials = NetBoxCredentials("https://example.invalid/", "fixture-token")
        try {
            store.save(credentials)
            assertTrue(file.exists())
            val ciphertext = file.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(ciphertext.contains(credentials.url))
            assertFalse(ciphertext.contains(credentials.token))
            val reopened = AndroidCredentialStore(context, name, name)
            val saved = requireNotNull(reopened.read())
            assertEquals(credentials.url, saved.url)
            assertEquals(credentials.token, saved.token)
            reopened.clear()
            assertNull(store.read())
            assertFalse(file.exists())
            assertFalse(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(name))
        } finally {
            store.clear()
        }
    }

    @Test fun aTrustedCertificateIsKeptWithOrWithoutAGeneration() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "credential-test-${UUID.randomUUID()}"
        val store = AndroidCredentialStore(context, name, name)
        val pin = "ab".repeat(32)
        try {
            for (generation in listOf(null, SessionGeneration.create())) {
                store.save(NetBoxCredentials("https://example.invalid/", "fixture-token", generation, pin))
                val saved = requireNotNull(AndroidCredentialStore(context, name, name).read())
                assertEquals(pin, saved.certificateSha256)
                assertEquals(generation?.value, saved.generation?.value)
                assertEquals("fixture-token", saved.token)
            }
            // A file written before the certificate field (url, token, generation) still reads.
            val generation = SessionGeneration.create()
            store.save(NetBoxCredentials("https://example.invalid/", "fixture-token", generation))
            val old = requireNotNull(AndroidCredentialStore(context, name, name).read())
            assertNull(old.certificateSha256)
            assertEquals(generation.value, old.generation?.value)
        } finally {
            store.clear()
        }
    }

    @Test fun theIdOfATokenTheAppCreatedIsKeptWithOrWithoutTheOtherFields() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "credential-test-${UUID.randomUUID()}"
        val store = AndroidCredentialStore(context, name, name)
        val pin = "cd".repeat(32)
        try {
            for ((generation, certificate) in listOf(null to null, SessionGeneration.create() to null, null to pin, SessionGeneration.create() to pin)) {
                store.save(NetBoxCredentials("https://example.invalid/", "fixture-token", generation, certificate, 42L))
                val saved = requireNotNull(AndroidCredentialStore(context, name, name).read())
                assertEquals(42L, saved.ownedTokenId)
                assertEquals(certificate, saved.certificateSha256)
                assertEquals(generation?.value, saved.generation?.value)
            }
            // A pasted token has no id, and a file from before the field still reads.
            store.save(NetBoxCredentials("https://example.invalid/", "fixture-token", SessionGeneration.create(), pin))
            assertNull(requireNotNull(AndroidCredentialStore(context, name, name).read()).ownedTokenId)
        } finally {
            store.clear()
        }
    }
}
