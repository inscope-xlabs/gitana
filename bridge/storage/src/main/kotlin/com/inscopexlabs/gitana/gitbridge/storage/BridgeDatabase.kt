package com.inscopexlabs.gitana.gitbridge.storage

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.inscopexlabs.gitana.gitbridge.storage.audit.AuditDao
import com.inscopexlabs.gitana.gitbridge.storage.audit.AuditEntity
import com.inscopexlabs.gitana.gitbridge.storage.request.RequestRecordDao
import com.inscopexlabs.gitana.gitbridge.storage.request.RequestRecordEntity

/**
 * Metadata-only Room database for request lifecycle records and audit history (`RTB-07`).
 *
 * Intentionally omits any destructive migration fallback so unrecognized schemas or corrupt
 * migrations fail closed rather than silently resetting persisted state.
 *
 * Standard 2 – Stage 4: Main-thread queries are prohibited (`allowMainThreadQueries()` removed,
 *                       `IR-014`); all request and audit DAOs run asynchronously via `suspend`
 *                       and injected IO dispatchers (`RoomRequestStore`, `RoomAuditSink`).
 * Standard 2 – Stage 5: Opened with an explicit context and database name so unit/Robolectric
 *                       tests isolate databases cleanly.
 */
@Database(
    entities = [
        RequestRecordEntity::class,
        AuditEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class BridgeDatabase : RoomDatabase() {
    abstract fun requestRecordDao(): RequestRecordDao
    abstract fun auditDao(): AuditDao

    companion object {
        const val DEFAULT_DB_NAME: String = "gitbridge_metadata.db"

        /**
         * Schema v1 -> v2 upgrade adding bounded metadata columns (`branch`, `owner`, `terminalError*`)
         * and the `(state, updatedAtMillis)` index on `request_records`.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE request_records ADD COLUMN branch TEXT")
                db.execSQL("ALTER TABLE request_records ADD COLUMN owner TEXT")
                db.execSQL("ALTER TABLE request_records ADD COLUMN terminalErrorCode TEXT")
                db.execSQL("ALTER TABLE request_records ADD COLUMN terminalErrorCategory TEXT")
                db.execSQL("ALTER TABLE request_records ADD COLUMN terminalErrorHttpStatus INTEGER")
                db.execSQL("ALTER TABLE request_records ADD COLUMN terminalErrorRetryable INTEGER")
                db.execSQL("ALTER TABLE request_records ADD COLUMN terminalErrorExecutionState TEXT")
                db.execSQL("ALTER TABLE request_records ADD COLUMN terminalErrorMessage TEXT")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_request_records_state_updatedAtMillis " +
                        "ON request_records (state, updatedAtMillis)",
                )
            }
        }

        fun open(
            context: Context,
            name: String = DEFAULT_DB_NAME,
        ): BridgeDatabase = Room.databaseBuilder(
            context.applicationContext,
            BridgeDatabase::class.java,
            name,
        )
            .addMigrations(MIGRATION_1_2)
            .build()
    }
}
