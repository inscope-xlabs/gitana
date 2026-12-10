package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.jsonArray
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.v31.credential.CredentialRevocationRegistry
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryRecord
import com.inscopexlabs.gitana.bbranch.v31.delivery.RebuildAuthorization
import com.inscopexlabs.gitana.bbranch.v31.delivery.StaleMainRecord
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecord
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseIssuance
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseState
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmission
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmissionRegistry
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffRecord
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferRecord

/**
 * Typed reads of the trusted record store for one device.
 *
 * Every read returns the record with the identifier that the store gave it, because the gates
 * bind a decision to that identifier. The ledger never writes a fact that a gate owns; the
 * only records that it writes are the baseline and the issuance, which no gate writes.
 *
 * @param store the trusted record store.
 */
class V31Ledger(private val store: TrustedRecordStore) {

    /** The latest baseline of a task, or null when the task is not frozen. */
    fun baseline(taskId: String): TaskBaselineRecord? = payloads(TaskBaselineRecord.KIND)
        .map { TaskBaselineRecord.fromJson(it) }
        .lastOrNull { it.taskId == taskId }

    /** Records the baseline of a task and returns the identifier of the record. */
    fun recordBaseline(baseline: TaskBaselineRecord, at: String): String =
        store.append(TaskBaselineRecord.KIND, baseline.toJson(), at).id

    /** The issuances of a task, in the order they were recorded. */
    fun issuances(taskId: String): List<ResponseIssuance> = payloads(ISSUANCE_KIND)
        .map { issuanceFromJson(it) }
        .filter { it.taskId == taskId }

    /** The issuance of a response, or null. */
    fun issuance(taskId: String, responseId: String): ResponseIssuance? =
        issuances(taskId).lastOrNull { it.responseId == responseId }

    /** Records the issuance of a response and returns the identifier of the record. */
    fun recordIssuance(issuance: ResponseIssuance, at: String): String =
        store.append(ISSUANCE_KIND, issuanceToJson(issuance), at).id

    /** The submissions of a response, oldest first. */
    fun submissions(taskId: String, responseId: String): List<ResponseSubmission> =
        ResponseSubmissionRegistry(store).submissionsFor(taskId, responseId).map { it.first }

    /** The latest submission of a response, or null. */
    fun latestSubmission(taskId: String, responseId: String): ResponseSubmission? =
        submissions(taskId, responseId).lastOrNull()

    /** The validation records of a response, oldest first, each with its store identifier. */
    fun validations(taskId: String, responseId: String): List<ValidationRecord> = withIds(ValidationRecord.KIND)
        .map { (id, payload) -> ValidationRecord.fromJson(payload).copy(recordId = id) }
        .filter { it.taskId == taskId && it.responseId == responseId }

    /** The validation record with the identifier, or null. */
    fun validationById(id: String): ValidationRecord? = withIds(ValidationRecord.KIND)
        .firstOrNull { it.first == id }
        ?.let { (recordId, payload) -> ValidationRecord.fromJson(payload).copy(recordId = recordId) }

    /** Records a validation and returns it with the identifier that the store gave it. */
    fun recordValidation(validation: ValidationRecord, at: String): ValidationRecord {
        val stored = store.append(ValidationRecord.KIND, validation.toJson(), at)
        return validation.copy(recordId = stored.id)
    }

    /** The sign-offs of a response, oldest first. */
    fun signOffs(taskId: String, responseId: String): List<SignOffRecord> = withIds(SignOffRecord.KIND)
        .map { (id, payload) -> SignOffRecord.fromJson(payload).copy(recordId = id) }
        .filter { it.taskId == taskId && it.responseId == responseId }

    /** The transfer record of a response, or null. */
    fun transfer(taskId: String, responseId: String): TransferRecord? = withIds(TransferRecord.KIND)
        .map { (id, payload) -> TransferRecord.fromJson(payload).copy(recordId = id) }
        .lastOrNull { it.taskId == taskId && it.responseId == responseId }

    /** The transfer records of a task, in the order they were recorded. */
    fun transfers(taskId: String): List<TransferRecord> = withIds(TransferRecord.KIND)
        .map { (id, payload) -> TransferRecord.fromJson(payload).copy(recordId = id) }
        .filter { it.taskId == taskId }

    /** The reason of the latest conflict of a response, or null. */
    fun conflictReason(taskId: String, responseId: String): String? = payloads(TransferRecord.CONFLICT_KIND)
        .lastOrNull { it.string("task_id") == taskId && it.string("response_id") == responseId }
        ?.let { conflict -> (conflict.string("path") ?: "") + ": " + (conflict.string("reason") ?: "") }

    /** The latest rebuild authorization of a task, or null. */
    fun rebuildAuthorization(taskId: String): RebuildAuthorization? = withIds(RebuildAuthorization.KIND)
        .map { (id, payload) -> RebuildAuthorization.fromJson(payload).copy(recordId = id) }
        .lastOrNull { it.taskId == taskId }

    /** Records every transition that the response lifecycle allowed, in the audit kind. */
    fun recordStateMove(responseId: String, from: ResponseState, to: ResponseState, actor: String, at: String, note: String?) {
        store.append(
            CredentialRevocationRegistry.RESPONSE_STATE_KIND,
            jsonObject(
                "response_id" to JsonValue.Text(responseId),
                "from" to JsonValue.Text(from.name),
                "to" to JsonValue.Text(to.name),
                "actor" to JsonValue.Text(actor),
                "at" to JsonValue.Text(at),
                "note" to (note?.let { JsonValue.Text(it) } ?: JsonValue.Null),
            ),
            at,
        )
    }

    /** Projects the records of a task into what the operator sees. */
    fun project(taskId: String): V31TaskView {
        val records = store.all()
        val baseline = baseline(taskId) ?: return V31TaskView.empty(taskId)
        val responses = issuances(taskId).map { issuance -> responseView(taskId, issuance, records) }

        val delivery = records.withIndex()
            .filter { it.value.kind == DeliveryRecord.KIND }
            .mapNotNull { indexed -> indexed.value.payload.asObject()?.let { indexed.index to DeliveryRecord.fromJson(it) } }
            .lastOrNull { it.second.taskId == taskId }
        val stale = records.withIndex()
            .filter { it.value.kind == StaleMainRecord.KIND }
            .mapNotNull { indexed -> indexed.value.payload.asObject()?.let { indexed.index to StaleMainRecord.fromJson(it) } }
            .lastOrNull { it.second.taskId == taskId }
        val paused = stale != null && (delivery == null || delivery.first < stale.first)
        val authorization = rebuildAuthorization(taskId)
        return V31TaskView(
            taskId = taskId,
            frozen = true,
            baseSha = baseline.baseSha,
            taskBranch = baseline.taskBranch,
            responses = responses,
            delivered = delivery != null,
            pullRequestUrl = delivery?.second?.prUrl,
            pausedForStaleMain = paused,
            rebuildAuthorized = paused && authorization != null && authorization.newBaseSha == stale?.second?.observedTargetSha,
        )
    }

    private fun responseView(taskId: String, issuance: ResponseIssuance, records: List<TrustedRecord>): V31ResponseView {
        val latest = latestSubmission(taskId, issuance.responseId)
        val validation = latest?.let { sub ->
            validations(taskId, issuance.responseId).lastOrNull { it.responseCommitSha == sub.commitSha }
        }
        val signOff = latest?.let { sub ->
            signOffs(taskId, issuance.responseId).lastOrNull { it.responseCommitSha == sub.commitSha }
        }
        val transfer = transfer(taskId, issuance.responseId)
        val conflict = if (transfer == null) conflictReason(taskId, issuance.responseId) else null
        val revoked = records.any { record ->
            record.kind == CredentialRevocationRegistry.REVOKED_KIND &&
                record.payload.asObject()?.string("response_id") == issuance.responseId
        }
        val state = when {
            transfer != null -> ResponseState.TRANSFERRED
            revoked -> ResponseState.REVOKED
            conflict != null -> ResponseState.CONFLICT
            signOff != null -> if (signOff.decision == SignOffDecision.ACCEPT) ResponseState.SIGNED_OFF else ResponseState.REJECTED
            validation != null -> if (validation.accepted) ResponseState.VALIDATED else ResponseState.REJECTED
            latest != null -> ResponseState.SUBMITTED
            else -> ResponseState.ISSUED
        }
        return V31ResponseView(
            responseId = issuance.responseId,
            agentId = issuance.agentId,
            state = state,
            revision = latest?.revision ?: 0,
            commitSha = latest?.commitSha,
            failedGates = validation?.gatesFailed ?: emptyList(),
            signOffDecision = signOff?.decision?.wire,
            conflictReason = conflict,
        )
    }

    private fun payloads(kind: String): List<JsonValue.Obj> =
        store.all().filter { it.kind == kind }.mapNotNull { it.payload.asObject() }

    private fun withIds(kind: String): List<Pair<String, JsonValue.Obj>> =
        store.all().filter { it.kind == kind }.mapNotNull { record ->
            record.payload.asObject()?.let { payload -> record.id to payload }
        }

    companion object {

        /** The kind of the record of the issuance of a response. */
        const val ISSUANCE_KIND: String = "response-issuance"

        /** The canonical stored form of an issuance. */
        fun issuanceToJson(issuance: ResponseIssuance): JsonValue.Obj = jsonObject(
            "record_version" to JsonValue.Text("1"),
            "task_id" to JsonValue.Text(issuance.taskId),
            "response_id" to JsonValue.Text(issuance.responseId),
            "agent_id" to JsonValue.Text(issuance.agentId),
            "assignment_id" to JsonValue.Text(issuance.assignmentId),
            "contract_sha" to JsonValue.Text(issuance.contractSha),
            "dossier_manifest_sha" to JsonValue.Text(issuance.dossierManifestSha),
            "task_issue_head_sha" to JsonValue.Text(issuance.taskIssueHeadSha),
            "issue_base_sha" to JsonValue.Text(issuance.issueBaseSha),
            "permitted_branch" to JsonValue.Text(issuance.permittedBranch),
            "permitted_write_roots" to jsonArray(issuance.permittedWriteRoots.map { JsonValue.Text(it) }),
            "credential_id" to JsonValue.Text(issuance.credentialId),
            "issued_at" to JsonValue.Text(issuance.issuedAt),
            "credential_expires_at" to JsonValue.Text(issuance.credentialExpiresAt),
            "expected_delivery_mode" to JsonValue.Text(issuance.expectedDeliveryMode),
        )

        /** Reads an issuance from its stored form. */
        fun issuanceFromJson(value: JsonValue.Obj): ResponseIssuance = ResponseIssuance(
            taskId = value.string("task_id") ?: "",
            responseId = value.string("response_id") ?: "",
            agentId = value.string("agent_id") ?: "",
            assignmentId = value.string("assignment_id") ?: "",
            contractSha = value.string("contract_sha") ?: "",
            dossierManifestSha = value.string("dossier_manifest_sha") ?: "",
            taskIssueHeadSha = value.string("task_issue_head_sha") ?: "",
            issueBaseSha = value.string("issue_base_sha") ?: "",
            permittedBranch = value.string("permitted_branch") ?: "",
            permittedWriteRoots = value.array("permitted_write_roots")?.mapNotNull { it.asString() } ?: emptyList(),
            credentialId = value.string("credential_id") ?: "",
            issuedAt = value.string("issued_at") ?: "",
            credentialExpiresAt = value.string("credential_expires_at") ?: "",
            expectedDeliveryMode = value.string("expected_delivery_mode") ?: "",
        )
    }
}
