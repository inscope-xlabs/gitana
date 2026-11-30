package com.inscopexlabs.gitana.gitbridge.policy

/**
 * Abstraction over the policy configuration storage backend.
 *
 * Callers depend on this interface, not on a concrete backend, so the
 * in‑memory binding used during B11 wiring can be swapped for a real
 * DataStore/SharedPreferences implementation without touching callers.
 */
interface PolicyDataStore {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun readAll(): Map<String, String>
}

/**
 * In‑memory [PolicyDataStore] binding used to validate B11 wiring.
 *
 * @param initial optional seed data for tests.
 */
class InMemoryPolicyDataStore(
    initial: Map<String, String> = emptyMap()
) : PolicyDataStore {

    private val store: MutableMap<String, String> = initial.toMutableMap()

    override fun read(key: String): String? {
        require(key.isNotBlank()) { "key must not be blank" }
        return store[key]
    }

    override fun write(key: String, value: String) {
        require(key.isNotBlank()) { "key must not be blank" }
        store[key] = value
    }

    override fun readAll(): Map<String, String> = store.toMap()
}
