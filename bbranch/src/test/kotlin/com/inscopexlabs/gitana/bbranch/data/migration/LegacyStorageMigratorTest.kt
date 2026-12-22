package com.inscopexlabs.gitana.bbranch.data.migration

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.delivery.ArtifactManifest
import com.inscopexlabs.gitana.bbranch.delivery.ArtifactManifestEntry
import com.inscopexlabs.gitana.bbranch.delivery.VerifiedArchive
import com.inscopexlabs.gitana.bbranch.ledger.RoomAuditLedger
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.model.RepositoryState
import com.inscopexlabs.gitana.bbranch.model.StoredArtifact
import com.inscopexlabs.gitana.bbranch.provision.OperationIntent
import com.inscopexlabs.gitana.bbranch.provision.OperationType
import com.inscopexlabs.gitana.bbranch.setup.AgentCapability
import com.inscopexlabs.gitana.bbranch.setup.FileTaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.setup.PublishedContract
import com.inscopexlabs.gitana.bbranch.setup.SetupStep
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft
import com.inscopexlabs.gitana.bbranch.storage.FileArtifactStore
import com.inscopexlabs.gitana.bbranch.storage.FileTaskRecordStore
import com.inscopexlabs.gitana.bbranch.v31.contract.DossierFileRef
import com.inscopexlabs.gitana.bbranch.v31.records.FileTrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * P2.6 tests for [LegacyStorageMigrator] (`MIG-1`..`MIG-5`, `ADD-002`, `PIR-009`, `PIR-022`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LegacyStorageMigratorTest {

    @Test
    fun reimportDoesNotOverwriteATaskThatChangedAfterItWasStored() = runBlocking {
        FileTaskRecordStore(rootDir).saveTask(
            BuildBranchTask(
                taskId = "poc-advanced",
                executionId = "exec-advanced",
                repository = RepositoryRef("octo", "poc-repo"),
                branch = "bbranch/poc-advanced",
                title = "Advanced Task",
                objective = "Generate deliverable",
                outputFileName = "out.md",
                baseCommitSha = "1".repeat(40),
                lifecycle = BuildBranchLifecycle.WAITING_FOR_AGENT,
                repositoryState = RepositoryState.BRANCH_CREATED,
                deliveryState = DeliveryState.PENDING,
                contractDigest = "a".repeat(64),
                createdAtMillis = 10_000L,
            ),
        )
        val migrator = LegacyStorageMigrator(rootDir, db, clock = { nowMillis })
        migrator.migrate()
        val imported = db.taskDao().getById("poc-advanced")!!
        db.taskDao().update(imported.copy(phase = "COMPLETE", recordVersion = 5L))

        migrator.migrate(forceReimport = true)

        assertEquals("COMPLETE", db.taskDao().getById("poc-advanced")?.phase)
        assertTrue(db.deliveryRecordDao().listByTask("poc-advanced").size == 1)
    }

    private lateinit var db: BuildBranchDatabase
    private lateinit var rootDir: File
    private var nowMillis = 100_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = BuildBranchDatabase.buildInMemory(context)
        rootDir = kotlin.io.path.createTempDirectory("bbranch-p26-migrator").toFile()
    }

    @After
    fun tearDown() {
        db.close()
        rootDir.deleteRecursively()
    }

    @Test
    fun fullNonDestructiveMigrationCoversEveryInventorySourceWithoutMutatingLegacyBytes() = runBlocking {
        // 1. PoC COMPLETE task with verified attempt-scoped artifact & archive + stray .tmp
        val pocTask = BuildBranchTask(
            taskId = "poc-1",
            executionId = "exec-1",
            repository = RepositoryRef("octo", "poc-repo"),
            branch = "bbranch/poc-1",
            title = "PoC Delivered Task",
            objective = "Generate deliverable",
            outputFileName = "out.md",
            baseCommitSha = "1".repeat(40),
            lifecycle = BuildBranchLifecycle.COMPLETE,
            repositoryState = RepositoryState.BRANCH_DELETED,
            deliveryState = DeliveryState.DELIVERED,
            contractDigest = "a".repeat(64),
            createdAtMillis = 10_000L,
        )
        FileTaskRecordStore(rootDir).saveTask(pocTask)
        val outBytes = "# Delivered\n".toByteArray(Charsets.UTF_8)
        val storedArtifact = FileArtifactStore(rootDir, clock = { 12_000L })
            .save("poc-1", "exec-1", "out.md", outBytes)
        FileTaskRecordStore(rootDir).saveArtifact(storedArtifact)
        File(File(File(rootDir, "poc-1"), "exec-1"), "partial.tmp").writeText("ignored-tmp")
        VerifiedArchive(rootDir).archive(
            taskId = "poc-1",
            attemptId = "exec-1",
            executionId = "exec-1",
            files = mapOf("out.md" to outBytes),
            mediaTypes = mapOf("out.md" to "text/markdown"),
            validation = mapOf("out.md" to "passed"),
        )

        // 2. Guided Setup: unpublished draft + BTC 1.1 published contract (non-canonical formatting preserved verbatim)
        val draftStore = FileTaskSetupDraftStore(rootDir)
        draftStore.save(
            TaskSetupDraft(
                id = "draft-unpublished",
                repository = "octo/draft-repo",
                title = "Unpublished Draft",
                step = SetupStep.DELIVERABLES,
                updatedAtMillis = 20_000L,
            ),
        )

        val btc11RawJson = """{  "contract": { "version": "1.1", "task_id": "guided-1" }, "extra_legacy": true }"""
        val btc11Digest = sha256Hex(btc11RawJson.toByteArray(Charsets.UTF_8))
        draftStore.save(
            TaskSetupDraft(
                id = "guided-1",
                repository = "octo/guided-repo",
                title = "Guided Legacy 1.1",
                capability = AgentCapability.PATCH_ONLY,
                publishedDigest = btc11Digest,
                step = SetupStep.REVIEW,
                updatedAtMillis = 30_000L,
            ),
        )
        writePublishedContractFile(
            PublishedContract(
                taskId = "guided-1",
                repository = "octo/guided-repo",
                branch = "bbranch/guided-1",
                title = "Guided Legacy 1.1",
                contractJson = btc11RawJson,
                digest = btc11Digest,
                publishedAtMillis = 31_000L,
            ),
        )

        // 3. Operations journal: verified branch create + CANDIDATE-only patch + pending intent
        val opsDir = File(rootDir, "operations").apply { mkdirs() }
        File(opsDir, "create-task-guided-1.done").writeText(
            "COMMITTED: created branch bbranch/guided-1 from ${"2".repeat(40)} for guided-1",
        )
        File(opsDir, "patch-commit-guided-1-deadbeef.done").writeText("CANDIDATE:cafebabe")
        writeIntentFile(
            File(opsDir, "commit-poc-1-cleanup.intent"),
            OperationIntent("commit-poc-1-cleanup", "poc-1", OperationType.COMMIT, "octo/poc-repo", "bbranch/poc-1", "1".repeat(40), 15_000L),
        )

        // 4. v3.1 trusted records + valid operators.json
        val v31Dir = File(rootDir, "v31").apply { mkdirs() }
        File(v31Dir, "operators.json").writeText("""{"operators":[]}""")
        val trustedStore = FileTrustedRecordStore(File(v31Dir, "trusted-records.jsonl"))
        trustedStore.append(
            TaskBaselineRecord.KIND,
            sampleBaselineRecord(
                taskId = "dossier-1",
                repository = "octo/v31-repo",
                state = "active",
            ).toJson(),
            "2026-12-14T08:00:00Z",
        )

        // 5. Untouched sibling directories (templates/, repositories/)
        File(rootDir, "templates").apply { mkdirs() }.let { File(it, "template.json").writeText("{}") }
        File(rootDir, "repositories").apply { mkdirs() }.let { File(it, "recent.json").writeText("[\"octo/poc-repo\"]") }

        val beforeSnapshot = snapshotLegacyFiles(rootDir)

        val migrator = LegacyStorageMigrator(rootDir, db, clock = { nowMillis })
        val report = migrator.migrate()

        val afterSnapshot = snapshotLegacyFiles(rootDir)
        assertEquals("Legacy files must remain byte-for-byte unchanged (MIG-5)", beforeSnapshot, afterSnapshot)

        assertFalse(report.skippedAlreadyMigrated)
        assertTrue(report.completionMarkerWritten)
        assertTrue(migrator.hasCompletedMarker())

        // Verify PoC task imported COMPLETE with verified artifact & archive + pending intent
        val pocRow = db.taskDao().getById("poc-1")
        assertNotNull(pocRow)
        assertEquals("COMPLETE", pocRow!!.phase)
        assertEquals("single_branch", pocRow.profile)
        assertEquals("DELETED", db.taskBranchDao().get("poc-1", "task")?.ownershipState)
        // No validation or sign-off record exists in the legacy store, so the attempt is only SUBMITTED (§14.2, ATT-5).
        assertEquals("SUBMITTED", db.executionAttemptDao().get("poc-1", "exec-1")?.state)
        // The journal shows that the branch of guided-1 was created, so it is owned.
        assertEquals("OWNED", db.taskBranchDao().get("guided-1", "task")?.ownershipState)
        assertEquals("DELIVERED", db.deliveryRecordDao().listByTask("poc-1").single().state)
        assertEquals(2, db.artifactDao().listByTask("poc-1").size) // collected + archived; .tmp excluded
        assertTrue(db.artifactDao().listByTask("poc-1").all { it.admissionStatus == "VERIFIED" })
        assertEquals("OUTCOME_UNKNOWN", db.taskOperationDao().getByOperationId("commit-poc-1-cleanup")?.state)

        // Verify Guided Setup draft & BTC 1.1 contract stored verbatim without re-serialising
        // ADD-016: a draft with no external step stays in its file and gets no Room task.
        assertEquals(null, db.taskDao().getById("draft-unpublished"))
        val guidedRow = db.taskDao().getById("guided-1")
        assertEquals("FROZEN", guidedRow?.phase) // held in FROZEN because CANDIDATE-only op is OUTCOME_UNKNOWN
        val rev = db.contractRevisionDao().get("guided-1", 1)!!
        assertEquals(btc11Digest, rev.digest)
        assertArrayEquals(btc11RawJson.toByteArray(Charsets.UTF_8), rev.canonicalBytes)
        assertEquals("1.1", rev.wireVersion)
        assertEquals(1, report.legacyReadOnlyContracts)
        assertEquals("SUCCEEDED", db.taskOperationDao().getByOperationId("create-task-guided-1")?.state)
        assertEquals("OUTCOME_UNKNOWN", db.taskOperationDao().getByOperationId("patch-commit-guided-1-deadbeef")?.state)

        // Verify v3.1 dossier projected cleanly
        assertEquals("dossier", db.taskDao().getById("dossier-1")?.profile)
        assertEquals("ACTIVE", db.taskDao().getById("dossier-1")?.phase)
    }

    @Test
    fun preP23FlatArtifactAndArchiveLayoutsAreVerifiedAndAttributed() = runBlocking {
        val pre23Task = BuildBranchTask(
            taskId = "poc-pre23",
            executionId = "exec-pre23",
            repository = RepositoryRef("octo", "legacy-repo"),
            branch = "bbranch/poc-pre23",
            title = "Pre-P2.3 Task",
            objective = "Legacy flat store",
            outputFileName = "notes.txt",
            baseCommitSha = "4".repeat(40),
            lifecycle = BuildBranchLifecycle.COMPLETE,
            repositoryState = RepositoryState.BRANCH_UPDATED,
            deliveryState = DeliveryState.NOT_REQUIRED,
            contractDigest = "c".repeat(64),
            createdAtMillis = 5_000L,
        )
        FileTaskRecordStore(rootDir).saveTask(pre23Task)

        val payloadBytes = "legacy-output".toByteArray(Charsets.UTF_8)
        val flatPayload = File(File(rootDir, "poc-pre23"), "notes.txt").apply {
            parentFile!!.mkdirs()
            writeBytes(payloadBytes)
        }
        val sha = sha256Hex(payloadBytes)
        // Legacy pre-P2.3 .record file missing attemptId=
        File(File(File(rootDir, "artifacts"), "poc-pre23"), "notes.txt.record").apply {
            parentFile!!.mkdirs()
            writeText(
                """
                taskId=poc-pre23
                fileName=notes.txt
                localPath=${flatPayload.absolutePath}
                sizeBytes=${payloadBytes.size}
                sha256=$sha
                collectedAtMillis=6000
                """.trimIndent() + "\n",
            )
        }
        // Legacy pre-P2.3 archive/<taskId>/manifest.json without <attemptId>/ subfolder
        val archiveDir = File(File(rootDir, "archive"), "poc-pre23").apply { mkdirs() }
        val archivedFile = File(File(archiveDir, "files"), "notes.txt").apply {
            parentFile!!.mkdirs()
            writeBytes(payloadBytes)
        }
        val manifest = ArtifactManifest.render(
            listOf(
                ArtifactManifestEntry(
                    artifactId = "art-pre23",
                    path = "notes.txt",
                    mediaType = "text/plain",
                    sizeBytes = payloadBytes.size.toLong(),
                    sha256 = sha,
                    executionId = "exec-pre23",
                    validation = "passed",
                    archiveLocation = archivedFile.absolutePath,
                    archiveStatus = "stored",
                ),
            ),
        )
        File(archiveDir, "manifest.json").writeText(manifest)

        val report = LegacyStorageMigrator(rootDir, db, clock = { nowMillis }).migrate()

        assertEquals(1, report.artifactsVerifiedAndImported)
        assertEquals(0, report.artifactsFlagged)
        assertEquals(1, report.archivesVerified)
        assertEquals("COMPLETE", db.taskDao().getById("poc-pre23")?.phase)
        assertEquals("exec-pre23", db.artifactDao().listByTask("poc-pre23").first().attemptId)
    }

    @Test
    fun repeatAndInterruptedMigrationsAreIdempotentWithZeroDuplicates() = runBlocking {
        FileTaskSetupDraftStore(rootDir).save(
            TaskSetupDraft(id = "task-idem", repository = "octo/r", title = "Idem", updatedAtMillis = 100L),
        )
        val contractJson = """{"contract":{"version":"1.3"}}"""
        writePublishedContractFile(
            PublishedContract(
                taskId = "task-idem",
                repository = "octo/r",
                branch = "bbranch/task-idem",
                title = "Idem",
                contractJson = contractJson,
                digest = sha256Hex(contractJson.toByteArray(Charsets.UTF_8)),
                publishedAtMillis = 200L,
            ),
        )
        File(rootDir, "operations").apply { mkdirs() }
            .let { File(it, "create-task-task-idem.done").writeText("the branch was created from abc") }

        val migrator = LegacyStorageMigrator(rootDir, db, clock = { nowMillis })
        val first = migrator.migrate()
        assertTrue(first.completionMarkerWritten)
        assertEquals(1, first.tasksImported)

        // Normal repeat immediately skips via completion marker.
        val second = migrator.migrate()
        assertTrue(second.skippedAlreadyMigrated)

        // Simulate interrupted migration where Room already holds rows from prior crash without marker.
        File(File(rootDir, "migration"), "migration-v1.done").delete()
        assertFalse(migrator.hasCompletedMarker())

        val recovered = migrator.migrate()
        assertFalse(recovered.skippedAlreadyMigrated)
        assertTrue(recovered.completionMarkerWritten)
        assertEquals(0, recovered.conflictsDetected)
        assertEquals(1, db.taskDao().listActive().size)
        assertEquals(1, db.contractRevisionDao().listByTask("task-idem").size)
        assertEquals(1, db.taskOperationDao().listByTask("task-idem").size)
        assertEquals(2, db.taskEventDao().listByTask("task-idem").size) // import + op, zero duplicates
    }

    @Test
    fun corruptMismatchedAndUnreferencedSourcesArePreservedFlaggedAndDoNotBlockSiblings() = runBlocking {
        // Complete PoC task WITHOUT archive -> must be held in COLLECTING with attention (§14.2).
        FileTaskRecordStore(rootDir).saveTask(
            BuildBranchTask(
                taskId = "poc-no-archive",
                executionId = "exec-9",
                repository = RepositoryRef("octo", "r"),
                branch = "bbranch/poc-no-archive",
                title = "No Archive",
                objective = "Obj",
                outputFileName = "out.txt",
                baseCommitSha = "5".repeat(40),
                lifecycle = BuildBranchLifecycle.COMPLETE,
                repositoryState = RepositoryState.BRANCH_UPDATED,
                deliveryState = DeliveryState.DELIVERED,
                contractDigest = "",
                createdAtMillis = 100L,
            ),
        )
        // Corrupt artifact payload (wrong sha256) + unreferenced orphan under <taskId>/
        val badPayload = File(File(rootDir, "poc-no-archive"), "exec-9/out.txt").apply {
            parentFile!!.mkdirs()
            writeText("tampered-content")
        }
        FileTaskRecordStore(rootDir).saveArtifact(
            StoredArtifact("poc-no-archive", "exec-9", "out.txt", badPayload.absolutePath, 16L, "0".repeat(64), 200L),
        )
        File(File(rootDir, "poc-no-archive"), "orphan.bin").writeText("orphan")

        // Corrupt draft + valid sibling draft
        val draftsDir = File(rootDir, "drafts").apply { mkdirs() }
        File(draftsDir, "corrupt.json").writeText("{not-json")
        FileTaskSetupDraftStore(rootDir).save(
            TaskSetupDraft(id = "valid-draft", repository = "octo/r", title = "Valid", updatedAtMillis = 300L),
        )

        // Contract with digest mismatch
        val contractBody = """{"contract":{"version":"1.2"}}"""
        writePublishedContractFile(
            PublishedContract(
                taskId = "valid-draft",
                repository = "octo/r",
                branch = "bbranch/valid-draft",
                title = "Valid",
                contractJson = contractBody,
                digest = "f".repeat(64), // wrong digest
                publishedAtMillis = 310L,
            ),
        )

        // Corrupt operator directory, truncated trusted-records tail, unrecognised .done & corrupt .intent
        val v31Dir = File(rootDir, "v31").apply { mkdirs() }
        File(v31Dir, "operators.json").writeText("{corrupt")
        val trFile = File(v31Dir, "trusted-records.jsonl")
        val trStore = FileTrustedRecordStore(trFile)
        trStore.append(
            TaskBaselineRecord.KIND,
            sampleBaselineRecord(taskId = "dossier-ok", repository = "octo/r", state = "active").toJson(),
            "2026-12-14T08:00:00Z",
        )
        trFile.appendText("{\"id\":\"truncated\",\"task_id\":\"dossier-ok\"\n")

        val opsDir = File(rootDir, "operations").apply { mkdirs() }
        File(opsDir, "create-task-valid-draft.done").writeText("unknown-status")
        File(opsDir, "broken.intent").writeText("CORRUPT")

        val before = snapshotLegacyFiles(rootDir)
        val report = LegacyStorageMigrator(rootDir, db, clock = { nowMillis }).migrate()
        assertEquals(before, snapshotLegacyFiles(rootDir))

        assertTrue(report.requiresOperatorAttention)
        // PIR-024: unreadable sources are preserved, so the marker is not written and the next run imports again.
        assertFalse(report.completionMarkerWritten)
        assertNotNull(report.completionDeferredReason)
        // PIR-023: no sign-off or validation record exists, so the attempt is SUBMITTED; the branch was updated by the app.
        assertEquals("SUBMITTED", db.executionAttemptDao().get("poc-no-archive", "exec-9")?.state)
        assertEquals("OWNED", db.taskBranchDao().get("poc-no-archive", "task")?.ownershipState)
        // PIR-024: a finding that names no task is kept in the ledger, and a repeat run adds nothing.
        val ledger = RoomAuditLedger(db.auditLedgerDao())
        val findings = ledger.entries("migration")
        assertTrue(findings.any { it.detail.orEmpty().contains("operators.json") })
        assertTrue(findings.all { it.summary.length <= 300 && (it.detail?.length ?: 0) <= 300 })
        LegacyStorageMigrator(rootDir, db, clock = { nowMillis }).migrate()
        assertEquals(findings.size, ledger.entries("migration").size)
        assertEquals("COLLECTING", db.taskDao().getById("poc-no-archive")?.phase)
        assertEquals("FAILED", db.deliveryRecordDao().listByTask("poc-no-archive").single().state)
        assertEquals(2, report.artifactsFlagged) // tampered .record + orphan unreferenced
        assertNotNull(db.taskDao().getById("valid-draft")) // corrupt sibling did not block import
        assertEquals("FROZEN", db.taskDao().getById("valid-draft")?.phase)
        assertArrayEquals(contractBody.toByteArray(Charsets.UTF_8), db.contractRevisionDao().get("valid-draft", 1)?.canonicalBytes)
        assertEquals(1, report.operationsFlaggedUnrecognized)
        assertTrue(report.preservedCorruptFiles.any { it.endsWith("corrupt.json") })
        assertTrue(report.preservedCorruptFiles.any { it.endsWith("valid-draft.json") })
        assertTrue(report.preservedCorruptFiles.any { it.endsWith("operators.json") })
        assertTrue(report.preservedCorruptFiles.any { it.endsWith("trusted-records.jsonl") })
        assertTrue(report.preservedCorruptFiles.any { it.endsWith("create-task-valid-draft.done") })
        assertTrue(report.preservedCorruptFiles.any { it.endsWith("broken.intent") })
    }

    @Test
    fun cleanupPendingFailedMappingAndTaskIdCollisionAreHandledExplicitly() = runBlocking {
        // 1. PoC task with FAILED lifecycle + BRANCH_CREATED (must import conservatively as ACTIVE, never ABORTED)
        // Also test task ID collision with an existing dossier task on a guided setup draft.
        val v31Store = FileTrustedRecordStore(File(File(rootDir, "v31"), "trusted-records.jsonl"))
        v31Store.append(
            TaskBaselineRecord.KIND,
            sampleBaselineRecord(taskId = "shared-id", repository = "octo/dossier", state = "active").toJson(),
            "2026-12-14T08:00:00Z",
        )
        FileTaskSetupDraftStore(rootDir).save(
            TaskSetupDraft(id = "shared-id", repository = "octo/guided", title = "Colliding Guided", updatedAtMillis = 500L),
        )
        FileTaskRecordStore(rootDir).saveTask(
            BuildBranchTask(
                taskId = "poc-failed",
                executionId = "exec-f",
                repository = RepositoryRef("octo", "r"),
                branch = "bbranch/poc-failed",
                title = "Failed PoC",
                objective = "Obj",
                outputFileName = "out.txt",
                baseCommitSha = "8".repeat(40),
                lifecycle = BuildBranchLifecycle.FAILED,
                repositoryState = RepositoryState.BRANCH_CREATED,
                deliveryState = DeliveryState.FAILED,
                contractDigest = "",
                createdAtMillis = 400L,
            ),
        )

        val report = LegacyStorageMigrator(rootDir, db, clock = { nowMillis }).migrate()

        assertEquals(1, report.conflictsDetected)
        assertTrue(report.issues.any { it.severity == MigrationSeverity.COLLISION_ATTENTION && it.taskId == "shared-id" })
        assertEquals("dossier", db.taskDao().getById("shared-id")?.profile)
        assertEquals("ACTIVE", db.taskDao().getById("poc-failed")?.phase)
        assertEquals("FAILED", db.executionAttemptDao().get("poc-failed", "exec-f")?.state)

        // 2. Verify CLEANUP_PENDING creates a pending delete_branch operation on fresh DB.
        val cleanRoot = kotlin.io.path.createTempDirectory("bbranch-p26-cleanup").toFile()
        val cleanDb = BuildBranchDatabase.buildInMemory(ApplicationProvider.getApplicationContext())
        try {
            FileTaskRecordStore(cleanRoot).saveTask(
                BuildBranchTask(
                    taskId = "poc-cleanup",
                    executionId = "exec-c",
                    repository = RepositoryRef("octo", "r"),
                    branch = "bbranch/poc-cleanup",
                    title = "Cleanup Pending",
                    objective = "Obj",
                    outputFileName = "out.txt",
                    baseCommitSha = "9".repeat(40),
                    lifecycle = BuildBranchLifecycle.CLEANUP_PENDING,
                    repositoryState = RepositoryState.BRANCH_UPDATED,
                    deliveryState = DeliveryState.DELIVERED,
                    contractDigest = "",
                    createdAtMillis = 600L,
                ),
            )
            LegacyStorageMigrator(cleanRoot, cleanDb, clock = { nowMillis }).migrate()
            assertEquals("COLLECTING", cleanDb.taskDao().getById("poc-cleanup")?.phase)
            val ops = cleanDb.taskOperationDao().listByTask("poc-cleanup")
            assertEquals(1, ops.size)
            assertEquals("delete_branch", ops.single().operationType)
            assertEquals("PLANNED", ops.single().state)
        } finally {
            cleanDb.close()
            cleanRoot.deleteRecursively()
        }
    }

    @Test
    fun aTaskWaitingForAnAgentGetsNoAttemptBecauseNoHandoffIsRecorded() = runBlocking {
        FileTaskRecordStore(rootDir).saveTask(
            BuildBranchTask(
                taskId = "poc-waiting",
                executionId = "exec-w",
                repository = RepositoryRef("octo", "r"),
                branch = "bbranch/poc-waiting",
                title = "Waiting",
                objective = "Obj",
                outputFileName = "out.txt",
                baseCommitSha = "6".repeat(40),
                lifecycle = BuildBranchLifecycle.WAITING_FOR_AGENT,
                repositoryState = RepositoryState.BRANCH_CREATED,
                deliveryState = DeliveryState.NOT_REQUIRED,
                contractDigest = "",
                createdAtMillis = 100L,
            ),
        )

        val report = LegacyStorageMigrator(rootDir, db, clock = { nowMillis }).migrate()

        assertEquals("ACTIVE", db.taskDao().getById("poc-waiting")?.phase)
        assertEquals(null, db.executionAttemptDao().get("poc-waiting", "exec-w"))
        assertEquals(0, report.attemptsImported)
        assertTrue(report.issues.any { it.taskId == "poc-waiting" && it.message.contains("No attempt imported") })
        assertEquals("OWNED", db.taskBranchDao().get("poc-waiting", "task")?.ownershipState)
    }

    @Test
    fun aBranchWithNoEvidenceOfItsCreationIsMarkedUnverified() = runBlocking {
        FileTaskSetupDraftStore(rootDir).save(
            TaskSetupDraft(id = "no-journal", repository = "octo/r", title = "No journal", updatedAtMillis = 100L),
        )
        val contractJson = """{"contract":{"version":"1.3"}}"""
        writePublishedContractFile(
            PublishedContract(
                taskId = "no-journal",
                repository = "octo/r",
                branch = "bbranch/task-no-journal",
                title = "No journal",
                contractJson = contractJson,
                digest = sha256Hex(contractJson.toByteArray(Charsets.UTF_8)),
                publishedAtMillis = 200L,
            ),
        )
        FileTaskRecordStore(rootDir).saveTask(
            BuildBranchTask(
                taskId = "poc-absent",
                executionId = "exec-a",
                repository = RepositoryRef("octo", "r"),
                branch = "bbranch/poc-absent",
                title = "Absent",
                objective = "Obj",
                outputFileName = "out.txt",
                baseCommitSha = "7".repeat(40),
                lifecycle = BuildBranchLifecycle.CREATING,
                repositoryState = RepositoryState.ABSENT,
                deliveryState = DeliveryState.NOT_REQUIRED,
                contractDigest = "",
                createdAtMillis = 100L,
            ),
        )

        val report = LegacyStorageMigrator(rootDir, db, clock = { nowMillis }).migrate()

        assertEquals("UNVERIFIED", db.taskBranchDao().get("no-journal", "task")?.ownershipState)
        assertEquals("UNVERIFIED", db.taskBranchDao().get("poc-absent", "task")?.ownershipState)
        assertTrue(report.issues.any { it.taskId == "no-journal" && it.message.contains("UNVERIFIED") })
        assertTrue(report.issues.any { it.taskId == "poc-absent" && it.message.contains("UNVERIFIED") })
    }

    @Test
    fun aRepairedSourceIsImportedOnTheNextRunBecauseNoMarkerWasWritten() = runBlocking {
        val draftsDir = File(rootDir, "drafts").apply { mkdirs() }
        val broken = File(draftsDir, "broken.json").apply { writeText("{not-json") }
        FileTaskSetupDraftStore(rootDir).save(
            TaskSetupDraft(id = "good-draft", repository = "octo/r", title = "Good", updatedAtMillis = 100L),
        )
        // A journalled step makes each draft a task that is imported (ADD-016).
        val opsDir = File(rootDir, "operations").apply { mkdirs() }
        File(opsDir, "create-task-good-draft.done").writeText("COMMITTED: created branch bbranch/good-draft")
        val migrator = LegacyStorageMigrator(rootDir, db, clock = { nowMillis })

        val first = migrator.migrate()
        assertFalse(first.completionMarkerWritten)
        assertFalse(migrator.hasCompletedMarker())
        assertNotNull(db.taskDao().getById("good-draft"))

        // The operator repairs the source: the broken file is removed and a valid draft takes its place.
        broken.delete()
        FileTaskSetupDraftStore(rootDir).save(
            TaskSetupDraft(id = "repaired-draft", repository = "octo/r", title = "Repaired", updatedAtMillis = 200L),
        )

        File(opsDir, "create-task-repaired-draft.done").writeText("COMMITTED: created branch bbranch/repaired-draft")

        val second = migrator.migrate()
        assertFalse("the second run must not be skipped", second.skippedAlreadyMigrated)
        assertNotNull(db.taskDao().getById("repaired-draft"))
        assertTrue(second.completionMarkerWritten)
        assertEquals(null, second.completionDeferredReason)
        assertTrue(migrator.migrate().skippedAlreadyMigrated)
    }

    @Test
    fun aCleanMigrationStillWritesTheMarker() = runBlocking {
        FileTaskSetupDraftStore(rootDir).save(
            TaskSetupDraft(id = "clean", repository = "octo/r", title = "Clean", updatedAtMillis = 100L),
        )

        val report = LegacyStorageMigrator(rootDir, db, clock = { nowMillis }).migrate()

        assertTrue(report.completionMarkerWritten)
        assertEquals(null, report.completionDeferredReason)
    }

    private fun writePublishedContractFile(contract: PublishedContract) {
        val dir = File(rootDir, "contracts").apply { mkdirs() }
        val payload = jsonObject(
            "task_id" to JsonValue.Text(contract.taskId),
            "repository" to JsonValue.Text(contract.repository),
            "branch" to JsonValue.Text(contract.branch),
            "title" to JsonValue.Text(contract.title),
            "contract_json" to JsonValue.Text(contract.contractJson),
            "digest" to JsonValue.Text(contract.digest),
            "published_at_millis" to JsonValue.Num(contract.publishedAtMillis.toString()),
        )
        File(dir, "${contract.taskId}.json").writeText(Json.write(payload))
    }

    private fun writeIntentFile(file: File, intent: OperationIntent) {
        file.writeText(
            """
            INTENT:1
            operationId=${intent.operationId}
            taskId=${intent.taskId}
            operationType=${intent.operationType.wireName}
            repository=${intent.repository}
            branch=${intent.branch}
            baseSha=${intent.baseSha}
            recordedAtMillis=${intent.recordedAtMillis}
            """.trimIndent() + "\n",
        )
    }

    private fun sampleBaselineRecord(
        taskId: String,
        repository: String,
        state: String,
    ): TaskBaselineRecord = TaskBaselineRecord(
        taskId = taskId,
        repositoryId = "12345",
        repository = repository,
        baseSha = "3".repeat(40),
        contractSchemaVersion = "1.2",
        contractSha = "b".repeat(64),
        dossierManifestSha = "c".repeat(64),
        dossierDigestSha = "d".repeat(64),
        dossierFiles = listOf(DossierFileRef("README.md", "1".repeat(64), 10)),
        dossierTreeSha = "e".repeat(40),
        taskBranch = "bbranch/$taskId",
        createdBy = "github:1:alice",
        createdAt = "2026-12-14T08:00:00Z",
        frozenAt = "2026-12-14T08:01:00Z",
        state = state,
    )

    private fun snapshotLegacyFiles(root: File): Map<String, String> =
        root.walkTopDown()
            .filter { it.isFile }
            .map { file -> file.relativeTo(root).path.replace(File.separatorChar, '/') to sha256Hex(file.readBytes()) }
            .filter { (rel, _) -> !rel.startsWith("migration/") }
            .sortedBy { it.first }
            .toMap()
}
