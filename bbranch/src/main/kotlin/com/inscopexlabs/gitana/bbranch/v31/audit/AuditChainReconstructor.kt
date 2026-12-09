package com.inscopexlabs.gitana.bbranch.v31.audit

import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryRecord
import com.inscopexlabs.gitana.bbranch.v31.delivery.RebuildAuthorization
import com.inscopexlabs.gitana.bbranch.v31.delivery.StaleMainRecord
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecord
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmission
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmissionRegistry
import com.inscopexlabs.gitana.bbranch.v31.transfer.AcceptedWorkLedger
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffRecord
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferRecord

/**
 * One chronological entry in a reconstructed task audit timeline (§10.1 / §13.1 #10).
 */
data class AuditTimelineEvent(
    val recordId: String,
    val kind: String,
    val timestamp: String,
    val recordHash: String,
    val summary: String,
)

/**
 * Provenance trace reconstructed for one delivered response: submission -> validation -> sign-off
 * -> transfer -> ledger.
 */
data class ResponseAuditTrace(
    val responseId: String,
    val submissions: List<ResponseSubmission>,
    val validation: ValidationRecord?,
    val signOff: SignOffRecord?,
    val transfer: TransferRecord?,
    val inLedger: Boolean,
)

/**
 * Complete reconstructed provenance chain from task creation / freeze baseline through final PR
 * delivery (section 10.1 of the addendum).
 */
data class ReconstructedAuditChain(
    val taskId: String,
    val baseline: TaskBaselineRecord,
    val timeline: List<AuditTimelineEvent>,
    val responseTraces: List<ResponseAuditTrace>,
    val delivery: DeliveryRecord?,
    val staleMainEvents: List<StaleMainRecord>,
    val rebuildAuthorizations: List<RebuildAuthorization>,
    val problems: List<String>,
) {
    /** True when the hash chain is intact and all provenance links from freeze to PR verify. */
    val completeAndVerified: Boolean get() = problems.isEmpty() && delivery != null
}

/**
 * Reconstructs and independently verifies the end-to-end provenance chain for a task from
 * [TrustedRecordStore], [TaskBaselineRecord], and [AcceptedWorkLedger].
 */
object AuditChainReconstructor {

    fun reconstruct(
        taskId: String,
        baseline: TaskBaselineRecord,
        store: TrustedRecordStore,
        ledger: AcceptedWorkLedger,
    ): ReconstructedAuditChain {
        val problems = mutableListOf<String>()
        problems += store.verifyChain()

        if (baseline.taskId != taskId) {
            problems += "Baseline task_id '${baseline.taskId}' does not match '$taskId'."
        }
        if (baseline.contractSha.length != 64 || baseline.dossierManifestSha.length != 64 || baseline.dossierDigestSha.length != 64) {
            problems += "Baseline record is missing valid 64-char SHA-256 digests."
        }

        val allRecords = store.all()
        val submissions = mutableListOf<ResponseSubmission>()
        val validations = linkedMapOf<String, ValidationRecord>()
        val signOffs = linkedMapOf<String, SignOffRecord>()
        val operatorIdentities = mutableSetOf<String>()
        val transfers = linkedMapOf<String, TransferRecord>()
        val deliveries = mutableListOf<DeliveryRecord>()
        val staleMainEvents = mutableListOf<StaleMainRecord>()
        val rebuildAuths = mutableListOf<RebuildAuthorization>()
        val timeline = mutableListOf<AuditTimelineEvent>()

        for (record in allRecords) {
            val obj = record.payload.asObject() ?: continue
            val recordTask = obj.string("task_id")
            if (recordTask != null && recordTask != taskId) {
                continue
            }
            when (record.kind) {
                ResponseSubmissionRegistry.KIND -> {
                    val item = ResponseSubmissionRegistry.fromJson(obj)
                    submissions += item
                    timeline += event(record, "Submission ${item.responseId} rev=${item.revision} commit=${item.commitSha}")
                }
                ValidationRecord.KIND -> {
                    val item = ValidationRecord.fromJson(obj).copy(recordId = record.id)
                    validations[record.id] = item
                    timeline += event(record, "Validation ${item.responseId} accepted=${item.accepted}")
                }
                SignOffRecord.IDENTITY_KIND -> {
                    operatorIdentities += record.id
                    val subject = obj.string("subject") ?: ""
                    timeline += event(record, "Operator identity verified ($subject)")
                }
                SignOffRecord.KIND -> {
                    val item = SignOffRecord.fromJson(obj).copy(recordId = record.id)
                    signOffs[record.id] = item
                    timeline += event(record, "Sign-off ${item.responseId} ${item.decision.wire} by ${item.operatorSubject}")
                }
                TransferRecord.KIND -> {
                    val item = TransferRecord.fromJson(obj).copy(recordId = record.id)
                    transfers[record.id] = item
                    timeline += event(record, "Transfer ${item.responseId} -> ${item.resultingTaskHeadSha}")
                }
                TransferRecord.CONFLICT_KIND -> {
                    val rid = obj.string("response_id") ?: ""
                    val path = obj.string("path") ?: ""
                    timeline += event(record, "Transfer conflict $rid at $path")
                }
                TransferRecord.FAILURE_KIND -> {
                    val rid = obj.string("response_id") ?: ""
                    timeline += event(record, "Transfer failure $rid")
                }
                StaleMainRecord.KIND -> {
                    val item = StaleMainRecord.fromJson(obj).copy(recordId = record.id)
                    staleMainEvents += item
                    timeline += event(record, "Stale main pause (${item.originalBaseSha} -> ${item.observedTargetSha})")
                }
                RebuildAuthorization.KIND -> {
                    val item = RebuildAuthorization.fromJson(obj).copy(recordId = record.id)
                    rebuildAuths += item
                    timeline += event(record, "Rebuild authorized onto ${item.newBaseSha} by ${item.operatorSubject}")
                }
                DeliveryRecord.KIND -> {
                    val item = DeliveryRecord.fromJson(obj).copy(recordId = record.id)
                    deliveries += item
                    timeline += event(record, "Delivery PR #${item.prNumber} (${item.deliveryBranch} -> ${item.targetBranch})")
                }
                else -> {
                    timeline += event(record, record.kind)
                }
            }
        }

        val delivery = deliveries.lastOrNull()
        if (delivery == null) {
            problems += "No delivery record found in trusted store for task $taskId."
            return ReconstructedAuditChain(
                taskId = taskId,
                baseline = baseline,
                timeline = timeline,
                responseTraces = emptyList(),
                delivery = null,
                staleMainEvents = staleMainEvents,
                rebuildAuthorizations = rebuildAuths,
                problems = problems,
            )
        }

        if (delivery.originalBaseSha != baseline.baseSha) {
            problems += "Delivery original_base_sha does not match baseline.baseSha."
        }
        if (delivery.contractSha != baseline.contractSha || delivery.dossierManifestSha != baseline.dossierManifestSha) {
            problems += "Delivery contract/dossier digests disagree with baseline."
        }
        if (delivery.rebuildAuthorizationRecordId != null &&
            rebuildAuths.none { it.recordId == delivery.rebuildAuthorizationRecordId && it.newBaseSha == delivery.deliveryBaseSha }
        ) {
            problems += "Delivery references missing or mismatched rebuild authorization record."
        }

        val traces = mutableListOf<ResponseAuditTrace>()
        val ledgerByResponse = ledger.entries.associateBy { it.responseId }

        for (transferId in delivery.transferRecordIds) {
            val transfer = transfers[transferId]
            if (transfer == null) {
                problems += "Delivery references missing transfer record $transferId."
                continue
            }
            val signOff = signOffs[transfer.signOffRecordId]
            val validation = validations[transfer.validationRecordId]
            val responseSubs = submissions.filter { it.responseId == transfer.responseId }
            val ledgerEntry = ledgerByResponse[transfer.responseId]

            if (validation == null || !validation.accepted) {
                problems += "Missing or failed validation record for ${transfer.responseId}."
            } else if (validation.contractSha != baseline.contractSha ||
                validation.dossierManifestSha != baseline.dossierManifestSha ||
                validation.responseCommitSha != transfer.responseCommitSha
            ) {
                problems += "Validation record ${validation.recordId} does not bind cleanly to ${transfer.responseId}."
            }

            if (signOff == null || signOff.decision != SignOffDecision.ACCEPT) {
                problems += "Missing ACCEPT sign-off record for ${transfer.responseId}."
            } else {
                if (signOff.operatorIdentityRecordId !in operatorIdentities) {
                    problems += "Sign-off ${signOff.recordId} references unverified operator identity record."
                }
                if (signOff.responseCommitSha != transfer.responseCommitSha ||
                    signOff.validationRecordId != transfer.validationRecordId
                ) {
                    problems += "Sign-off ${signOff.recordId} does not bind to transfer ${transfer.recordId}."
                }
            }

            if (ledgerEntry == null ||
                ledgerEntry.responseCommitSha != transfer.responseCommitSha ||
                ledgerEntry.signOffRecordId != transfer.signOffRecordId ||
                ledgerEntry.validationRecordId != transfer.validationRecordId
            ) {
                problems += "Accepted-work ledger entry missing or mismatched for ${transfer.responseId}."
            }

            traces += ResponseAuditTrace(
                responseId = transfer.responseId,
                submissions = responseSubs,
                validation = validation,
                signOff = signOff,
                transfer = transfer,
                inLedger = ledgerEntry != null,
            )
        }

        return ReconstructedAuditChain(
            taskId = taskId,
            baseline = baseline,
            timeline = timeline,
            responseTraces = traces,
            delivery = delivery,
            staleMainEvents = staleMainEvents,
            rebuildAuthorizations = rebuildAuths,
            problems = problems,
        )
    }

    private fun event(record: TrustedRecord, summary: String): AuditTimelineEvent = AuditTimelineEvent(
        recordId = record.id,
        kind = record.kind,
        timestamp = record.recordedAt,
        recordHash = record.hash,
        summary = summary,
    )
}
