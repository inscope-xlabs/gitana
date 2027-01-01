package com.inscopexlabs.gitana.bbranch.data.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

@Dao
interface TaskDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(task: TaskEntity)

    @Update
    suspend fun update(task: TaskEntity)

    @Query("SELECT * FROM tasks WHERE task_id = :taskId LIMIT 1")
    suspend fun getById(taskId: String): TaskEntity?

    @Query("SELECT * FROM tasks WHERE archived = 0 ORDER BY updated_at_millis DESC")
    suspend fun listActive(): List<TaskEntity>

    @Query("SELECT * FROM tasks ORDER BY updated_at_millis DESC")
    suspend fun listAll(): List<TaskEntity>

    /**
     * RCV-3: all non-terminal tasks, plus terminal tasks that still have `STARTED` or
     * `OUTCOME_UNKNOWN` operations requiring reconciliation.
     */
    @Query(
        """
        SELECT * FROM tasks
        WHERE phase NOT IN ('COMPLETE', 'ABORTED')
           OR EXISTS (
               SELECT 1 FROM task_operations o
               WHERE o.task_id = tasks.task_id
                 AND o.state IN ('STARTED', 'OUTCOME_UNKNOWN')
           )
        ORDER BY updated_at_millis DESC
        """,
    )
    suspend fun listForRecovery(): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE phase = :phase ORDER BY updated_at_millis DESC")
    suspend fun listByPhase(phase: String): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE profile = :profile ORDER BY updated_at_millis DESC")
    suspend fun listByProfile(profile: String): List<TaskEntity>

    @Query(
        """
        UPDATE tasks
        SET title = :title,
            repository_slug = :repositorySlug,
            base_sha = :baseSha,
            phase = :phase,
            archived = :archived,
            updated_at_millis = :updatedAtMillis,
            record_version = record_version + 1
        WHERE task_id = :taskId AND record_version = :expectedRecordVersion
        """,
    )
    suspend fun updateIfVersionMatches(
        taskId: String,
        title: String,
        repositorySlug: String,
        baseSha: String,
        phase: String,
        archived: Boolean,
        updatedAtMillis: Long,
        expectedRecordVersion: Long,
    ): Int

    @Query("DELETE FROM tasks WHERE task_id = :taskId")
    suspend fun deleteById(taskId: String)
}

@Dao
interface ContractRevisionDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(revision: ContractRevisionEntity)

    @Query("SELECT * FROM contract_revisions WHERE task_id = :taskId ORDER BY revision DESC")
    suspend fun listByTask(taskId: String): List<ContractRevisionEntity>

    @Query("SELECT * FROM contract_revisions WHERE task_id = :taskId AND revision = :revision LIMIT 1")
    suspend fun get(taskId: String, revision: Int): ContractRevisionEntity?

    @Query("SELECT * FROM contract_revisions WHERE digest = :digest LIMIT 1")
    suspend fun getByDigest(digest: String): ContractRevisionEntity?
}

@Dao
interface ExecutionAttemptDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(attempt: ExecutionAttemptEntity)

    @Update
    suspend fun update(attempt: ExecutionAttemptEntity)

    @Query("SELECT * FROM execution_attempts WHERE task_id = :taskId ORDER BY attempt_number ASC")
    suspend fun listByTask(taskId: String): List<ExecutionAttemptEntity>

    @Query("SELECT * FROM execution_attempts WHERE task_id = :taskId AND attempt_id = :attemptId LIMIT 1")
    suspend fun get(taskId: String, attemptId: String): ExecutionAttemptEntity?
}

@Dao
interface TaskBranchDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(branch: TaskBranchEntity)

    @Query("SELECT * FROM task_branches WHERE task_id = :taskId")
    suspend fun listByTask(taskId: String): List<TaskBranchEntity>

    @Query("SELECT * FROM task_branches WHERE task_id = :taskId AND role = :role LIMIT 1")
    suspend fun get(taskId: String, role: String): TaskBranchEntity?
}

@Dao
interface ArtifactDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(artifact: ArtifactEntity)

    @Query("SELECT * FROM artifacts WHERE task_id = :taskId ORDER BY created_at_millis ASC")
    suspend fun listByTask(taskId: String): List<ArtifactEntity>

    @Query("SELECT * FROM artifacts WHERE task_id = :taskId AND attempt_id = :attemptId")
    suspend fun listByAttempt(taskId: String, attemptId: String): List<ArtifactEntity>
}

@Dao
interface ValidationRecordDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(record: ValidationRecordEntity)

    @Query("SELECT * FROM validation_records WHERE task_id = :taskId ORDER BY created_at_millis ASC")
    suspend fun listByTask(taskId: String): List<ValidationRecordEntity>
}

@Dao
interface SignOffDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(signOff: SignOffEntity)

    @Query("SELECT * FROM sign_offs WHERE task_id = :taskId ORDER BY created_at_millis ASC")
    suspend fun listByTask(taskId: String): List<SignOffEntity>
}

@Dao
interface TransferRecordDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(record: TransferRecordEntity)

    @Query("SELECT * FROM transfer_records WHERE task_id = :taskId ORDER BY created_at_millis ASC")
    suspend fun listByTask(taskId: String): List<TransferRecordEntity>
}

@Dao
interface DeliveryRecordDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(record: DeliveryRecordEntity)

    @Update
    suspend fun update(record: DeliveryRecordEntity)

    @Query("SELECT * FROM delivery_records WHERE task_id = :taskId ORDER BY created_at_millis ASC")
    suspend fun listByTask(taskId: String): List<DeliveryRecordEntity>
}

@Dao
interface TaskOperationDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(operation: TaskOperationEntity)

    @Update
    suspend fun update(operation: TaskOperationEntity)

    @Query("SELECT * FROM task_operations WHERE task_id = :taskId ORDER BY intent_at_millis ASC")
    suspend fun listByTask(taskId: String): List<TaskOperationEntity>

    @Query("SELECT * FROM task_operations WHERE task_id = :taskId AND state = :state")
    suspend fun listByTaskAndState(taskId: String, state: String): List<TaskOperationEntity>

    @Query("SELECT * FROM task_operations WHERE operation_id = :operationId LIMIT 1")
    suspend fun getByOperationId(operationId: String): TaskOperationEntity?

    @Query("SELECT * FROM task_operations WHERE state = :state")
    suspend fun listByState(state: String): List<TaskOperationEntity>

    @Query("SELECT * FROM task_operations WHERE operation_id LIKE :prefix || '%'")
    suspend fun listByOperationIdPrefix(prefix: String): List<TaskOperationEntity>
}

@Dao
interface TaskEventDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(event: TaskEventEntity): Long

    @Query("SELECT * FROM task_events WHERE task_id = :taskId ORDER BY recorded_at_millis ASC, event_id ASC")
    suspend fun listByTask(taskId: String): List<TaskEventEntity>
}

@Dao
interface TaskRelationshipDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(relationship: TaskRelationshipEntity)

    @Query("SELECT * FROM task_relationships WHERE task_id = :taskId")
    suspend fun listByTask(taskId: String): List<TaskRelationshipEntity>

    @Query("SELECT * FROM task_relationships WHERE task_id = :taskId AND relationship_type = :type")
    suspend fun listByTaskAndType(taskId: String, type: String): List<TaskRelationshipEntity>

    @Query("SELECT * FROM task_relationships WHERE relationship_type = 'requires' AND related_task_id = :requiredTaskId")
    suspend fun listDependentsOf(requiredTaskId: String): List<TaskRelationshipEntity>
}

@Dao
interface ProvisionedTaskDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ProvisionedTaskEntity)

    @Query("SELECT * FROM provisioned_tasks WHERE task_id = :taskId LIMIT 1")
    suspend fun getById(taskId: String): ProvisionedTaskEntity?

    @Query("SELECT * FROM provisioned_tasks ORDER BY updated_at_millis DESC")
    suspend fun listAll(): List<ProvisionedTaskEntity>

    @Query("DELETE FROM provisioned_tasks WHERE task_id = :taskId")
    suspend fun deleteById(taskId: String)
}

/** Append-only access to the audit ledger. There is deliberately no update and no delete. */
@Dao
interface AuditLedgerDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(row: AuditLedgerEntity): Long

    @Query("SELECT * FROM audit_ledger WHERE subject_id = :subjectId ORDER BY ledger_seq ASC")
    suspend fun listBySubject(subjectId: String): List<AuditLedgerEntity>

    /** The hash of the newest row of [subjectId], or null when it has none. */
    @Query("SELECT hash FROM audit_ledger WHERE subject_id = :subjectId ORDER BY ledger_seq DESC LIMIT 1")
    suspend fun lastHash(subjectId: String): String?
}
