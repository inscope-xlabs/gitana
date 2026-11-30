package com.inscopexlabs.gitana.gitbridge.storage.request

/**
 * In‑memory [RequestStorePort] used to validate B11 wiring.
 *
 * RTB-07 is enforced by the [RequestMetadata] type: no request body or
 * file content field exists, so it cannot be persisted. A production
 * Room/SQLite‑backed implementation replaces this class in a later task
 * without changing the [RequestStorePort] contract.
 */
class RequestRecordDao : RequestStorePort {

    private val store: MutableMap<String, RequestMetadata> = mutableMapOf()

    override fun save(metadata: RequestMetadata) {
        require(metadata.requestId.isNotBlank()) { "requestId must not be blank" }
        require(metadata.operation.isNotBlank()) { "operation must not be blank" }
        require(metadata.targetPath.isNotBlank()) { "targetPath must not be blank" }
        store[metadata.requestId] = metadata
    }

    override fun get(requestId: String): RequestMetadata? {
        require(requestId.isNotBlank()) { "requestId must not be blank" }
        return store[requestId]
    }

    override fun delete(requestId: String): Boolean {
        require(requestId.isNotBlank()) { "requestId must not be blank" }
        return store.remove(requestId) != null
    }
}
