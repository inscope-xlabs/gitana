package com.inscopexlabs.gitana.gitbridge.policy

/**
 * Typed policy configuration backed by an injected [PolicyDataStore].
 *
 * Dependency injection (Stage 3) lets tests and production code supply
 * different storage backends without subclassing or hard‑coded singletons.
 */
class PolicyConfig(
    private val dataStore: PolicyDataStore
) {

    /** Maximum allowed file size, e.g. `"2MB"`. Falls back to default when unset. */
    val maxFileSize: String
        get() = dataStore.read(KEY_MAX_FILE_SIZE) ?: DEFAULT_MAX_FILE_SIZE

    /** Branches permitted for push operations. Falls back to defaults when unset. */
    val allowedBranches: List<String>
        get() = dataStore.read(KEY_ALLOWED_BRANCHES)
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: DEFAULT_ALLOWED_BRANCHES

    fun updateMaxFileSize(value: String) {
        require(value.isNotBlank()) { "maxFileSize must not be blank" }
        dataStore.write(KEY_MAX_FILE_SIZE, value)
    }

    fun updateAllowedBranches(branches: List<String>) {
        require(branches.isNotEmpty()) { "allowedBranches must not be empty" }
        require(branches.none { it.isBlank() }) { "branches must not contain blank entries" }
        dataStore.write(KEY_ALLOWED_BRANCHES, branches.joinToString(","))
    }

    private companion object {
        const val KEY_MAX_FILE_SIZE = "maxFileSize"
        const val KEY_ALLOWED_BRANCHES = "allowedBranches"
        const val DEFAULT_MAX_FILE_SIZE = "2MB"
        val DEFAULT_ALLOWED_BRANCHES = listOf("main", "develop")
    }
}
