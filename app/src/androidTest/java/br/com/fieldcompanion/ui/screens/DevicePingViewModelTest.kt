package br.com.fieldcompanion.ui.screens

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.PingState
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.PingOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DevicePingViewModelTest {
    @Test fun recreatedOwnerKeepsItsPingAndLeavingCancelsIt() = runBlocking {
        val started = CompletableDeferred<Long>()
        val cancelled = CompletableDeferred<Unit>()
        val sample = FakeFieldRepository(appScope = this, seedSampleData = false)
        val repository = object : FieldRepository by sample {
            override suspend fun ping(ipAddressId: Long): PingOutcome {
                started.complete(ipAddressId)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
        }
        val store = ViewModelStore()
        fun recreatedOwner() = object : ViewModelStoreOwner {
            override val viewModelStore = store
        }
        try {
            val original = withContext(Dispatchers.Main) {
                ViewModelProvider(recreatedOwner())[DevicePingViewModel::class.java]
                    .trackerFor(repository).also { it.ping(7) }
            }
            assertEquals(7L, withTimeout(5_000) { started.await() })
            withContext(Dispatchers.Main) {
                val recreated = ViewModelProvider(recreatedOwner())[DevicePingViewModel::class.java]
                assertSame(original, recreated.trackerFor(repository))
                assertEquals(PingState.Running, original.states.value[7])
                recreated.cancelPings()
            }
            withTimeout(5_000) { cancelled.await() }
            assertTrue(original.states.value.isEmpty())
        } finally {
            withContext(Dispatchers.Main) { store.clear() }
        }
    }
}
