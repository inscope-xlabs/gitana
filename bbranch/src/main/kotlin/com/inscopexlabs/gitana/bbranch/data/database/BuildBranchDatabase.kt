package com.inscopexlabs.gitana.bbranch.data.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Room database for Build Branch orchestration state (P2.2, PER-1, §9.2).
 *
 * Schema is exported under `bbranch/schemas/` for migration review.
 * There is no destructive fallback migration.
 * Version starts at 1; raise only with an explicit [Migration].
 */
@Database(
    entities = [
        TaskEntity::class,
        ContractRevisionEntity::class,
        ExecutionAttemptEntity::class,
        TaskBranchEntity::class,
        ArtifactEntity::class,
        ValidationRecordEntity::class,
        SignOffEntity::class,
        TransferRecordEntity::class,
        DeliveryRecordEntity::class,
        TaskOperationEntity::class,
        TaskEventEntity::class,
        TaskRelationshipEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class BuildBranchDatabase : RoomDatabase() {
    abstract fun taskDao(): TaskDao
    abstract fun contractRevisionDao(): ContractRevisionDao
    abstract fun executionAttemptDao(): ExecutionAttemptDao
    abstract fun taskBranchDao(): TaskBranchDao
    abstract fun artifactDao(): ArtifactDao
    abstract fun validationRecordDao(): ValidationRecordDao
    abstract fun signOffDao(): SignOffDao
    abstract fun transferRecordDao(): TransferRecordDao
    abstract fun deliveryRecordDao(): DeliveryRecordDao
    abstract fun taskOperationDao(): TaskOperationDao
    abstract fun taskEventDao(): TaskEventDao
    abstract fun taskRelationshipDao(): TaskRelationshipDao

    companion object {
        const val NAME: String = "build_branch.db"

        fun build(context: Context): BuildBranchDatabase =
            Room.databaseBuilder(context.applicationContext, BuildBranchDatabase::class.java, NAME)
                .fallbackToDestructiveMigration(false)
                .build()

        /** In-memory database for unit tests and the migration harness. */
        fun buildInMemory(context: Context): BuildBranchDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, BuildBranchDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }
}
