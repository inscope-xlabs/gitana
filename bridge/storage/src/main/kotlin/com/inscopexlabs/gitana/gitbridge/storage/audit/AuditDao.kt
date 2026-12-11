package com.inscopexlabs.gitana.gitbridge.storage.audit

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

/**
 * Room DAO for audit history, including bounded listing, retention pruning, and clear (spec 11).
 *
 * Standard 2 – Stage 4: all DAO operations are suspending so Room executes them off the main thread.
 */
@Dao
interface AuditDao {

    @Insert
    suspend fun insert(entity: AuditEntity): Long

    @Query("SELECT * FROM audit_events ORDER BY timestampMillis DESC, id DESC LIMIT :limit")
    suspend fun listRecent(limit: Int): List<AuditEntity>

    @Query("DELETE FROM audit_events WHERE timestampMillis <= :olderThanMillis")
    suspend fun pruneOlderThan(olderThanMillis: Long): Int

    /** A read that touches no row, to ask whether the table can be reached now. */
    @Query("SELECT 1")
    suspend fun probe(): Int

    @Query("DELETE FROM audit_events")
    suspend fun clearAll(): Int
}
