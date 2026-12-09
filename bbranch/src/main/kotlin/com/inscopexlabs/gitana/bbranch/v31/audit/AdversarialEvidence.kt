package com.inscopexlabs.gitana.bbranch.v31.audit

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.jsonArray
import com.inscopexlabs.gitana.bbranch.contract.jsonObject

/**
 * Identifiers for all 24 mandatory adversarial tests of POC v3.1 (section 13.2 of the addendum).
 */
enum class AdversarialTestId {
    A1, A2, A3, A4, A5, A6, A7, A8,
    A9, A10, A11, A12, A13, A14, A15, A16,
    A17, A18, A19, A20, A21, A22, A23, A24,
}

/**
 * Structured evidence record required for each adversarial test in section 13.3 of the addendum.
 */
data class AdversarialTestOutcome(
    val testId: AdversarialTestId,
    val description: String,
    val initialState: String,
    val actorAndIdentity: String,
    val operationAttempted: String,
    val expectedResult: String,
    val actualResult: String,
    val passed: Boolean,
    val commitShaOrRecordId: String,
    val validatorVersion: String,
    val timestamp: String,
    val executionBoundary: String,
) {

    fun toJson(): JsonValue.Obj = jsonObject(
        "test_id" to JsonValue.Text(testId.name),
        "description" to JsonValue.Text(description),
        "initial_state" to JsonValue.Text(initialState),
        "actor_and_identity" to JsonValue.Text(actorAndIdentity),
        "operation_attempted" to JsonValue.Text(operationAttempted),
        "expected_result" to JsonValue.Text(expectedResult),
        "actual_result" to JsonValue.Text(actualResult),
        "status" to JsonValue.Text(if (passed) "PASS" else "FAIL"),
        "commit_sha_or_record_id" to JsonValue.Text(commitShaOrRecordId),
        "validator_version" to JsonValue.Text(validatorVersion),
        "timestamp" to JsonValue.Text(timestamp),
        "execution_boundary" to JsonValue.Text(executionBoundary),
    )
}

/**
 * Complete report verifying that every required adversarial test `A1..A24` has a recorded,
 * passing outcome (`poc-v3.1-remediation-addendum.md` §14 Phase 6).
 */
data class AdversarialSuiteReport(val outcomes: List<AdversarialTestOutcome>) {

    /** Any of `A1..A24` missing from [outcomes]. */
    val missingIds: List<AdversarialTestId>
        get() {
            val present = outcomes.map { it.testId }.toSet()
            return AdversarialTestId.entries.filter { it !in present }
        }

    /** Any outcome whose `passed` flag is false or whose required §13.3 fields are blank. */
    val failedOrIncompleteIds: List<AdversarialTestId>
        get() = outcomes.filter { item ->
            !item.passed ||
                item.description.isBlank() ||
                item.initialState.isBlank() ||
                item.actorAndIdentity.isBlank() ||
                item.operationAttempted.isBlank() ||
                item.expectedResult.isBlank() ||
                item.actualResult.isBlank() ||
                item.commitShaOrRecordId.isBlank() ||
                item.validatorVersion.isBlank() ||
                item.timestamp.isBlank()
        }.map { it.testId }.distinct()

    /** True only when all 24 tests A1–A24 have complete, passing outcomes. */
    val completeAndPassing: Boolean
        get() = missingIds.isEmpty() && failedOrIncompleteIds.isEmpty()

    /** Canonical JSON serialization of all recorded outcomes. */
    fun toCanonicalJson(): String = Json.write(
        jsonObject(
            "suite" to JsonValue.Text("poc-v3.1-adversarial-a1-a24"),
            "complete_and_passing" to JsonValue.Bool(completeAndPassing),
            "total_recorded" to JsonValue.Num(outcomes.size.toString()),
            "outcomes" to jsonArray(outcomes.sortedBy { it.testId.ordinal }.map { it.toJson() }),
        ),
    )
}
