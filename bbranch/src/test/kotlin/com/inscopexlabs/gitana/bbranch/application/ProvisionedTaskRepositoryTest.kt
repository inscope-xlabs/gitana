package com.inscopexlabs.gitana.bbranch.application

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.delivery.ArchiveResult
import com.inscopexlabs.gitana.bbranch.delivery.ArtifactManifestEntry
import com.inscopexlabs.gitana.bbranch.delivery.Attestation
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchInputMethod
import com.inscopexlabs.gitana.bbranch.provision.DeliverableStatus
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.state.RepositoryState
import com.inscopexlabs.gitana.bbranch.state.TaskState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProvisionedTaskRepositoryTest {

    private lateinit var context: Context
    private val dbName = "provisioned-repo-test.db"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    private fun openDiskDb(): BuildBranchDatabase =
        Room.databaseBuilder(context, BuildBranchDatabase::class.java, dbName)
            .addMigrations(BuildBranchDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()

    @Test
    fun provisionA_thenB_recreateRepository_readsAUnchanged() = runBlocking {
        var now = 1_000L
        val db1 = openDiskDb()
        try {
            val repo1 = RoomProvisionedTaskRepository(db1) { now }
            val createdA = repo1.create(
                record = sampleRecord("task-a", branchHeadSha = "a".repeat(40)),
                eventKind = "task_provisioned",
                eventDetail = "Provisioned A",
            )
            now = 2_000L
            val updatedA = repo1.update(
                taskId = "task-a",
                expectedRecordVersion = createdA.recordVersion,
                eventKind = "delivery_committed",
                eventDetail = "Committed A",
            ) { current ->
                current.copy(
                    provisioned = current.provisioned.copy(
                        state = ProvisioningState.RUNNING,
                        branchHeadSha = "b".repeat(40),
                    ),
                    deliveryText = "delivered payload",
                    commitSha = "b".repeat(40),
                    uploadedBy = "alice",
                    attestation = Attestation(
                        transport = "structured_text_v1",
                        agentId = "agent-1",
                        envelopeDigest = "e".repeat(64),
                        contractDigest = current.provisioned.contractDigest,
                        uploadedBy = "alice",
                        capabilityReason = "text only",
                    ),
                    archive = ArchiveResult(
                        manifest = listOf(
                            ArtifactManifestEntry(
                                artifactId = "art-1",
                                path = "outputs/report.md",
                                mediaType = "text/markdown",
                                sizeBytes = 5L,
                                sha256 = "f".repeat(64),
                                executionId = current.provisioned.executionId,
                                validation = "passed",
                                archiveLocation = "/tmp/report.md",
                                archiveStatus = "stored",
                            ),
                        ),
                        location = "/tmp/archive/task-a/exec-1",
                    ),
                    taskState = TaskState(
                        execution = ExecutionState.COMPLETED,
                        delivery = DeliveryState.DELIVERED,
                        repository = RepositoryState.BRANCH_UPDATED,
                    ),
                )
            }

            now = 3_000L
            repo1.create(
                record = sampleRecord("task-b", branchHeadSha = "c".repeat(40)),
                eventKind = "task_provisioned",
                eventDetail = "Provisioned B",
            )

            assertTrue(updatedA.recordVersion > createdA.recordVersion)
        } finally {
            db1.close()
        }

        // Recreate both Database and Repository instances (simulates full app restart).
        val db2 = openDiskDb()
        try {
            val repo2 = RoomProvisionedTaskRepository(db2) { 4_000L }
            val loadedA = repo2.load("task-a")!!
            val loadedB = repo2.load("task-b")!!

            assertTrue(loadedA.recordVersion > 1L)
            assertEquals(PilotTaskPhase.COMPLETE, loadedA.phase)
            assertEquals(TaskStatusLabel.COMMITTED, loadedA.statusLabel())
            assertEquals("Handoff prompt for task-a", loadedA.provisioned.prompt)
            assertEquals(listOf(".bbranch/tasks/task-a/TASK.md"), loadedA.provisioned.writtenPaths)
            assertEquals("outputs/report.md", loadedA.provisioned.deliverables.single().path)
            assertEquals("b".repeat(40), loadedA.provisioned.branchHeadSha)
            assertEquals(ProvisioningState.RUNNING, loadedA.provisioned.state)
            assertEquals("delivered payload", loadedA.deliveryText)
            assertEquals("b".repeat(40), loadedA.commitSha)
            assertEquals("alice", loadedA.uploadedBy)
            assertNotNull(loadedA.attestation)
            assertEquals("agent-1", loadedA.attestation!!.agentId)
            assertNotNull(loadedA.archive)
            assertEquals("/tmp/archive/task-a/exec-1", loadedA.archive!!.location)

            assertTrue(loadedB.recordVersion >= 1L)
            assertEquals(PilotTaskPhase.ACTIVE, loadedB.phase)
            assertEquals(TaskStatusLabel.PROVISIONED, loadedB.statusLabel())

            val taskRowA = db2.taskDao().getById("task-a")!!
            assertEquals(loadedA.recordVersion, taskRowA.recordVersion)
            assertEquals("COMPLETE", taskRowA.phase)
            val branchRowA = db2.taskBranchDao().get("task-a", "task")!!
            assertEquals("PRESENT", branchRowA.ownershipState)
            val deliveryRowsA = db2.deliveryRecordDao().listByTask("task-a")
            assertEquals(1, deliveryRowsA.size)
            assertEquals("b".repeat(40), deliveryRowsA.single().commitSha)
            assertEquals("DELIVERED", deliveryRowsA.single().state)
            // Ensure no token/secret was ever stored in any table.
            val eventsJson = db2.taskEventDao().listByTask("task-a").joinToString { it.payloadJson }
            assertFalse(eventsJson.contains("ghp_"))
        } finally {
            db2.close()
        }
    }

    @Test
    fun staleRecordVersionUpdateIsRefused() = runBlocking {
        val db = openDiskDb()
        try {
            val repo = RoomProvisionedTaskRepository(db) { 1_000L }
            val created = repo.create(sampleRecord("task-stale"))
            assertTrue(created.recordVersion >= 1L)

            val vNext = repo.update(
                taskId = "task-stale",
                expectedRecordVersion = created.recordVersion,
                eventKind = "agent_started",
                eventDetail = "Started",
            ) {
                it.copy(provisioned = it.provisioned.copy(state = ProvisioningState.ACCEPTED))
            }
            assertTrue(vNext.recordVersion > created.recordVersion)

            assertThrows(StaleRecordVersionException::class.java) {
                runBlocking {
                    repo.update(
                        taskId = "task-stale",
                        expectedRecordVersion = created.recordVersion,
                        eventKind = "stale_write",
                        eventDetail = "Should fail",
                    ) {
                        it.copy(commitSha = "deadbeef")
                    }
                }
            }

            val reloaded = repo.load("task-stale")!!
            assertEquals(vNext.recordVersion, reloaded.recordVersion)
            assertEquals(ProvisioningState.ACCEPTED, reloaded.provisioned.state)
            assertEquals("", reloaded.commitSha)
        } finally {
            db.close()
        }
    }

    @Test
    fun pilotPhasesAndDerivedStatusLabelsCoverAllStates() {
        val task = sampleRecord("task-lbl").provisioned

        assertEquals(
            TaskStatusLabel.DRAFT,
            deriveStatusLabel(PilotTaskPhase.DRAFT, null, TaskState(), "", "", ""),
        )
        assertEquals(
            TaskStatusLabel.PROVISIONED,
            deriveStatusLabel(PilotTaskPhase.ACTIVE, task, TaskState(), "", "", ""),
        )
        assertEquals(
            TaskStatusLabel.SUBMITTED,
            deriveStatusLabel(
                PilotTaskPhase.ACTIVE,
                task.copy(state = ProvisioningState.SUBMITTED),
                TaskState(execution = ExecutionState.SUBMITTED),
                "",
                "",
                "",
            ),
        )
        assertEquals(
            TaskStatusLabel.SUBMITTED,
            deriveStatusLabel(
                PilotTaskPhase.COLLECTING,
                task,
                TaskState(patchStatus = PatchDeliveryStatus.PATCH_READY_FOR_REVIEW),
                "",
                "",
                "diff --git ...",
            ),
        )
        assertEquals(
            TaskStatusLabel.COMMITTED,
            deriveStatusLabel(
                PilotTaskPhase.COLLECTING,
                task,
                TaskState(delivery = DeliveryState.DELIVERED),
                "0123456789abcdef0123456789abcdef01234567",
                "text",
                "",
            ),
        )
        assertEquals(
            PilotTaskPhase.COMPLETE,
            derivePilotPhase(
                provisioned = task,
                taskState = TaskState(execution = ExecutionState.COMPLETED),
                commitSha = "0123456789abcdef0123456789abcdef01234567",
                deliveryText = "text",
                patchText = "",
                archiveVerified = true,
            ),
        )
        assertEquals(
            PilotTaskPhase.ABORTED,
            derivePilotPhase(
                provisioned = task,
                taskState = TaskState(),
                commitSha = "",
                deliveryText = "",
                patchText = "",
                archiveVerified = false,
                aborted = true,
            ),
        )
    }

    @Test
    fun updatingContractToRevision2PreservesRevision1AndPersistsRevision2AcrossRestart() = runBlocking {
        val v1Json = """{"contract":{"name":"build-task","version":"1.3","created_by":"github:1:op"},"task":{"task_id":"task-rev","execution_id":"exec-1","title":"V1"}}"""
        val v2Json = """{"contract":{"name":"build-task","version":"1.3","created_by":"github:1:op"},"task":{"task_id":"task-rev","execution_id":"exec-1","title":"V2"}}"""
        val v1Digest = "1".repeat(64)
        val v2Digest = "2".repeat(64)

        val db1 = openDiskDb()
        try {
            val repo1 = RoomProvisionedTaskRepository(db1) { 1_000L }
            val baseRecord = sampleRecord("task-rev", branchHeadSha = "a".repeat(40)).let {
                it.copy(
                    provisioned = it.provisioned.copy(contractDigest = v1Digest),
                    frozenContractJson = v1Json,
                )
            }
            val created = repo1.create(baseRecord)
            assertEquals(listOf(1), repo1.listContractRevisions("task-rev").map { it.revision })

            repo1.update(
                taskId = "task-rev",
                expectedRecordVersion = created.recordVersion,
                eventKind = "contract_updated",
                eventDetail = "Updated contract to revision 2",
            ) { current ->
                current.copy(
                    provisioned = current.provisioned.copy(
                        title = "V2",
                        contractDigest = v2Digest,
                        branchHeadSha = "b".repeat(40),
                    ),
                    frozenContractJson = v2Json,
                )
            }
        } finally {
            db1.close()
        }

        val db2 = openDiskDb()
        try {
            val repo2 = RoomProvisionedTaskRepository(db2) { 2_000L }
            val revisions = repo2.listContractRevisions("task-rev")
            assertEquals(listOf(2, 1), revisions.map { it.revision })
            assertEquals(v2Digest, revisions[0].digest)
            assertEquals(v2Json, revisions[0].contractJson)
            assertEquals(true, revisions[0].frozen)
            assertEquals("1.3", revisions[0].wireVersion)

            assertEquals(v1Digest, revisions[1].digest)
            assertEquals(v1Json, revisions[1].contractJson)
            assertEquals(true, revisions[1].frozen)
            assertEquals("1.3", revisions[1].wireVersion)

            val loaded = repo2.load("task-rev")!!
            assertEquals(v2Digest, loaded.provisioned.contractDigest)
            assertEquals(v2Json, loaded.frozenContractJson)
            val attempts = db2.executionAttemptDao().listByTask("task-rev").sortedBy { it.attemptNumber }
            assertEquals(2, attempts.size)
            assertEquals(1, attempts[0].contractRevision)
            assertEquals(v1Digest, attempts[0].contractDigest)
            assertEquals("SUPERSEDED", attempts[0].state)
            assertEquals(2, attempts[1].contractRevision)
            assertEquals(v2Digest, attempts[1].contractDigest)
            assertEquals("ISSUED", attempts[1].state)
        } finally {
            db2.close()
        }
    }

    private fun sampleRecord(
        taskId: String,
        branchHeadSha: String = "0".repeat(40),
    ): ProvisionedTaskRecord = ProvisionedTaskRecord(
        taskId = taskId,
        provisioned = ProvisionedTask(
            taskId = taskId,
            executionId = "exec-1",
            repository = "acme/repo",
            branch = "bbranch/$taskId",
            title = "Title $taskId",
            baseCommitSha = "0".repeat(40),
            templateRevision = "1",
            contractDigest = taskId.padEnd(64, '0').take(64),
            writtenPaths = listOf(".bbranch/tasks/$taskId/TASK.md"),
            deliverables = listOf(
                DeliverableStatus(
                    path = "outputs/report.md",
                    required = true,
                    mediaType = "text/markdown",
                    state = "pending",
                ),
            ),
            prompt = "Handoff prompt for $taskId",
            state = ProvisioningState.PROVISIONED,
            branchHeadSha = branchHeadSha,
        ),
        patchInputMethod = PatchInputMethod.PASTE,
    )
}
