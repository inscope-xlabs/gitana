package com.inscopexlabs.gitana.bbranch.provision

/**
 * A journal that refuses an outcome without a prior intent, as the Room journal does (PR-6).
 */
class IntentFirstJournal(
    private val delegate: OperationJournal = InMemoryOperationJournal(),
) : OperationJournal by delegate {

    private val announced = mutableSetOf<String>()

    override suspend fun recordIntent(intent: OperationIntent) {
        announced += intent.operationId
        delegate.recordIntent(intent)
    }

    override suspend fun record(operationId: String, detail: String) {
        check(operationId in announced) { "No intent was recorded for $operationId." }
        delegate.record(operationId, detail)
    }

    override suspend fun recordFailure(operationId: String, detail: String) {
        check(operationId in announced) { "No intent was recorded for $operationId." }
        delegate.recordFailure(operationId, detail)
    }
}
