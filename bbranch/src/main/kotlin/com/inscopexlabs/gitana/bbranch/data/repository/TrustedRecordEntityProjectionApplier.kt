package com.inscopexlabs.gitana.bbranch.data.repository

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.ExecutionAttemptEntity
import com.inscopexlabs.gitana.bbranch.data.database.SignOffEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskBranchEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskEventEntity
import com.inscopexlabs.gitana.bbranch.data.database.ValidationRecordEntity
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.BRANCH_ROLE_RESPONSE_PREFIX
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.BRANCH_ROLE_TASK
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.OWNERSHIP_OWNED
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.PROFILE_DOSSIER
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.extractProjectedRecordId
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.mapBaselinePhase
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.parseIsoMillis
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.phaseRank
import com.inscopexlabs.gitana.bbranch.v31.credential.CredentialRevocationRegistry
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryRecord
import com.inscopexlabs.gitana.bbranch.v31.delivery.RebuildAuthorization
import com.inscopexlabs.gitana.bbranch.v31.delivery.StaleMainRecord
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecord
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseIssuance
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmission
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmissionRegistry
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffRecord
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferRecord
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31Ledger

/**
 * Room-transaction applier that projects verified [TrustedRecord] entries into Room entity tables
 * idempotently (`PER-2`).
 *
 * Classification: Standard 1, Stage 3 (Error and Edge-Case Handling).
 */
internal class TrustedRecordEntityProjectionApplier(
    private val database: BuildBranchDatabase,
) {
    private val deliveryApplier = TrustedRecordDeliveryProjectionApplier(database)
    private val eventRecordIdsByTask = mutableMapOf<String, MutableSet<String>>()

    suspend fun knownEventRecordIds(taskId: String): MutableSet<String> {
        val cached = eventRecordIdsByTask[taskId]
        if (cached != null) return cached
        val loaded = database.taskEventDao().listByTask(taskId)
            .mapNotNull { extractProjectedRecordId(it.payloadJson) }
            .toMutableSet()
        eventRecordIdsByTask[taskId] = loaded
        return loaded
    }

    suspend fun appendProjectedEventIfMissing(
        taskId: String,
        recordId: String,
        eventKind: String,
        summary: String,
        recordHash: String,
        recordedAtMillis: Long,
    ): Boolean {
        val known = knownEventRecordIds(taskId)
        if (!known.add(recordId)) {
            return false
        }
        val payload = Json.write(
            jsonObject(
                "recordId" to JsonValue.Text(recordId),
                "summary" to JsonValue.Text(summary),
                "recordHash" to JsonValue.Text(recordHash),
            ),
        )
        database.taskEventDao().insert(
            TaskEventEntity(
                taskId = taskId,
                kind = eventKind,
                payloadJson = payload,
                recordedAtMillis = recordedAtMillis,
            ),
        )
        return true
    }

    suspend fun projectTaskScopedRecord(
        existingTask: TaskEntity,
        record: TrustedRecord,
        obj: JsonValue.Obj,
        recordedAtMillis: Long,
        alreadySeenEvent: Boolean,
        isTaskDamaged: Boolean,
    ): Pair<String, String> = when (record.kind) {
        V31Ledger.ISSUANCE_KIND -> {
            val issuance = V31Ledger.issuanceFromJson(obj)
            if (!alreadySeenEvent) {
                projectIssuance(existingTask, issuance, recordedAtMillis, isTaskDamaged)
            }
            "trusted_response_issued" to "Response ${issuance.responseId} issued to ${issuance.agentId}"
        }

        ResponseSubmissionRegistry.KIND -> {
            val sub = ResponseSubmissionRegistry.fromJson(obj)
            if (!alreadySeenEvent) {
                projectSubmission(existingTask, sub, recordedAtMillis, isTaskDamaged)
            }
            "trusted_response_submitted" to "Submission ${sub.responseId} rev=${sub.revision} commit=${sub.commitSha}"
        }

        ValidationRecord.KIND -> {
            val validation = ValidationRecord.fromJson(obj).copy(recordId = record.id)
            projectValidation(existingTask.taskId, validation, recordedAtMillis, alreadySeenEvent)
            "trusted_validation" to "Validation ${validation.responseId} accepted=${validation.accepted}"
        }

        SignOffRecord.IDENTITY_KIND -> {
            val subject = obj.string("subject").orEmpty()
            "trusted_operator_identity" to "Operator identity verified ($subject)"
        }

        SignOffRecord.KIND -> {
            val signOff = SignOffRecord.fromJson(obj).copy(recordId = record.id)
            projectSignOff(existingTask.taskId, signOff, recordedAtMillis, alreadySeenEvent)
            "trusted_sign_off" to "Sign-off ${signOff.responseId} ${signOff.decision.wire} by ${signOff.operatorSubject}"
        }

        TransferRecord.KIND -> {
            val transfer = TransferRecord.fromJson(obj).copy(recordId = record.id)
            deliveryApplier.projectTransfer(existingTask.taskId, transfer, recordedAtMillis, alreadySeenEvent)
            "trusted_transfer" to "Transfer ${transfer.responseId} -> ${transfer.resultingTaskHeadSha}"
        }

        TransferRecord.CONFLICT_KIND -> {
            val responseId = obj.string("response_id").orEmpty()
            val priorHead = obj.string("prior_task_head_sha")
            val path = obj.string("path").orEmpty()
            deliveryApplier.projectTransferIssue(
                taskId = existingTask.taskId,
                recordId = record.id,
                responseId = responseId,
                state = "CONFLICT",
                commitSha = priorHead,
                recordedAtMillis = recordedAtMillis,
                alreadySeenEvent = alreadySeenEvent,
            )
            "trusted_transfer_conflict" to "Transfer conflict for $responseId at $path"
        }

        TransferRecord.FAILURE_KIND -> {
            val responseId = obj.string("response_id").orEmpty()
            val priorHead = obj.string("prior_task_head_sha")
            val reason = obj.string("reason").orEmpty()
            deliveryApplier.projectTransferIssue(
                taskId = existingTask.taskId,
                recordId = record.id,
                responseId = responseId,
                state = "FAILED",
                commitSha = priorHead,
                recordedAtMillis = recordedAtMillis,
                alreadySeenEvent = alreadySeenEvent,
            )
            "trusted_transfer_failure" to "Transfer failure for $responseId: $reason"
        }

        CredentialRevocationRegistry.ISSUED_KIND -> {
            val credId = obj.string("credential_id").orEmpty()
            "trusted_credential_issued" to "Credential $credId issued"
        }

        CredentialRevocationRegistry.REVOKED_KIND -> {
            val responseId = obj.string("response_id").orEmpty()
            val reason = obj.string("reason").orEmpty()
            if (!alreadySeenEvent && responseId.isNotBlank()) {
                deliveryApplier.updateAttemptState(existingTask.taskId, responseId, "REVOKED", recordedAtMillis)
            }
            "trusted_credential_revoked" to "Credential revoked for $responseId: $reason"
        }

        CredentialRevocationRegistry.RESPONSE_STATE_KIND -> {
            val responseId = obj.string("response_id").orEmpty()
            val toState = obj.string("to").orEmpty()
            if (!alreadySeenEvent && responseId.isNotBlank() && toState.isNotBlank()) {
                deliveryApplier.updateAttemptState(existingTask.taskId, responseId, toState, recordedAtMillis)
            }
            "trusted_response_state" to "Response $responseId moved to $toState"
        }

        StaleMainRecord.KIND -> {
            val stale = StaleMainRecord.fromJson(obj).copy(recordId = record.id)
            deliveryApplier.projectStaleMain(existingTask.taskId, stale, recordedAtMillis)
            "trusted_delivery_stale_main" to "Delivery paused: ${stale.targetBranch} moved to ${stale.observedTargetSha}"
        }

        RebuildAuthorization.KIND -> {
            val auth = RebuildAuthorization.fromJson(obj).copy(recordId = record.id)
            "trusted_delivery_rebuild_auth" to "Delivery rebuild authorized onto ${auth.newBaseSha}"
        }

        DeliveryRecord.KIND -> {
            val delivery = DeliveryRecord.fromJson(obj).copy(recordId = record.id)
            deliveryApplier.projectDelivery(existingTask, delivery, recordedAtMillis, alreadySeenEvent, isTaskDamaged)
            "trusted_delivery" to "Delivery PR #${delivery.prNumber ?: 0} on ${delivery.deliveryBranch}"
        }

        DeliveryRecord.CONFLICT_KIND -> {
            val responseId = obj.string("response_id").orEmpty()
            val deliveryBase = obj.string("delivery_base_sha")
            val reason = obj.string("reason").orEmpty()
            deliveryApplier.projectDeliveryConflict(existingTask.taskId, record.id, deliveryBase, recordedAtMillis)
            "trusted_delivery_conflict" to "Delivery conflict on $responseId: $reason"
        }

        else -> "trusted_${record.kind.replace('-', '_')}" to "Trusted record ${record.kind}"
    }

    suspend fun projectBaseline(
        record: TrustedRecord,
        baseline: TaskBaselineRecord,
        recordedAtMillis: Long,
        isTaskDamaged: Boolean,
        extraProblems: MutableList<String>,
        affectedTaskIds: MutableSet<String>,
    ): Boolean {
        if (baseline.taskId.isBlank() || baseline.baseSha.isBlank()) {
            extraProblems += "Baseline record ${record.id} is missing task_id or base_sha."
            return false
        }
        val existing = database.taskDao().getById(baseline.taskId)
        val createdMillis = parseIsoMillis(baseline.createdAt).takeIf { it > 0L } ?: recordedAtMillis
        val frozenMillis = parseIsoMillis(baseline.frozenAt).takeIf { it > 0L } ?: recordedAtMillis
        val targetPhase = mapBaselinePhase(baseline.state)

        if (existing == null) {
            database.taskDao().insert(
                TaskEntity(
                    taskId = baseline.taskId,
                    profile = PROFILE_DOSSIER,
                    title = baseline.taskId,
                    repositoryId = baseline.repositoryId.ifBlank { null },
                    repositorySlug = baseline.repository,
                    baseSha = baseline.baseSha,
                    phase = targetPhase,
                    archived = false,
                    createdAtMillis = createdMillis,
                    updatedAtMillis = maxOf(createdMillis, frozenMillis),
                ),
            )
        } else {
            if (existing.baseSha.isNotBlank() && existing.baseSha != baseline.baseSha) {
                affectedTaskIds += baseline.taskId
                extraProblems += "Baseline record ${record.id} base_sha ${baseline.baseSha} disagrees with stored task base_sha ${existing.baseSha}."
                return false
            }
            val updatedRepoId = existing.repositoryId ?: baseline.repositoryId.ifBlank { null }
            val updatedPhase = if (!isTaskDamaged && phaseRank(targetPhase) > phaseRank(existing.phase)) {
                targetPhase
            } else {
                existing.phase
            }
            if (updatedRepoId != existing.repositoryId || updatedPhase != existing.phase) {
                database.taskDao().update(
                    existing.copy(
                        repositoryId = updatedRepoId,
                        phase = updatedPhase,
                        updatedAtMillis = maxOf(existing.updatedAtMillis, frozenMillis),
                    ),
                )
            }
        }

        val existingBranch = database.taskBranchDao().get(baseline.taskId, BRANCH_ROLE_TASK)
        if (existingBranch == null && baseline.taskBranch.isNotBlank()) {
            database.taskBranchDao().upsert(
                TaskBranchEntity(
                    taskId = baseline.taskId,
                    role = BRANCH_ROLE_TASK,
                    repositoryId = baseline.repositoryId.ifBlank { null },
                    repositorySlug = baseline.repository,
                    fullName = baseline.taskBranch,
                    baseSha = baseline.baseSha,
                    observedHead = null,
                    observedAtMillis = frozenMillis,
                    ownershipState = OWNERSHIP_OWNED,
                ),
            )
        }
        return true
    }

    private suspend fun projectIssuance(
        task: TaskEntity,
        issuance: ResponseIssuance,
        recordedAtMillis: Long,
        isTaskDamaged: Boolean,
    ) {
        if (issuance.responseId.isBlank()) return
        val existingAttempt = database.executionAttemptDao().get(task.taskId, issuance.responseId)
        val issuedMillis = parseIsoMillis(issuance.issuedAt).takeIf { it > 0L } ?: recordedAtMillis
        if (existingAttempt == null) {
            val nextNumber = (database.executionAttemptDao().listByTask(task.taskId).maxOfOrNull { it.attemptNumber } ?: 0) + 1
            database.executionAttemptDao().insert(
                ExecutionAttemptEntity(
                    taskId = task.taskId,
                    attemptId = issuance.responseId,
                    attemptNumber = nextNumber,
                    state = "ISSUED",
                    contractRevision = 1,
                    contractDigest = issuance.contractSha,
                    issueBaseSha = issuance.issueBaseSha.ifBlank { null },
                    assuranceLevel = null,
                    createdAtMillis = issuedMillis,
                    updatedAtMillis = issuedMillis,
                ),
            )
        }
        val branchRole = "$BRANCH_ROLE_RESPONSE_PREFIX${issuance.responseId}"
        if (issuance.permittedBranch.isNotBlank() && database.taskBranchDao().get(task.taskId, branchRole) == null) {
            database.taskBranchDao().upsert(
                TaskBranchEntity(
                    taskId = task.taskId,
                    role = branchRole,
                    repositoryId = task.repositoryId,
                    repositorySlug = task.repositorySlug,
                    fullName = issuance.permittedBranch,
                    baseSha = issuance.issueBaseSha.ifBlank { task.baseSha },
                    observedHead = null,
                    observedAtMillis = issuedMillis,
                    ownershipState = OWNERSHIP_OWNED,
                ),
            )
        }
        if (!isTaskDamaged && phaseRank("ACTIVE") > phaseRank(task.phase)) {
            database.taskDao().update(
                task.copy(
                    phase = "ACTIVE",
                    updatedAtMillis = maxOf(task.updatedAtMillis, issuedMillis),
                ),
            )
        }
    }

    private suspend fun projectSubmission(
        task: TaskEntity,
        submission: ResponseSubmission,
        recordedAtMillis: Long,
        isTaskDamaged: Boolean,
    ) {
        val submittedMillis = parseIsoMillis(submission.submittedAt).takeIf { it > 0L } ?: recordedAtMillis
        val existingAttempt = database.executionAttemptDao().get(task.taskId, submission.responseId)
        if (existingAttempt != null && existingAttempt.state in setOf("ISSUED", "IN_PROGRESS", "REJECTED", "SUBMITTED")) {
            database.executionAttemptDao().update(
                existingAttempt.copy(
                    state = "SUBMITTED",
                    updatedAtMillis = maxOf(existingAttempt.updatedAtMillis, submittedMillis),
                ),
            )
        }
        if (!isTaskDamaged && phaseRank("COLLECTING") > phaseRank(task.phase)) {
            database.taskDao().update(
                task.copy(
                    phase = "COLLECTING",
                    updatedAtMillis = maxOf(task.updatedAtMillis, submittedMillis),
                ),
            )
        }
    }

    private suspend fun projectValidation(
        taskId: String,
        validation: ValidationRecord,
        recordedAtMillis: Long,
        alreadySeenEvent: Boolean,
    ) {
        val createdMillis = parseIsoMillis(validation.recordedAt).takeIf { it > 0L } ?: recordedAtMillis
        val exists = database.validationRecordDao().listByTask(taskId).any { it.validationId == validation.recordId }
        if (!exists) {
            val inputsJson = Json.write(
                jsonObject(
                    "response_commit_sha" to JsonValue.Text(validation.responseCommitSha),
                    "issue_base_sha" to JsonValue.Text(validation.issueBaseSha),
                    "contract_sha" to JsonValue.Text(validation.contractSha),
                    "dossier_manifest_sha" to JsonValue.Text(validation.dossierManifestSha),
                ),
            )
            database.validationRecordDao().insert(
                ValidationRecordEntity(
                    taskId = taskId,
                    validationId = validation.recordId,
                    attemptId = validation.responseId.ifBlank { null },
                    gateOrValidator = "response_gate",
                    result = if (validation.accepted) "PASSED" else "FAILED",
                    inputDigestsJson = inputsJson,
                    createdAtMillis = createdMillis,
                ),
            )
        }
        if (!alreadySeenEvent && validation.responseId.isNotBlank()) {
            val attempt = database.executionAttemptDao().get(taskId, validation.responseId)
            if (attempt != null && attempt.state in setOf("ISSUED", "IN_PROGRESS", "SUBMITTED")) {
                database.executionAttemptDao().update(
                    attempt.copy(
                        state = if (validation.accepted) "VALIDATED" else "REJECTED",
                        updatedAtMillis = maxOf(attempt.updatedAtMillis, createdMillis),
                    ),
                )
            }
        }
    }

    private suspend fun projectSignOff(
        taskId: String,
        signOff: SignOffRecord,
        recordedAtMillis: Long,
        alreadySeenEvent: Boolean,
    ) {
        val createdMillis = parseIsoMillis(signOff.timestamp).takeIf { it > 0L } ?: recordedAtMillis
        val exists = database.signOffDao().listByTask(taskId).any { it.signOffId == signOff.recordId }
        if (!exists) {
            database.signOffDao().insert(
                SignOffEntity(
                    taskId = taskId,
                    signOffId = signOff.recordId,
                    attemptId = signOff.responseId.ifBlank { null },
                    operatorSubject = signOff.operatorSubject,
                    commitSha = signOff.responseCommitSha.ifBlank { null },
                    contractDigest = signOff.contractSha,
                    decision = signOff.decision.wire,
                    createdAtMillis = createdMillis,
                ),
            )
        }
        if (!alreadySeenEvent && signOff.responseId.isNotBlank()) {
            val attempt = database.executionAttemptDao().get(taskId, signOff.responseId)
            if (attempt != null && attempt.state in setOf("ISSUED", "IN_PROGRESS", "SUBMITTED", "VALIDATED")) {
                database.executionAttemptDao().update(
                    attempt.copy(
                        state = if (signOff.decision == SignOffDecision.ACCEPT) "SIGNED_OFF" else "REJECTED",
                        updatedAtMillis = maxOf(attempt.updatedAtMillis, createdMillis),
                    ),
                )
            }
        }
    }
}
