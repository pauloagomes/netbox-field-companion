package br.com.fieldcompanion.data.local

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CredentialStoreTest {
    @Test fun savesReplacesAndClearsCredentialsWithoutExposingThemInToString() = runTest {
        val store = InMemoryCredentialStore()
        assertNull(store.read())
        val previous = NetBoxCredentials("https://inventory.invalid/", "fixture-original")
        store.save(previous)
        assertSame(previous, store.read())
        val replacement = NetBoxCredentials("https://example.invalid/", "fixture-new")
        store.save(replacement)
        assertSame(replacement, store.read())
        assertFalse(replacement.toString().contains(replacement.token))
        assertFalse(replacement.toString().contains(replacement.url))
        store.clear()
        assertNull(store.read())
    }
}
