package com.inscopexlabs.gitana.gitbridge.storage.request

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * Room DAO for bounded request lifecycle metadata (`RTB-07`, `RTB-D26`).
 */
@Dao
interface RequestRecordDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertIfAbsent(entity: RequestRecordEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: RequestRecordEntity)

    @Query("SELECT * FROM request_records WHERE requestId = :requestId")
    fun findById(requestId: String): RequestRecordEntity?

    @Query(
        """
        UPDATE request_records
        SET state = :nextState,
            updatedAtMillis = :updatedAtMillis,
            completedAtMillis = COALESCE(:completedAtMillis, completedAtMillis),
            terminalErrorCode = COALESCE(:terminalErrorCode, terminalErrorCode),
            terminalErrorCategory = COALESCE(:terminalErrorCategory, terminalErrorCategory),
            terminalErrorHttpStatus = COALESCE(:terminalErrorHttpStatus, terminalErrorHttpStatus),
            terminalErrorRetryable = COALESCE(:terminalErrorRetryable, terminalErrorRetryable),
            terminalErrorExecutionState = COALESCE(:terminalErrorExecutionState, terminalErrorExecutionState),
            terminalErrorMessage = COALESCE(:terminalErrorMessage, terminalErrorMessage)
        WHERE requestId = :requestId AND state = :expectedState
        """,
    )
    fun compareAndSetStateRow(
        requestId: String,
        expectedState: String,
        nextState: String,
        updatedAtMillis: Long,
        completedAtMillis: Long?,
        terminalErrorCode: String?,
        terminalErrorCategory: String?,
        terminalErrorHttpStatus: Int?,
        terminalErrorRetryable: Boolean?,
        terminalErrorExecutionState: String?,
        terminalErrorMessage: String?,
    ): Int

    @Query("DELETE FROM request_records WHERE state IN (:terminalStates) AND updatedAtMillis <= :olderThanMillis")
    fun deleteExpiredTerminal(terminalStates: List<String>, olderThanMillis: Long): Int

    @Query("DELETE FROM request_records WHERE requestId = :requestId")
    fun deleteById(requestId: String): Int

    @Query("SELECT * FROM request_records WHERE owner = :owner AND state IN (:states)")
    fun findByOwnerAndStates(owner: String, states: List<String>): List<RequestRecordEntity>

    @Query("SELECT * FROM request_records ORDER BY updatedAtMillis DESC")
    fun listAll(): List<RequestRecordEntity>
}
