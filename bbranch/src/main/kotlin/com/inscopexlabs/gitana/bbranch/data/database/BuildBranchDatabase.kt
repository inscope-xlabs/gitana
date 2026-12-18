package com.inscopexlabs.gitana.bbranch.data.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.string

/**
 * Room database for Build Branch orchestration state (P2.2, PER-1, §9.2).
 *
 * Schema is exported under `bbranch/schemas/` for migration review.
 * There is no destructive fallback migration.
 * Version starts at 1; raise only with an explicit [Migration].
 * Version 3 adds the append-only `audit_ledger` table.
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
        AuditLedgerEntity::class,
    ],
    version = 3,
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
    abstract fun auditLedgerDao(): AuditLedgerDao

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

        /**
         * The triggers that make `audit_ledger` append-only. Room does not manage triggers, so they
         * are created by [MIGRATION_2_3] for an existing database and by [LEDGER_TRIGGERS_CALLBACK]
         * for a new one. A purge or retention job must drop them explicitly first.
         */
        val LEDGER_TRIGGERS_SQL: List<String> = listOf(
            """
            CREATE TRIGGER IF NOT EXISTS `audit_ledger_no_update` BEFORE UPDATE ON `audit_ledger`
            BEGIN SELECT RAISE(ABORT, 'audit_ledger is append-only'); END
            """.trimIndent(),
            """
            CREATE TRIGGER IF NOT EXISTS `audit_ledger_no_delete` BEFORE DELETE ON `audit_ledger`
            BEGIN SELECT RAISE(ABORT, 'audit_ledger is append-only'); END
            """.trimIndent(),
        )

        /** Creates the append-only triggers when the database file is created. */
        val LEDGER_TRIGGERS_CALLBACK: RoomDatabase.Callback = object : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                LEDGER_TRIGGERS_SQL.forEach(db::execSQL)
            }
        }

        /**
         * Explicit migration from schema v2 to v3 (audit ledger): creates `audit_ledger` with its
         * append-only triggers, and copies the entries that the proof of concept stored as
         * `ledger` rows of `task_events`. The old rows are left in place, so nothing is lost if the
         * copy is wrong; the ledger reader ignores them.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `audit_ledger` (" +
                        "`ledger_seq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`subject_id` TEXT NOT NULL, " +
                        "`recorded_at_millis` INTEGER NOT NULL, " +
                        "`category` TEXT NOT NULL, " +
                        "`event` TEXT NOT NULL, " +
                        "`actor` TEXT NOT NULL, " +
                        "`summary` TEXT NOT NULL, " +
                        "`detail` TEXT, " +
                        "`prev_hash` TEXT, " +
                        "`hash` TEXT NOT NULL)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_audit_ledger_subject_id_ledger_seq` " +
                        "ON `audit_ledger` (`subject_id`, `ledger_seq`)",
                )
                copyProofOfConceptLedgerRows(db)
                LEDGER_TRIGGERS_SQL.forEach(db::execSQL)
            }
        }

        private fun copyProofOfConceptLedgerRows(db: SupportSQLiteDatabase) {
            db.query(
                "SELECT `task_id`, `payload_json`, `recorded_at_millis` FROM `task_events` " +
                    "WHERE `kind` = 'ledger' ORDER BY `event_id` ASC",
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val payload = runCatching { Json.parse(cursor.getString(1)).asObject() }.getOrNull() ?: continue
                    val hash = payload.string("hash") ?: continue
                    db.execSQL(
                        "INSERT INTO `audit_ledger` (`subject_id`, `recorded_at_millis`, `category`, `event`, " +
                            "`actor`, `summary`, `detail`, `prev_hash`, `hash`) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        arrayOf<Any?>(
                            cursor.getString(0),
                            cursor.getLong(2),
                            payload.string("category") ?: "system",
                            payload.string("event") ?: "ledger",
                            payload.string("actor") ?: "system",
                            payload.string("summary") ?: "",
                            payload.string("detail"),
                            payload.string("prev_hash"),
                            hash,
                        ),
                    )
                }
            }
        }

        fun build(context: Context): BuildBranchDatabase =
            Room.databaseBuilder(context.applicationContext, BuildBranchDatabase::class.java, NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .addCallback(LEDGER_TRIGGERS_CALLBACK)
                .build()

        /** In-memory database for unit tests and the migration harness. */
        fun buildInMemory(context: Context): BuildBranchDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, BuildBranchDatabase::class.java)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .addCallback(LEDGER_TRIGGERS_CALLBACK)
                .allowMainThreadQueries()
                .build()
    }
}
