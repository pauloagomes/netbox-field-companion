package br.com.fieldcompanion.data.local

/** The in-memory store passes the same contract as the Room store. */
class InMemoryLocalStoreTest : LocalStoreContractTest() {
    override fun newStore(): LocalStore = InMemoryLocalStore()
}
