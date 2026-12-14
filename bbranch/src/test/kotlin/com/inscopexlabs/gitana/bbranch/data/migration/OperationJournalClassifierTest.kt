package com.inscopexlabs.gitana.bbranch.data.migration

import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import com.inscopexlabs.gitana.bbranch.provision.OperationIntent
import com.inscopexlabs.gitana.bbranch.provision.OperationOutcomeState
import com.inscopexlabs.gitana.bbranch.provision.OperationType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Unit tests for [OperationJournalClassifier] (`ADD-002`, `PIR-009`).
 */
class OperationJournalClassifierTest {

    private lateinit var tempDir: File
    private val classifier = OperationJournalClassifier()

    @Before
    fun setUp() {
        tempDir = kotlin.io.path.createTempDirectory("bbranch-op-classifier").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun candidateOnlyDoneClassifiesAsOutcomeUnknownEvenWithMatchingIntent() {
        val intent = OperationIntent(
            operationId = "patch-commit-task-1-abcd1234",
            taskId = "task-1",
            operationType = OperationType.COMMIT,
            repository = "octo/repo",
            branch = "bbranch/task-1",
            baseSha = "0".repeat(40),
            recordedAtMillis = 1234L,
        )
        val result = classifier.classifyDoneDetail(
            operationId = intent.operationId,
            detail = "CANDIDATE:deadbeefcafebabe",
            matchingIntent = intent,
        )
        assertEquals(MigrationJournalDisposition.OUTCOME_UNKNOWN, result.disposition)
        assertEquals(OperationOutcomeState.OUTCOME_UNKNOWN.wireName, result.state)
        assertEquals("task-1", result.taskId)
        assertEquals(OperationType.COMMIT.wireName, result.operationType)
        assertNull(result.outcomeAtMillis)
        assertEquals(1234L, result.intentAtMillis)
    }

    @Test
    fun committedShaAndCommittedCreatedBranchClassifyAsSucceeded() {
        val commitEntry = classifier.classifyDoneDetail(
            operationId = "commit-task-2-9999",
            detail = "COMMITTED:aabbccddeeff0011223344556677889900112233",
            knownTaskIds = setOf("task-2"),
        )
        assertEquals(MigrationJournalDisposition.SUCCEEDED, commitEntry.disposition)
        assertEquals(OperationOutcomeState.SUCCEEDED.wireName, commitEntry.state)
        assertEquals("task-2", commitEntry.taskId)
        assertEquals(OperationType.COMMIT.wireName, commitEntry.operationType)
        assertEquals(OperationDisposition.OBSERVED.wireName, commitEntry.operationDispositionWire)

        val branchEntry = classifier.classifyDoneDetail(
            operationId = "create-task-task-3",
            detail = "COMMITTED: created branch bbranch/task-3 from 1111222233334444 for task-3",
        )
        assertEquals(MigrationJournalDisposition.SUCCEEDED, branchEntry.disposition)
        assertEquals(OperationType.CREATE_BRANCH.wireName, branchEntry.operationType)
        assertEquals("task-3", branchEntry.taskId)
    }

    @Test
    fun knownProvisionerCommitterAndResponseBranchStringsClassifyAsSucceeded() {
        val cases = listOf(
            Triple("provision-task-a-branch", "the branch was created from abc123", OperationType.CREATE_BRANCH.wireName),
            Triple("provision-task-a-branch", "the branch was adopted at abc123", OperationType.CREATE_BRANCH.wireName),
            Triple("provision-task-a-write-out", "the file was written at commit def456", OperationType.WRITE_FILE.wireName),
            Triple("provision-task-a-write-legacy", "the file was written", OperationType.WRITE_FILE.wireName),
            Triple("delivery-task-a-1", "the delivery was committed as 1234567890", OperationType.COMMIT.wireName),
            Triple("issue-response-task-a-1", "the response branch response/task-a/resp-1 was created from abc123", OperationType.CREATE_BRANCH.wireName),
        )
        for ((opId, detail, expectedType) in cases) {
            val classified = classifier.classifyDoneDetail(
                operationId = opId,
                detail = detail,
                knownTaskIds = setOf("task-a"),
            )
            assertEquals("Expected SUCCEEDED for '$detail'", MigrationJournalDisposition.SUCCEEDED, classified.disposition)
            assertEquals("task-a", classified.taskId)
            assertEquals(expectedType, classified.operationType)
        }
    }

    @Test
    fun failedAndExplicitOutcomeUnknownStringsClassifyDistinctly() {
        val failed = classifier.classifyDoneDetail(
            operationId = "commit-task-9-1",
            detail = "FAILED: HTTP 422 Unprocessable Entity",
            knownTaskIds = setOf("task-9"),
        )
        assertEquals(MigrationJournalDisposition.FAILED, failed.disposition)
        assertEquals(OperationOutcomeState.FAILED.wireName, failed.state)
        assertEquals("task-9", failed.taskId)

        val unknown = classifier.classifyDoneDetail(
            operationId = "provision-task-9-write-foo",
            detail = "OUTCOME_UNKNOWN\ntaskId=task-9\nstate=OUTCOME_UNKNOWN\ndisposition=restart",
        )
        assertEquals(MigrationJournalDisposition.OUTCOME_UNKNOWN, unknown.disposition)
        assertEquals(OperationOutcomeState.OUTCOME_UNKNOWN.wireName, unknown.state)
        assertEquals(OperationDisposition.RESTART.wireName, unknown.operationDispositionWire)
        assertEquals("task-9", unknown.taskId)
    }

    @Test
    fun scanDirectoryHandlesPendingIntentsSupersededDoneUnrecognizedDoneAndCorruptIntent() {
        val opsDir = File(tempDir, "operations").apply { mkdirs() }

        // 1. Pending intent without .done -> OUTCOME_UNKNOWN
        File(opsDir, "op-pending.intent").writeText(
            """
            INTENT:1
            operationId=op-pending
            taskId=task-1
            operationType=create_branch
            repository=octo/repo
            branch=bbranch/task-1
            baseSha=abc
            recordedAtMillis=5000
            """.trimIndent() + "\n",
        )

        // 2. Candidate-only .done with matching .intent -> single OUTCOME_UNKNOWN entry
        File(opsDir, "patch-commit-task-10-ff00.intent").writeText(
            """
            INTENT:1
            operationId=patch-commit-task-10-ff00
            taskId=task-10
            operationType=commit
            repository=octo/repo
            branch=bbranch/task-10
            baseSha=def
            recordedAtMillis=6000
            """.trimIndent() + "\n",
        )
        File(opsDir, "patch-commit-task-10-ff00.done").writeText("CANDIDATE:beadfeed")

        // 3. Unrecognised and empty .done -> flagged, never SUCCEEDED
        File(opsDir, "dossier-digest123.done").writeText("maybe succeeded")
        File(opsDir, "response-resp7-hash.done").writeText("   ")

        // 4. Corrupt .intent -> flagged and preserved
        File(opsDir, "broken.intent").writeText("NOT_AN_INTENT_HEADER\nfoo=bar\n")

        val scan = classifier.scanDirectory(
            operationsDir = opsDir,
            knownTaskIds = setOf("task-1", "task-10"),
            digestToTaskId = mapOf("digest123" to "task-1"),
            responseToTaskId = mapOf("resp7" to "task-10"),
        )

        val byId = scan.entries.associateBy { it.operationId }
        assertEquals(4, byId.size)

        assertEquals(MigrationJournalDisposition.OUTCOME_UNKNOWN, byId["op-pending"]!!.disposition)
        assertEquals("task-1", byId["op-pending"]!!.taskId)

        assertEquals(MigrationJournalDisposition.OUTCOME_UNKNOWN, byId["patch-commit-task-10-ff00"]!!.disposition)
        assertEquals("task-10", byId["patch-commit-task-10-ff00"]!!.taskId)
        assertFalse(byId["patch-commit-task-10-ff00"]!!.disposition == MigrationJournalDisposition.SUCCEEDED)

        assertEquals(MigrationJournalDisposition.UNRECOGNIZED_FLAGGED, byId["dossier-digest123"]!!.disposition)
        assertEquals("task-1", byId["dossier-digest123"]!!.taskId)

        assertEquals(MigrationJournalDisposition.UNRECOGNIZED_FLAGGED, byId["response-resp7-hash"]!!.disposition)
        assertEquals("task-10", byId["response-resp7-hash"]!!.taskId)

        // Broken intent + 2 unrecognised .done files must all be flagged and preserved.
        assertEquals(3, scan.preservedCorruptFiles.size)
        assertTrue(scan.issues.all { it.severity == MigrationSeverity.CORRUPT_PRESERVED })
    }
}
