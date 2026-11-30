package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.local.Samples
import br.com.fieldcompanion.data.model.DeviceFilters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SignedInLocalOnlyTest {
    @Test fun realConnectivityDoesNotExposeSampleInventory() = runTest {
        val store = InMemoryLocalStore().apply { replaceSite(Samples.siteA(syncedAt = 1_000)) }
        val connected = MutableStateFlow(false)
        val repository = FakeFieldRepository(store, backgroundScope, sampleInventory = false, connection = connected)
        repository.awaitReady()
        assertFalse(repository.isOnline.value)
        connected.value = true
        assertTrue(repository.isOnline.value)
        assertEquals(listOf(Samples.SITE_A), repository.availableSites().map { it.id })
        assertEquals(1, repository.searchDevices("RT-A-01", DeviceFilters(), 10, 0).total)
        assertTrue(store.workList().isEmpty())
    }
}
