package com.inscopexlabs.gitana.bbranch.data.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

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
        ProvisionedTaskEntity::class,
    ],
    version = 2,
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
    abstract fun provisionedTaskDao(): ProvisionedTaskDao

    companion object {
        const val NAME: String = "build_branch.db"

        /**
         * Explicit migration from schema v1 to v2 (workflow merge Stage 1 / PIR-003):
         * adds optimistic-concurrency `record_version` on `tasks` and creates `provisioned_tasks`.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `tasks` ADD COLUMN `record_version` INTEGER NOT NULL DEFAULT 1",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `provisioned_tasks` (
                        `task_id` TEXT NOT NULL,
                        `execution_id` TEXT NOT NULL,
                        `repository` TEXT NOT NULL,
                        `branch` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `base_commit_sha` TEXT NOT NULL,
                        `branch_head_sha` TEXT NOT NULL,
                        `template_revision` TEXT NOT NULL,
                        `contract_digest` TEXT NOT NULL,
                        `written_paths_json` TEXT NOT NULL,
                        `deliverables_json` TEXT NOT NULL,
                        `prompt` TEXT NOT NULL,
                        `provisioning_state` TEXT NOT NULL,
                        `failure` TEXT,
                        `frozen_contract_json` TEXT,
                        `selected_transport` TEXT,
                        `delivery_text` TEXT NOT NULL,
                        `patch_text` TEXT NOT NULL,
                        `patch_input_method` TEXT NOT NULL,
                        `patch_attempt` INTEGER NOT NULL,
                        `commit_sha` TEXT NOT NULL,
                        `uploaded_by` TEXT NOT NULL,
                        `attestation_json` TEXT,
                        `archive_location` TEXT,
                        `archive_manifest_json` TEXT,
                        `execution_state` TEXT NOT NULL,
                        `delivery_state` TEXT NOT NULL,
                        `repository_state` TEXT NOT NULL,
                        `patch_status` TEXT NOT NULL,
                        `last_patch_metadata_json` TEXT,
                        `patch_audit_events_json` TEXT NOT NULL,
                        `staged_patch_files_json` TEXT NOT NULL,
                        `updated_at_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`task_id`),
                        FOREIGN KEY(`task_id`) REFERENCES `tasks`(`task_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
            }
        }

        fun build(context: Context): BuildBranchDatabase =
            Room.databaseBuilder(context.applicationContext, BuildBranchDatabase::class.java, NAME)
                .addMigrations(MIGRATION_1_2)
                .build()

        /** In-memory database for unit tests and the migration harness. */
        fun buildInMemory(context: Context): BuildBranchDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, BuildBranchDatabase::class.java)
                .addMigrations(MIGRATION_1_2)
                .allowMainThreadQueries()
                .build()
    }
}
