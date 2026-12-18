package com.inscopexlabs.gitana.bbranch.data.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Orchestration-state tables for Build Branch (spec §6.4, §9.1–§9.2, PER-1).
 *
 * Room is authoritative for task index, phase, attempts, operations and UI queries.
 * It does not replace the trusted record store or frozen contract bytes.
 * Every child row carries [taskId] (REC-1). No secrets are stored.
 */

@Entity(
    tableName = "tasks",
    indices = [
        Index(value = ["phase"]),
        Index(value = ["profile"]),
        Index(value = ["archived"]),
        Index(value = ["updated_at_millis"]),
    ],
)
data class TaskEntity(
    @PrimaryKey @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "profile") val profile: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "repository_id") val repositoryId: String?,
    @ColumnInfo(name = "repository_slug") val repositorySlug: String,
    @ColumnInfo(name = "base_sha") val baseSha: String,
    @ColumnInfo(name = "phase") val phase: String,
    @ColumnInfo(name = "archived") val archived: Boolean,
    @ColumnInfo(name = "created_at_millis") val createdAtMillis: Long,
    @ColumnInfo(name = "updated_at_millis") val updatedAtMillis: Long,
    @ColumnInfo(name = "record_version", defaultValue = "1") val recordVersion: Long = 1L,
)

@Entity(
    tableName = "provisioned_tasks",
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["task_id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class ProvisionedTaskEntity(
    @PrimaryKey @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "execution_id") val executionId: String,
    @ColumnInfo(name = "repository") val repository: String,
    @ColumnInfo(name = "branch") val branch: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "base_commit_sha") val baseCommitSha: String,
    @ColumnInfo(name = "branch_head_sha") val branchHeadSha: String,
    @ColumnInfo(name = "template_revision") val templateRevision: String,
    @ColumnInfo(name = "contract_digest") val contractDigest: String,
    @ColumnInfo(name = "written_paths_json") val writtenPathsJson: String,
    @ColumnInfo(name = "deliverables_json") val deliverablesJson: String,
    @ColumnInfo(name = "prompt") val prompt: String,
    @ColumnInfo(name = "provisioning_state") val provisioningState: String,
    @ColumnInfo(name = "failure") val failure: String?,
    @ColumnInfo(name = "frozen_contract_json") val frozenContractJson: String?,
    @ColumnInfo(name = "selected_transport") val selectedTransport: String?,
    @ColumnInfo(name = "delivery_text") val deliveryText: String,
    @ColumnInfo(name = "patch_text") val patchText: String,
    @ColumnInfo(name = "patch_input_method") val patchInputMethod: String,
    @ColumnInfo(name = "patch_attempt") val patchAttempt: Int,
    @ColumnInfo(name = "commit_sha") val commitSha: String,
    @ColumnInfo(name = "uploaded_by") val uploadedBy: String,
    @ColumnInfo(name = "attestation_json") val attestationJson: String?,
    @ColumnInfo(name = "archive_location") val archiveLocation: String?,
    @ColumnInfo(name = "archive_manifest_json") val archiveManifestJson: String?,
    @ColumnInfo(name = "execution_state") val executionState: String,
    @ColumnInfo(name = "delivery_state") val deliveryState: String,
    @ColumnInfo(name = "repository_state") val repositoryState: String,
    @ColumnInfo(name = "patch_status") val patchStatus: String,
    @ColumnInfo(name = "last_patch_metadata_json") val lastPatchMetadataJson: String?,
    @ColumnInfo(name = "patch_audit_events_json") val patchAuditEventsJson: String,
    @ColumnInfo(name = "staged_patch_files_json") val stagedPatchFilesJson: String,
    @ColumnInfo(name = "updated_at_millis") val updatedAtMillis: Long,
)

@Entity(
    tableName = "contract_revisions",
    primaryKeys = ["task_id", "revision"],
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["task_id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["task_id"]),
        Index(value = ["digest"], unique = true),
    ],
)
data class ContractRevisionEntity(
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "revision") val revision: Int,
    @ColumnInfo(name = "digest") val digest: String,
    @ColumnInfo(name = "canonical_bytes") val canonicalBytes: ByteArray,
    @ColumnInfo(name = "frozen") val frozen: Boolean,
    @ColumnInfo(name = "wire_version") val wireVersion: String,
    @ColumnInfo(name = "created_at_millis") val createdAtMillis: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ContractRevisionEntity) return false
        return taskId == other.taskId &&
            revision == other.revision &&
            digest == other.digest &&
            frozen == other.frozen &&
            wireVersion == other.wireVersion &&
            createdAtMillis == other.createdAtMillis &&
            canonicalBytes.contentEquals(other.canonicalBytes)
    }

    override fun hashCode(): Int {
        var result = taskId.hashCode()
        result = 31 * result + revision
        result = 31 * result + digest.hashCode()
        result = 31 * result + canonicalBytes.contentHashCode()
        result = 31 * result + frozen.hashCode()
        result = 31 * result + wireVersion.hashCode()
        result = 31 * result + createdAtMillis.hashCode()
        return result
    }
}

@Entity(
    tableName = "execution_attempts",
    primaryKeys = ["task_id", "attempt_id"],
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["task_id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["task_id"]),
        Index(value = ["task_id", "state"]),
    ],
)
data class ExecutionAttemptEntity(
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "attempt_id") val attemptId: String,
    @ColumnInfo(name = "attempt_number") val attemptNumber: Int,
    @ColumnInfo(name = "state") val state: String,
    @ColumnInfo(name = "contract_revision") val contractRevision: Int,
    @ColumnInfo(name = "contract_digest") val contractDigest: String,
    @ColumnInfo(name = "issue_base_sha") val issueBaseSha: String?,
    @ColumnInfo(name = "assurance_level") val assuranceLevel: String?,
    @ColumnInfo(name = "created_at_millis") val createdAtMillis: Long,
    @ColumnInfo(name = "updated_at_millis") val updatedAtMillis: Long,
)

@Entity(
    tableName = "task_branches",
    primaryKeys = ["task_id", "role"],
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["task_id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["task_id"]),
        Index(value = ["full_name"]),
    ],
)
data class TaskBranchEntity(
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "role") val role: String,
    @ColumnInfo(name = "repository_id") val repositoryId: String?,
    @ColumnInfo(name = "repository_slug") val repositorySlug: String,
    @ColumnInfo(name = "full_name") val fullName: String,
    @ColumnInfo(name = "base_sha") val baseSha: String,
    @ColumnInfo(name = "observed_head") val observedHead: String?,
    @ColumnInfo(name = "observed_at_millis") val observedAtMillis: Long?,
    @ColumnInfo(name = "ownership_state") val ownershipState: String,
)

@Entity(
    tableName = "artifacts",
    primaryKeys = ["task_id", "artifact_id"],
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["task_id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["task_id"]),
        Index(value = ["task_id", "attempt_id"]),
        Index(value = ["digest"]),
    ],
)
data class ArtifactEntity(
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "artifact_id") val artifactId: String,
    @ColumnInfo(name = "attempt_id") val attemptId: String?,
    @ColumnInfo(name = "type") val type: String,
    @ColumnInfo(name = "media_type") val mediaType: String?,
    @ColumnInfo(name = "storage_ref") val storageRef: String?,
    @ColumnInfo(name = "repository_path") val repositoryPath: String?,
    @ColumnInfo(name = "digest") val digest: String,
    @ColumnInfo(name = "admission_status") val admissionStatus: String,
    @ColumnInfo(name = "created_at_millis") val createdAtMillis: Long,
)

@Entity(
    tableName = "validation_records",
    primaryKeys = ["task_id", "validation_id"],
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["task_id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["task_id"])],
)
data class ValidationRecordEntity(
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "validation_id") val validationId: String,
    @ColumnInfo(name = "attempt_id") val attemptId: String?,
    @ColumnInfo(name = "gate_or_validator") val gateOrValidator: String,
    @ColumnInfo(name = "result") val result: String,
    @ColumnInfo(name = "input_digests_json") val inputDigestsJson: String,
    @ColumnInfo(name = "created_at_millis") val createdAtMillis: Long,
)

@Entity(
    tableName = "sign_offs",
    primaryKeys = ["task_id", "sign_off_id"],
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["task_id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["task_id"])],
)
data class SignOffEntity(
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "sign_off_id") val signOffId: String,
    @ColumnInfo(name = "attempt_id") val attemptId: String?,
    @ColumnInfo(name = "operator_subject") val operatorSubject: String,
    @ColumnInfo(name = "commit_sha") val commitSha: String?,
    @ColumnInfo(name = "contract_digest") val contractDigest: String,
    @ColumnInfo(name = "decision") val decision: String,
    @ColumnInfo(name = "created_at_millis") val createdAtMillis: Long,
)

@Entity(
    tableName = "transfer_records",
    primaryKeys = ["task_id", "transfer_id"],
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["task_id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["task_id"])],
)
data class TransferRecordEntity(
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "transfer_id") val transferId: String,
    @ColumnInfo(name = "attempt_id") val attemptId: String?,
    @ColumnInfo(name = "state") val state: String,
    @ColumnInfo(name = "commit_sha") val commitSha: String?,
    @ColumnInfo(name = "created_at_millis") val createdAtMillis: Long,
)

@Entity(
    tableName = "delivery_records",
    primaryKeys = ["task_id", "delivery_id"],
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["task_id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["task_id"])],
)
data class DeliveryRecordEntity(
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "delivery_id") val deliveryId: String,
    @ColumnInfo(name = "mode") val mode: String,
    @ColumnInfo(name = "target") val target: String?,
    @ColumnInfo(name = "delivery_base_sha") val deliveryBaseSha: String?,
    @ColumnInfo(name = "commit_sha") val commitSha: String?,
    @ColumnInfo(name = "pull_request_number") val pullRequestNumber: Int?,
    @ColumnInfo(name = "state") val state: String,
    @ColumnInfo(name = "created_at_millis") val createdAtMillis: Long,
    @ColumnInfo(name = "updated_at_millis") val updatedAtMillis: Long,
)

@Entity(
    tableName = "task_operations",
    primaryKeys = ["task_id", "operation_id"],
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["task_id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["task_id"]),
        Index(value = ["task_id", "state"]),
        Index(value = ["operation_id"], unique = true),
    ],
)
data class TaskOperationEntity(
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "operation_id") val operationId: String,
    @ColumnInfo(name = "operation_type") val operationType: String,
    @ColumnInfo(name = "state") val state: String,
    @ColumnInfo(name = "intent_at_millis") val intentAtMillis: Long?,
    @ColumnInfo(name = "outcome_at_millis") val outcomeAtMillis: Long?,
    @ColumnInfo(name = "detail") val detail: String?,
)

@Entity(
    tableName = "task_events",
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["task_id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["task_id"]),
        Index(value = ["task_id", "recorded_at_millis"]),
    ],
)
data class TaskEventEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "event_id") val eventId: Long = 0,
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "payload_json") val payloadJson: String,
    @ColumnInfo(name = "recorded_at_millis") val recordedAtMillis: Long,
)

@Entity(
    tableName = "task_relationships",
    primaryKeys = ["task_id", "relationship_type", "related_task_id"],
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["task_id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["task_id"]),
        Index(value = ["related_task_id"]),
        Index(value = ["relationship_type"]),
    ],
)
data class TaskRelationshipEntity(
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "relationship_type") val relationshipType: String,
    @ColumnInfo(name = "related_task_id") val relatedTaskId: String,
)

/**
 * One row of the audit ledger (schema v3).
 *
 * The table has no foreign key on purpose: a ledger row outlives its task, and a row may belong
 * to a subject that is not a task yet, such as a wizard draft. Rows are append-only; database
 * triggers (see [BuildBranchDatabase.LEDGER_TRIGGERS_SQL]) refuse `UPDATE` and `DELETE`.
 *
 * @property subjectId the task id, or the id of another subject such as a draft.
 * @property hash the SHA-256 chain hash of the row; see the `ledger` package.
 */
@Entity(
    tableName = "audit_ledger",
    indices = [Index(value = ["subject_id", "ledger_seq"])],
)
data class AuditLedgerEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "ledger_seq") val ledgerSeq: Long = 0,
    @ColumnInfo(name = "subject_id") val subjectId: String,
    @ColumnInfo(name = "recorded_at_millis") val recordedAtMillis: Long,
    @ColumnInfo(name = "category") val category: String,
    @ColumnInfo(name = "event") val event: String,
    @ColumnInfo(name = "actor") val actor: String,
    @ColumnInfo(name = "summary") val summary: String,
    @ColumnInfo(name = "detail") val detail: String?,
    @ColumnInfo(name = "prev_hash") val prevHash: String?,
    @ColumnInfo(name = "hash") val hash: String,
)
