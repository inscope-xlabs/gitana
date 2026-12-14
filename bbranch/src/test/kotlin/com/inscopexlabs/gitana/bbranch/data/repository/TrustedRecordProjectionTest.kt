package com.inscopexlabs.gitana.bbranch.data.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.v31.contract.DossierFileRef
import com.inscopexlabs.gitana.bbranch.v31.credential.CredentialRevocationRegistry
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryRecord
import com.inscopexlabs.gitana.bbranch.v31.records.FileTrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.InMemoryTrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecord
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordChain
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseIssuance
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmission
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmissionRegistry
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffRecord
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferRecord
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31Ledger
import kotlinx.coroutines.runBlocking
import org.junit.After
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
 * P2.5 tests: idempotent trusted-record projection (`PER-2`), gate isolation (`PER-3`),
 * fail-closed broken/truncated chain handling (`PER-4`), and port usage (`PER-6`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrustedRecordProjectionTest {

    private lateinit var db: BuildBranchDatabase
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = BuildBranchDatabase.buildInMemory(context)
        tempDir = kotlin.io.path.createTempDirectory("bbranch-p25-test").toFile()
    }

    @After
    fun tearDown() {
        db.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun projectAndReprojectIsIdempotentAcrossLifecycle() = runBlocking {
        val recordFile = File(tempDir, "trusted-records.jsonl")
        val store = FileTrustedRecordStore(recordFile)

        store.append(
            "operator-grant",
            jsonObject(
                "subject" to JsonValue.Text("github:1:alice"),
                "roles" to JsonValue.Text("SIGNER,RESOLVER"),
                "grantor" to JsonValue.Null,
                "bootstrap" to JsonValue.Text("true"),
                "at" to JsonValue.Text("2026-12-14T08:00:00Z"),
            ),
            "2026-12-14T08:00:00Z",
        )
        appendFullTaskHistory(store, taskId = "task-1", responseId = "resp-1")

        val repo = TrustedRecordProjectionRepository(store, db, TrustedRecordProjector(store, db, clock = { 10_000L }))
        val first = repo.sync()
        assertEquals(ChainHealthStatus.INTACT, first.status)
        assertTrue(first.isIntact)
        assertFalse(first.requiresOperatorAttention)
        assertEquals(1, first.globalRecordsSeen)
        assertEquals(8, first.projectedRecordsApplied)
        assertEquals(0, first.alreadyProjectedCount)
        assertEquals(0, first.skippedDamagedRecordCount)

        val projected = repo.loadTaskProjection("task-1")
        assertNotNull(projected)
        assertEquals("COMPLETE", projected!!.task.phase)
        assertEquals("dossier", projected.task.profile)
        assertEquals(1, projected.attempts.size)
        assertEquals("TRANSFERRED", projected.attempts.single().state)
        assertEquals(1, projected.validations.size)
        assertEquals("PASSED", projected.validations.single().result)
        assertEquals(1, projected.signOffs.size)
        assertEquals("accept", projected.signOffs.single().decision)
        assertEquals(1, projected.transfers.size)
        assertEquals("TRANSFERRED", projected.transfers.single().state)
        assertEquals(1, projected.deliveries.size)
        assertEquals("DELIVERED", projected.deliveries.single().state)
        assertEquals(8, projected.events.size)

        // Repeat projection on restart must produce no duplicate rows or state changes (PER-2).
        val second = repo.sync()
        assertEquals(ChainHealthStatus.INTACT, second.status)
        assertEquals(0, second.projectedRecordsApplied)
        assertEquals(8, second.alreadyProjectedCount)
        assertEquals(8, db.taskEventDao().listByTask("task-1").size)
        assertEquals(1, db.validationRecordDao().listByTask("task-1").size)
        assertEquals(1, db.signOffDao().listByTask("task-1").size)
        assertEquals(1, db.transferRecordDao().listByTask("task-1").size)
        assertEquals(1, db.deliveryRecordDao().listByTask("task-1").size)

        // Appending a subsequent revocation record projects only the delta.
        store.append(
            CredentialRevocationRegistry.REVOKED_KIND,
            jsonObject(
                "credential_id" to JsonValue.Text("cred-1"),
                "response_id" to JsonValue.Text("resp-1"),
                "agent_id" to JsonValue.Text("agent-1"),
                "actor" to JsonValue.Text("alice"),
                "reason" to JsonValue.Text("post-delivery cleanup"),
                "revoked_at" to JsonValue.Text("2026-12-14T09:00:00Z"),
            ),
            "2026-12-14T09:00:00Z",
        )
        val third = repo.sync()
        assertEquals(1, third.projectedRecordsApplied)
        assertEquals(8, third.alreadyProjectedCount)
        assertEquals(9, db.taskEventDao().listByTask("task-1").size)
        assertEquals("REVOKED", db.executionAttemptDao().get("task-1", "resp-1")?.state)
    }

    @Test
    fun brokenChainFailsClosedForAffectedTasksAndSurfacesNotice() = runBlocking {
        val backing = InMemoryTrustedRecordStore()
        appendFullTaskHistory(backing, taskId = "task-ok", responseId = "resp-ok")

        val baseB = baseline("task-bad")
        backing.append(TaskBaselineRecord.KIND, baseB.toJson(), "2026-12-14T08:10:00Z")
        val valB = ValidationRecord(
            taskId = "task-bad",
            responseId = "resp-bad",
            responseCommitSha = "b".repeat(40),
            issueBaseSha = "a".repeat(40),
            contractSha = "c".repeat(64),
            dossierManifestSha = "d".repeat(64),
            accepted = true,
            gatesPassed = listOf("R1"),
            gatesFailed = emptyList(),
            approvedPaths = listOf("src/A.kt"),
            deliverableDigests = emptyMap(),
            recordedAt = "2026-12-14T08:11:00Z",
        )
        val tamperedTarget = backing.append(ValidationRecord.KIND, valB.toJson(), "2026-12-14T08:11:00Z")

        val damagedStore = object : TrustedRecordStore {
            override fun append(kind: String, payload: JsonValue, recordedAt: String) =
                backing.append(kind, payload, recordedAt)

            override fun all(): List<TrustedRecord> = backing.all().map { record ->
                if (record.id == tamperedTarget.id) {
                    record.copy(payload = valB.copy(accepted = false).toJson())
                } else {
                    record
                }
            }

            override fun verifyChain(): List<String> = TrustedRecordChain.verify(all())
        }

        val repo = TrustedRecordProjectionRepository(damagedStore, db, TrustedRecordProjector(damagedStore, db, clock = { 20_000L }))
        val report = repo.sync()

        assertEquals(ChainHealthStatus.BROKEN_CHAIN, report.status)
        assertTrue(report.requiresOperatorAttention)
        assertFalse(report.storeWideDamage)
        assertTrue("task-bad" in report.affectedTaskIds)
        assertTrue(report.isTaskBlocked("task-bad"))
        assertFalse(report.isTaskBlocked("task-ok"))
        assertEquals(1, report.skippedDamagedRecordCount)
        assertTrue(report.operatorNotices.isNotEmpty())

        // The tampered validation record MUST NOT be projected into validation_records (fail closed).
        assertTrue(db.validationRecordDao().listByTask("task-bad").isEmpty())

        // The existing baseline row for task-bad receives an idempotent damage attention event.
        val badProjection = repo.loadTaskProjection("task-bad")
        assertNotNull(badProjection)
        assertTrue(badProjection!!.blockedByChainDamage)
        assertTrue(badProjection.events.any { it.kind == "trusted_chain_damaged" })
        assertEquals(1, badProjection.events.count { it.kind == "trusted_chain_damaged" })

        // Unaffected earlier task projected cleanly.
        val okProjection = repo.loadTaskProjection("task-ok")
        assertNotNull(okProjection)
        assertFalse(okProjection!!.blockedByChainDamage)
        assertEquals("COMPLETE", okProjection.task.phase)
    }

    @Test
    fun truncatedFinalLinePreservesFileAndFlagsTaskWithoutDiscarding() = runBlocking {
        val recordFile = File(tempDir, "trusted-records.jsonl")
        val store = FileTrustedRecordStore(recordFile)
        val base = baseline("task-crash")
        store.append(TaskBaselineRecord.KIND, base.toJson(), "2026-12-14T08:20:00Z")

        val truncatedTail = "{\"id\":\"rec-midcrash\",\"kind\":\"delivery\",\"payload\":{\"task_id\":\"task-crash\",\"delivery_br"
        recordFile.appendText(truncatedTail, Charsets.UTF_8)
        val bytesBeforeProjection = recordFile.readBytes()

        val repo = TrustedRecordProjectionRepository(store, db, TrustedRecordProjector(store, db, clock = { 30_000L }))
        val report = repo.sync()

        assertEquals(ChainHealthStatus.TRUNCATED_TAIL, report.status)
        assertTrue(report.requiresOperatorAttention)
        assertNotNull(report.truncatedFinalLine)
        assertEquals("task-crash", report.truncatedFinalLine?.suspectedTaskId)
        assertTrue(report.isTaskBlocked("task-crash"))
        assertTrue(report.problems.any { it.contains("truncated", ignoreCase = true) })
        assertEquals("Truncated file must remain untouched on disk", bytesBeforeProjection.decodeToString(), recordFile.readText())

        val taskView = repo.loadTaskProjection("task-crash")
        assertNotNull(taskView)
        assertTrue(taskView!!.blockedByChainDamage)
        assertEquals("FROZEN", taskView.task.phase)
        assertTrue(taskView.deliveries.isEmpty())
        assertTrue(taskView.events.any { it.kind == "trusted_chain_truncated_tail" })
    }

    @Test
    fun unattributedTruncatedTailFailsClosedStoreWide() = runBlocking {
        val recordFile = File(tempDir, "trusted-records.jsonl")
        val store = FileTrustedRecordStore(recordFile)
        store.append(TaskBaselineRecord.KIND, baseline("task-one").toJson(), "2026-12-14T08:20:00Z")
        // Truncated before task_id appears.
        recordFile.appendText("{\"id\":\"rec-partial\"", Charsets.UTF_8)

        val projector = TrustedRecordProjector(store, db, clock = { 40_000L })
        val report = projector.project()

        assertEquals(ChainHealthStatus.TRUNCATED_TAIL, report.status)
        assertTrue(report.storeWideDamage)
        assertTrue(report.isTaskBlocked("task-one"))
        assertTrue(db.taskEventDao().listByTask("task-one").any { it.kind == "trusted_chain_truncated_tail" })
    }

    @Test
    fun gatesReadTrustedRecordStoreDirectlyNeverProjection() = runBlocking {
        val store = InMemoryTrustedRecordStore()
        appendFullTaskHistory(store, taskId = "task-gate", responseId = "resp-gate")
        val projector = TrustedRecordProjector(store, db)
        projector.project()

        // Deleting projected Room rows must not alter gate reads from TrustedRecordStore (PER-3).
        db.taskDao().deleteById("task-gate")
        assertTrue(db.validationRecordDao().listByTask("task-gate").isEmpty())

        val ledger = V31Ledger(store)
        assertNotNull(ledger.baseline("task-gate"))
        assertEquals(1, ledger.validations("task-gate", "resp-gate").size)
        assertEquals(1, ledger.signOffs("task-gate", "resp-gate").size)
        assertNotNull(ledger.transfer("task-gate", "resp-gate"))
    }

    @Test
    fun firstRecordBrokenFailsClosedWithZeroProjectedRows() = runBlocking {
        val backing = InMemoryTrustedRecordStore()
        val first = backing.append(TaskBaselineRecord.KIND, baseline("task-root").toJson(), "2026-12-14T08:00:00Z")
        val tamperedStore = object : TrustedRecordStore {
            override fun append(kind: String, payload: JsonValue, recordedAt: String) =
                backing.append(kind, payload, recordedAt)

            override fun all(): List<TrustedRecord> = listOf(
                first.copy(previousHash = "f".repeat(64)),
            )

            override fun verifyChain(): List<String> = TrustedRecordChain.verify(all())
        }

        val repo = TrustedRecordProjectionRepository(tamperedStore, db)
        val report = repo.sync()

        assertEquals(ChainHealthStatus.BROKEN_CHAIN, report.status)
        assertEquals(0, report.intactPrefixCount)
        assertEquals(0, report.projectedRecordsApplied)
        assertEquals(1, report.skippedDamagedRecordCount)
        assertTrue(report.isTaskBlocked("task-root"))
        assertEquals(null, db.taskDao().getById("task-root"))
    }

    @Test
    fun corruptMiddleLineStopsProjectionAndBlocksSubsequentTasks() = runBlocking {
        val recordFile = File(tempDir, "trusted-records.jsonl")
        val store = FileTrustedRecordStore(recordFile)
        store.append(TaskBaselineRecord.KIND, baseline("task-ok").toJson(), "2026-12-14T08:00:00Z")
        recordFile.appendText("not-json-corrupt-line\n", Charsets.UTF_8)
        // Appending raw JSON line after corrupt middle line simulates later line on disk.
        val afterRec = InMemoryTrustedRecordStore().append(
            TaskBaselineRecord.KIND,
            baseline("task-after").toJson(),
            "2026-12-14T08:05:00Z",
        )
        recordFile.appendText(com.inscopexlabs.gitana.bbranch.contract.Json.write(afterRec.toJson()) + "\n", Charsets.UTF_8)
        val bytesBefore = recordFile.readBytes()

        val repo = TrustedRecordProjectionRepository(store, db, TrustedRecordProjector(store, db, clock = { 50_000L }))
        val report = repo.sync()

        assertEquals(ChainHealthStatus.BROKEN_CHAIN, report.status)
        assertEquals(1, report.corruptLines.size)
        assertTrue(report.storeWideDamage)
        assertTrue("task-after" in report.affectedTaskIds)
        assertTrue(report.isTaskBlocked("task-after"))
        assertTrue(report.isTaskBlocked("task-ok"))
        assertNotNull(db.taskDao().getById("task-ok"))
        assertEquals(null, db.taskDao().getById("task-after"))
        assertEquals(bytesBefore.decodeToString(), recordFile.readText())
    }

    private fun appendFullTaskHistory(store: TrustedRecordStore, taskId: String, responseId: String) {
        val base = baseline(taskId)
        val contractSha = base.contractSha
        val manifestSha = base.dossierManifestSha
        val commitSha = "e".repeat(40)
        val headAfterTransfer = "f".repeat(40)

        store.append(TaskBaselineRecord.KIND, base.toJson(), "2026-12-14T08:01:00Z")
        store.append(
            V31Ledger.ISSUANCE_KIND,
            V31Ledger.issuanceToJson(
                ResponseIssuance(
                    taskId = taskId,
                    responseId = responseId,
                    agentId = "agent-1",
                    assignmentId = "assign-1",
                    contractSha = contractSha,
                    dossierManifestSha = manifestSha,
                    taskIssueHeadSha = base.baseSha,
                    issueBaseSha = base.baseSha,
                    permittedBranch = "response/$taskId/$responseId",
                    permittedWriteRoots = listOf("src/"),
                    credentialId = "cred-$responseId",
                    issuedAt = "2026-12-14T08:02:00Z",
                    credentialExpiresAt = "2026-12-14T10:02:00Z",
                    expectedDeliveryMode = "pull_request",
                ),
            ),
            "2026-12-14T08:02:00Z",
        )
        store.append(
            ResponseSubmissionRegistry.KIND,
            ResponseSubmissionRegistry.toJson(
                ResponseSubmission(
                    taskId = taskId,
                    responseId = responseId,
                    revision = 1,
                    supersedesCommitSha = null,
                    commitSha = commitSha,
                    contractSha = contractSha,
                    dossierManifestSha = manifestSha,
                    issueBaseSha = base.baseSha,
                    transport = "unified_diff_v1",
                    agentVerified = false,
                    submittedAt = "2026-12-14T08:03:00Z",
                ),
            ),
            "2026-12-14T08:03:00Z",
        )
        val valRec = ValidationRecord(
            taskId = taskId,
            responseId = responseId,
            responseCommitSha = commitSha,
            issueBaseSha = base.baseSha,
            contractSha = contractSha,
            dossierManifestSha = manifestSha,
            accepted = true,
            gatesPassed = listOf("R1", "R2"),
            gatesFailed = emptyList(),
            approvedPaths = listOf("src/App.kt"),
            deliverableDigests = mapOf("src/App.kt" to "1".repeat(64)),
            recordedAt = "2026-12-14T08:04:00Z",
        )
        val valStored = store.append(ValidationRecord.KIND, valRec.toJson(), "2026-12-14T08:04:00Z")
        val idStored = store.append(
            SignOffRecord.IDENTITY_KIND,
            jsonObject(
                "subject" to JsonValue.Text("github:1:alice"),
                "provider" to JsonValue.Text("github"),
                "authenticated_at" to JsonValue.Text("2026-12-14T08:05:00Z"),
                "assurance" to JsonValue.Text("verified"),
                "task_id" to JsonValue.Text(taskId),
                "response_id" to JsonValue.Text(responseId),
            ),
            "2026-12-14T08:05:00Z",
        )
        val signOff = SignOffRecord(
            taskId = taskId,
            responseId = responseId,
            operatorSubject = "github:1:alice",
            decision = SignOffDecision.ACCEPT,
            timestamp = "2026-12-14T08:05:00Z",
            responseCommitSha = commitSha,
            contractSha = contractSha,
            dossierManifestSha = manifestSha,
            validationRecordId = valStored.id,
            reason = "LGTM",
            operatorIdentityRecordId = idStored.id,
        )
        val signOffStored = store.append(SignOffRecord.KIND, signOff.toJson(), "2026-12-14T08:05:00Z")
        val transfer = TransferRecord(
            taskId = taskId,
            responseId = responseId,
            responseCommitSha = commitSha,
            priorTaskHeadSha = base.baseSha,
            resultingTaskHeadSha = headAfterTransfer,
            signOffRecordId = signOffStored.id,
            validationRecordId = valStored.id,
            operatorSubject = "github:1:alice",
            transferredPaths = listOf("src/App.kt"),
            deletedPaths = emptyList(),
            excludedPaths = emptyList(),
            transferredAt = "2026-12-14T08:06:00Z",
        )
        val transferStored = store.append(TransferRecord.KIND, transfer.toJson(), "2026-12-14T08:06:00Z")
        val delivery = DeliveryRecord(
            taskId = taskId,
            deliveryBranch = "delivery/$taskId",
            targetBranch = "main",
            originalBaseSha = base.baseSha,
            deliveryBaseSha = base.baseSha,
            deliveryCommitSha = "9".repeat(40),
            contractSha = contractSha,
            dossierManifestSha = manifestSha,
            responseIds = listOf(responseId),
            signOffRecordIds = listOf(signOffStored.id),
            transferRecordIds = listOf(transferStored.id),
            deliveredPaths = listOf("src/App.kt"),
            deletedPaths = emptyList(),
            rebuildAuthorizationRecordId = null,
            prNumber = 42,
            prUrl = "https://github.com/owner/repo/pull/42",
            deliveredAt = "2026-12-14T08:07:00Z",
        )
        store.append(DeliveryRecord.KIND, delivery.toJson(), "2026-12-14T08:07:00Z")
    }

    private fun baseline(taskId: String): TaskBaselineRecord = TaskBaselineRecord(
        taskId = taskId,
        repositoryId = "12345",
        repository = "owner/repo",
        baseSha = "a".repeat(40),
        contractSchemaVersion = "1.2",
        contractSha = "c".repeat(64),
        dossierManifestSha = "d".repeat(64),
        dossierDigestSha = "e".repeat(64),
        dossierFiles = listOf(DossierFileRef("README.md", "1".repeat(64), 10)),
        dossierTreeSha = "f".repeat(40),
        taskBranch = "task/$taskId",
        createdBy = "github:1:alice",
        createdAt = "2026-12-14T08:00:00Z",
        frozenAt = "2026-12-14T08:01:00Z",
        state = "frozen",
    )
}
