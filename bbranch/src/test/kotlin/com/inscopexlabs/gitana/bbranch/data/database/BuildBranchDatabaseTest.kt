package com.inscopexlabs.gitana.bbranch.data.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * P2.2: keys, indexes (via task-scoped queries), foreign-key cascade, migration harness.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BuildBranchDatabaseTest {

    private lateinit var db: BuildBranchDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = BuildBranchDatabase.buildInMemory(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun insertAndReadTaskById() = runBlocking {
        val task = sampleTask("task-a")
        db.taskDao().insert(task)
        assertEquals(task, db.taskDao().getById("task-a"))
    }

    @Test
    fun listActiveExcludesArchived() = runBlocking {
        db.taskDao().insert(sampleTask("task-a", archived = false))
        db.taskDao().insert(sampleTask("task-b", archived = true))
        val active = db.taskDao().listActive()
        assertEquals(1, active.size)
        assertEquals("task-a", active.single().taskId)
    }

    @Test
    fun listByPhaseIsTaskScopedFilter() = runBlocking {
        db.taskDao().insert(sampleTask("task-a", phase = "ACTIVE"))
        db.taskDao().insert(sampleTask("task-b", phase = "COMPLETE"))
        assertEquals(listOf("task-a"), db.taskDao().listByPhase("ACTIVE").map { it.taskId })
    }

    @Test
    fun childRowsCarryTaskIdAndQueriesAreScoped() = runBlocking {
        db.taskDao().insert(sampleTask("task-a"))
        db.taskDao().insert(sampleTask("task-b"))
        db.executionAttemptDao().insert(
            ExecutionAttemptEntity(
                taskId = "task-a",
                attemptId = "att-1",
                attemptNumber = 1,
                state = "OPEN",
                contractRevision = 1,
                contractDigest = "d".repeat(64),
                issueBaseSha = null,
                assuranceLevel = null,
                createdAtMillis = 1L,
                updatedAtMillis = 1L,
            ),
        )
        db.executionAttemptDao().insert(
            ExecutionAttemptEntity(
                taskId = "task-b",
                attemptId = "att-2",
                attemptNumber = 1,
                state = "OPEN",
                contractRevision = 1,
                contractDigest = "e".repeat(64),
                issueBaseSha = null,
                assuranceLevel = null,
                createdAtMillis = 1L,
                updatedAtMillis = 1L,
            ),
        )
        assertEquals(1, db.executionAttemptDao().listByTask("task-a").size)
        assertEquals("att-1", db.executionAttemptDao().listByTask("task-a").single().attemptId)
    }

    @Test
    fun contractRevisionUniqueDigestAndTaskScope() = runBlocking {
        db.taskDao().insert(sampleTask("task-a"))
        val bytes = "{}".toByteArray()
        db.contractRevisionDao().insert(
            ContractRevisionEntity(
                taskId = "task-a",
                revision = 1,
                digest = "a".repeat(64),
                canonicalBytes = bytes,
                frozen = true,
                wireVersion = "1.3",
                createdAtMillis = 1L,
            ),
        )
        assertEquals(1, db.contractRevisionDao().listByTask("task-a").size)
        assertEquals("a".repeat(64), db.contractRevisionDao().getByDigest("a".repeat(64))!!.digest)
    }

    @Test
    fun deletingTaskCascadesChildren() = runBlocking {
        db.taskDao().insert(sampleTask("task-a"))
        db.taskEventDao().insert(
            TaskEventEntity(
                taskId = "task-a",
                kind = "created",
                payloadJson = "{}",
                recordedAtMillis = 1L,
            ),
        )
        db.taskOperationDao().insert(
            TaskOperationEntity(
                taskId = "task-a",
                operationId = "op-1",
                operationType = "create_branch",
                state = "SUCCEEDED",
                intentAtMillis = 1L,
                outcomeAtMillis = 2L,
                detail = null,
            ),
        )
        db.taskDao().deleteById("task-a")
        assertNull(db.taskDao().getById("task-a"))
        assertTrue(db.taskEventDao().listByTask("task-a").isEmpty())
        assertTrue(db.taskOperationDao().listByTask("task-a").isEmpty())
    }

    @Test
    fun requiresRelationshipQueryable() = runBlocking {
        db.taskDao().insert(sampleTask("task-parent"))
        db.taskDao().insert(sampleTask("task-child"))
        db.taskRelationshipDao().insert(
            TaskRelationshipEntity(
                taskId = "task-child",
                relationshipType = "requires",
                relatedTaskId = "task-parent",
            ),
        )
        val deps = db.taskRelationshipDao().listByTaskAndType("task-child", "requires")
        assertEquals(1, deps.size)
        assertEquals("task-parent", deps.single().relatedTaskId)
        assertEquals(1, db.taskRelationshipDao().listDependentsOf("task-parent").size)
    }

    @Test
    fun migrationHarness_openVersion3FromEmpty() {
        // Replaces migrationHarness_openVersion1FromEmpty: building the database now opens schema v2
        // with explicit migrations registered and no destructive fallback.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val disk = Room.databaseBuilder(context, BuildBranchDatabase::class.java, "p22-harness-v3.db")
            .addMigrations(BuildBranchDatabase.MIGRATION_1_2, BuildBranchDatabase.MIGRATION_2_3)
            .build()
        try {
            assertEquals(3, disk.openHelper.readableDatabase.version)
        } finally {
            disk.close()
            context.deleteDatabase("p22-harness-v3.db")
        }
    }

    @Test
    fun migration_1_to_2_preservesExistingTasksAndAddsRecordVersionAndProvisionedTasks() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration-1-to-2.db"
        context.deleteDatabase(dbName)

        // Create a genuine schema v1 database using the exported 1.json SQL, then seed a v1 task row.
        val schemaV1File = java.io.File("schemas/com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase/1.json")
            .takeIf { it.exists() }
            ?: java.io.File("bbranch/schemas/com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase/1.json")
        val schemaRoot = com.inscopexlabs.gitana.bbranch.contract.Json.parse(schemaV1File.readText())
            as com.inscopexlabs.gitana.bbranch.contract.JsonValue.Obj
        val databaseObj = schemaRoot.fields["database"] as com.inscopexlabs.gitana.bbranch.contract.JsonValue.Obj
        val entities = databaseObj.fields["entities"] as com.inscopexlabs.gitana.bbranch.contract.JsonValue.Arr

        context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null).use { rawDb ->
            entities.items.forEach { entry ->
                val entityObj = entry as com.inscopexlabs.gitana.bbranch.contract.JsonValue.Obj
                val tableName = (entityObj.fields["tableName"] as com.inscopexlabs.gitana.bbranch.contract.JsonValue.Text).value
                val createSql = (entityObj.fields["createSql"] as com.inscopexlabs.gitana.bbranch.contract.JsonValue.Text).value
                    .replace("\${TABLE_NAME}", tableName)
                rawDb.execSQL(createSql)
                val indices = entityObj.fields["indices"] as? com.inscopexlabs.gitana.bbranch.contract.JsonValue.Arr
                indices?.items?.forEach { idxEntry ->
                    val idxObj = idxEntry as com.inscopexlabs.gitana.bbranch.contract.JsonValue.Obj
                    val idxSql = (idxObj.fields["createSql"] as com.inscopexlabs.gitana.bbranch.contract.JsonValue.Text).value
                        .replace("\${TABLE_NAME}", tableName)
                    rawDb.execSQL(idxSql)
                }
            }
            rawDb.execSQL(
                """
                INSERT INTO `tasks` (`task_id`, `profile`, `title`, `repository_id`, `repository_slug`, `base_sha`, `phase`, `archived`, `created_at_millis`, `updated_at_millis`)
                VALUES ('task-v1', 'single_branch', 'Existing v1 task', NULL, 'acme/repo', '0123456789abcdef0123456789abcdef01234567', 'ACTIVE', 0, 1000, 2000)
                """.trimIndent(),
            )
            rawDb.version = 1
        }

        val migrated = Room.databaseBuilder(context, BuildBranchDatabase::class.java, dbName)
            .addMigrations(BuildBranchDatabase.MIGRATION_1_2, BuildBranchDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()
        try {
            assertEquals(3, migrated.openHelper.readableDatabase.version)
            val preserved = migrated.taskDao().getById("task-v1")!!
            assertEquals("Existing v1 task", preserved.title)
            assertEquals("ACTIVE", preserved.phase)
            assertEquals(1L, preserved.recordVersion)

            migrated.provisionedTaskDao().upsert(
                ProvisionedTaskEntity(
                    taskId = "task-v1",
                    executionId = "exec-1",
                    repository = "acme/repo",
                    branch = "bbranch/task-v1",
                    title = "Existing v1 task",
                    baseCommitSha = preserved.baseSha,
                    branchHeadSha = preserved.baseSha,
                    templateRevision = "1",
                    contractDigest = "d".repeat(64),
                    writtenPathsJson = "[]",
                    deliverablesJson = "[]",
                    prompt = "handoff",
                    provisioningState = "PROVISIONED",
                    failure = null,
                    frozenContractJson = null,
                    selectedTransport = null,
                    deliveryText = "",
                    patchText = "",
                    patchInputMethod = "PASTE",
                    patchAttempt = 0,
                    commitSha = "",
                    uploadedBy = "",
                    attestationJson = null,
                    archiveLocation = null,
                    archiveManifestJson = null,
                    executionState = "READY",
                    deliveryState = "PENDING",
                    repositoryState = "BRANCH_CREATED",
                    patchStatus = "NOT_RECEIVED",
                    lastPatchMetadataJson = null,
                    patchAuditEventsJson = "[]",
                    stagedPatchFilesJson = "[]",
                    updatedAtMillis = 2_000L,
                ),
            )
            assertEquals("handoff", migrated.provisionedTaskDao().getById("task-v1")?.prompt)
        } finally {
            migrated.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun missingMigrationFailsClosed() {
        // A stored version with no migration path must fail to open, never wipe the data.
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.openOrCreateDatabase(BuildBranchDatabase.NAME, Context.MODE_PRIVATE, null)
            .use { it.version = 4 }
        val disk = BuildBranchDatabase.build(context)
        try {
            assertThrows(IllegalStateException::class.java) { disk.openHelper.readableDatabase }
        } finally {
            disk.close()
            context.deleteDatabase(BuildBranchDatabase.NAME)
        }
    }

    private fun sampleTask(
        taskId: String,
        phase: String = "ACTIVE",
        archived: Boolean = false,
    ): TaskEntity = TaskEntity(
        taskId = taskId,
        profile = "single_branch",
        title = "Title $taskId",
        repositoryId = null,
        repositorySlug = "owner/repo",
        baseSha = "0123456789abcdef0123456789abcdef01234567",
        phase = phase,
        archived = archived,
        createdAtMillis = 1_000L,
        updatedAtMillis = 2_000L,
    )
}
