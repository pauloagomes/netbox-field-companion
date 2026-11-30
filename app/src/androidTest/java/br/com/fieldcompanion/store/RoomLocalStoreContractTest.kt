package br.com.fieldcompanion.store

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.fieldcompanion.data.local.LocalStore
import br.com.fieldcompanion.data.local.LocalStoreContractTest
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * The same scenarios as InMemoryLocalStoreTest, on the real encrypted database (device or
 * emulator; AAPT2 does not run on the ARM build host). Each test uses its own database, key and
 * image folder, deleted afterwards.
 */
@RunWith(AndroidJUnit4::class)
class RoomLocalStoreContractTest : LocalStoreContractTest() {

    override fun newStore(): LocalStore = newTestStore()

    override fun disposeStore(store: LocalStore) {
        runBlocking { store.clearAll() }
    }
}

/** A RoomLocalStore with names unique to this test run, so tests never touch the app's data. */
internal fun newTestStore(tag: String = UUID.randomUUID().toString()): RoomLocalStore {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    return RoomLocalStore(
        context,
        databaseName = "test-$tag.db",
        keyAlias = "test_key_$tag",
        keyFileName = "test-$tag.key",
        imagesDir = File(context.filesDir, "test-images-$tag"),
    )
}
