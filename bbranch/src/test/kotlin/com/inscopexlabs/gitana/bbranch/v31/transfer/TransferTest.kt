package com.inscopexlabs.gitana.bbranch.v31.transfer

import com.inscopexlabs.gitana.bbranch.delivery.patch.ParsedPatch
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchParseResult
import com.inscopexlabs.gitana.bbranch.delivery.patch.UnifiedDiffParser
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.V31Fixture
import com.inscopexlabs.gitana.bbranch.v31.freeze.FreezeGate
import com.inscopexlabs.gitana.bbranch.v31.records.InMemoryTrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseGate
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseState
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmission
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tests of the sign-off and of the transfer of the accepted work.
 */
class TransferTest {

    private val responseId = "resp-0001-7f3a9c2e"
    private val otherResponseId = "resp-0002-1b4d8e5f"
    private val taskHead = "1111111111111111111111111111111111111111"
    private val responseCommit = "c111111111111111111111111111111111111111"
    private val token = "operator-token"
    private val operator = OperatorIdentity.ofGithub("octocat", "9876543", "2026-12-08T15:00:00Z")
    private val gatePath = "bbranch/src/main/kotlin/Gate.kt"
    private val helperPath = "bbranch/src/main/kotlin/Helper.kt"

    private val store = InMemoryTrustedRecordStore()
    private val lock = InMemoryTransferLock()
    private val committer = InMemoryTransferCommitter()
    private val reader = InMemoryTaskHeadReader(committer)
    private val executor = TransferExecutor(lock, committer, store, reader)

    private fun contractSha(): String = V31Fixture.contract().contractSha

    private fun manifestSha(): String = V31Fixture.manifest().manifestSha

    private fun baseline(): TaskBaselineRecord = FreezeGate.evaluate(V31Fixture.freezeInput()).baseline!!

    /** The tree of the branch of the task, with the frozen dossier on it. */
    private fun taskTree(): Map<String, ByteArray> {
        val tree = linkedMapOf<String, ByteArray>()
        tree[gatePath] = "class Gate\nclass Helper\n".toByteArray(Charsets.UTF_8)
        tree[helperPath] = "class Helper\n".toByteArray(Charsets.UTF_8)
        tree["docs/readme.md"] = "The readme.\n".toByteArray(Charsets.UTF_8)
        V31Fixture.dossierContent().forEach { (path, bytes) -> tree[path] = bytes }
        tree[V31.CONTRACT_PATH] = V31Fixture.contractText().toByteArray(Charsets.UTF_8)
        return tree
    }

    /** Builds the patch of a file that replaces every line of the file. */
    private fun patch(path: String, oldLines: List<String>, newLines: List<String>): String = buildString {
        append("diff --git a/").append(path).append(" b/").append(path).append("\n")
        append("--- a/").append(path).append("\n")
        append("+++ b/").append(path).append("\n")
        append("@@ -1,").append(oldLines.size).append(" +1,").append(newLines.size).append(" @@\n")
        oldLines.forEach { line -> append("-").append(line).append("\n") }
        newLines.forEach { line -> append("+").append(line).append("\n") }
    }

    private fun parse(text: String): ParsedPatch {
        val result = UnifiedDiffParser.parse(text, "test")
        assertTrue("The patch of the test does not parse.", result is PatchParseResult.Success)
        return (result as PatchParseResult.Success).patch
    }

    private val gatePatch: String =
        patch(gatePath, listOf("class Gate", "class Helper"), listOf("class Gate", "class Helper2"))

    private val helperPatch: String =
        patch(helperPath, listOf("class Helper"), listOf("class Helper2"))

    private val conflictingPatch: String =
        patch(gatePath, listOf("class Gate", "class Helper"), listOf("class Gate", "class Other"))

    private fun authority(
        identities: Map<String, OperatorIdentity> = mapOf(token to operator),
        roles: Map<String, Set<OperatorRole>> = mapOf(
            operator.subject to setOf(OperatorRole.SIGNER, OperatorRole.RESOLVER),
        ),
    ): SignOffAuthority = SignOffAuthority(
        store = store,
        directory = InMemoryOperatorDirectory(roles),
        verifier = InMemoryOperatorIdentityVerifier(identities),
    )

    private fun validation(
        responseId: String = this.responseId,
        responseCommitSha: String = this.responseCommit,
        accepted: Boolean = true,
        approvedPaths: List<String> = listOf(gatePath, helperPath),
        recordId: String = "rec-validation-" + responseId,
    ): ValidationRecord = ValidationRecord(
        taskId = V31Fixture.TASK_ID,
        responseId = responseId,
        responseCommitSha = responseCommitSha,
        issueBaseSha = V31Fixture.BASE_SHA,
        contractSha = contractSha(),
        dossierManifestSha = manifestSha(),
        accepted = accepted,
        gatesPassed = listOf("R1", "R2", "R3", "R4", "R5", "R6", "R7", "R8", "R9", "R10"),
        gatesFailed = emptyList(),
        approvedPaths = approvedPaths,
        deliverableDigests = emptyMap(),
        recordedAt = "2026-12-08T15:10:00Z",
        recordId = recordId,
    )

    private suspend fun signedOff(
        validation: ValidationRecord = validation(),
        responseCommitSha: String = this.responseCommit,
        token: String = this.token,
        decision: SignOffDecision = SignOffDecision.ACCEPT,
        reason: String? = null,
    ): SignOffRecord = authority().signOff(
        taskId = V31Fixture.TASK_ID,
        responseId = validation.responseId,
        responseCommitSha = responseCommitSha,
        contractSha = contractSha(),
        dossierManifestSha = manifestSha(),
        validation = validation,
        token = token,
        decision = decision,
        at = "2026-12-08T15:20:00Z",
        reason = reason,
    ).getOrThrow()

    private fun submission(responseId: String = this.responseId): ResponseSubmission = ResponseSubmission(
        taskId = V31Fixture.TASK_ID,
        responseId = responseId,
        revision = 1,
        supersedesCommitSha = null,
        commitSha = responseCommit,
        contractSha = contractSha(),
        dossierManifestSha = manifestSha(),
        issueBaseSha = V31Fixture.BASE_SHA,
        transport = "unified_diff_v1",
        agentVerified = false,
        submittedAt = "2026-12-08T14:00:00Z",
    )

    private suspend fun input(
        patches: List<ParsedPatch> = listOf(parse(gatePatch)),
        validation: ValidationRecord = validation(),
        signOff: SignOffRecord? = null,
        graph: DependencyGraph = DependencyGraph(emptyMap()),
        dependencies: DependencySnapshot = DependencySnapshot(emptyMap(), emptyMap()),
        reportPaths: List<String> = listOf(ResponseGate.EXIT_REPORT_PATH),
        fromState: ResponseState = ResponseState.QUEUED,
        responseId: String = this.responseId,
    ): TransferInput = TransferInput(
        taskId = V31Fixture.TASK_ID,
        responseId = responseId,
        submission = submission(responseId),
        signOff = signOff ?: signedOff(validation),
        validation = validation,
        baseline = baseline(),
        contract = V31Fixture.contract(),
        dependencyGraph = graph,
        dependencies = dependencies,
        acceptedPatches = patches,
        reportPaths = reportPaths,
        fromState = fromState,
        holder = "gitana",
        at = "2026-12-08T15:30:00Z",
    )

    private fun seed(): Unit = committer.seed(V31Fixture.TASK_ID, taskHead, taskTree())

    @Test
    fun `a sign-off binds to the exact submitted response`() = runTest {
        val refused = authority().signOff(
            taskId = V31Fixture.TASK_ID,
            responseId = responseId,
            responseCommitSha = "c222222222222222222222222222222222222222",
            contractSha = contractSha(),
            dossierManifestSha = manifestSha(),
            validation = validation(),
            token = token,
            decision = SignOffDecision.ACCEPT,
            at = "2026-12-08T15:20:00Z",
        )
        assertTrue(refused.isFailure)

        val accepted = authority().signOff(
            taskId = V31Fixture.TASK_ID,
            responseId = responseId,
            responseCommitSha = responseCommit,
            contractSha = contractSha(),
            dossierManifestSha = manifestSha(),
            validation = validation(),
            token = token,
            decision = SignOffDecision.ACCEPT,
            at = "2026-12-08T15:20:00Z",
        )
        assertTrue(accepted.isSuccess)
        val record = accepted.getOrThrow()
        assertEquals(responseCommit, record.responseCommitSha)
        assertEquals(operator.subject, record.operatorSubject)
        assertTrue(record.operatorIdentityRecordId.isNotBlank())
        assertTrue(record.recordId.isNotBlank())

        val stored = SignOffStore(store).latest(responseId)
        assertNotNull(stored)
        assertEquals(responseCommit, stored!!.responseCommitSha)
    }

    @Test
    fun `a sign-off without a verified identity is refused`() = runTest {
        val refused = authority().signOff(
            taskId = V31Fixture.TASK_ID,
            responseId = responseId,
            responseCommitSha = responseCommit,
            contractSha = contractSha(),
            dossierManifestSha = manifestSha(),
            validation = validation(),
            token = "a-token-of-nobody",
            decision = SignOffDecision.ACCEPT,
            at = "2026-12-08T15:20:00Z",
        )
        assertTrue(refused.isFailure)
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun `an operator that may not sign off is refused`() = runTest {
        val refused = authority(
            roles = mapOf(operator.subject to setOf(OperatorRole.RESOLVER)),
        ).signOff(
            taskId = V31Fixture.TASK_ID,
            responseId = responseId,
            responseCommitSha = responseCommit,
            contractSha = contractSha(),
            dossierManifestSha = manifestSha(),
            validation = validation(),
            token = token,
            decision = SignOffDecision.ACCEPT,
            at = "2026-12-08T15:20:00Z",
        )
        assertTrue(refused.isFailure)
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun `a rejection without a reason is refused`() = runTest {
        val refused = authority().signOff(
            taskId = V31Fixture.TASK_ID,
            responseId = responseId,
            responseCommitSha = responseCommit,
            contractSha = contractSha(),
            dossierManifestSha = manifestSha(),
            validation = validation(),
            token = token,
            decision = SignOffDecision.REJECT,
            at = "2026-12-08T15:20:00Z",
        )
        assertTrue(refused.isFailure)
    }

    @Test
    fun `the transfer moves the accepted content and the trusted ledger`() = runTest {
        seed()
        val outcome = executor.transfer(input())
        assertEquals(emptyList<String>(), outcome.failures.map { it.gate + " " + it.message })
        assertEquals(TransferStatus.TRANSFERRED, outcome.status)

        val tree = committer.tree(V31Fixture.TASK_ID)
        assertEquals("class Gate\nclass Helper2\n", String(tree.getValue(gatePath), Charsets.UTF_8))
        assertTrue(tree.containsKey(TransferPolicy.responseRecordPath(responseId)))
        assertTrue(tree.containsKey(TransferPolicy.ledgerPath(V31Fixture.TASK_ID)))

        val record = outcome.record!!
        assertEquals(responseCommit, record.responseCommitSha)
        assertEquals(taskHead, record.priorTaskHeadSha)
        assertEquals(committer.head(V31Fixture.TASK_ID), record.resultingTaskHeadSha)
        assertTrue(record.signOffRecordId.isNotBlank())
        assertTrue(record.validationRecordId.isNotBlank())
        assertTrue(store.all().any { stored -> stored.kind == TransferRecord.KIND })
    }

    @Test
    fun `the reports of the response are not transferred and the context is unchanged`() = runTest {
        seed()
        val outcome = executor.transfer(input())
        assertEquals(TransferStatus.TRANSFERRED, outcome.status)

        val tree = committer.tree(V31Fixture.TASK_ID)
        assertFalse(tree.containsKey(ResponseGate.EXIT_REPORT_PATH))
        assertEquals(
            V31Fixture.contextContent,
            String(tree.getValue(".build-branch/dossier/context/files/api.yaml"), Charsets.UTF_8),
        )
        assertEquals(
            V31Fixture.manifestText(),
            String(tree.getValue(V31.MANIFEST_PATH), Charsets.UTF_8),
        )
    }

    @Test
    fun `the dossier is unchanged by the transfer`() = runTest {
        seed()
        val outcome = executor.transfer(input())
        assertEquals(TransferStatus.TRANSFERRED, outcome.status)

        val tree = committer.tree(V31Fixture.TASK_ID)
        V31Fixture.dossierContent().forEach { (path, bytes) ->
            assertArrayEquals(bytes, tree[path])
        }
        assertArrayEquals(
            V31Fixture.contractText().toByteArray(Charsets.UTF_8),
            tree[V31.CONTRACT_PATH],
        )
    }

    @Test
    fun `two responses that do not conflict both transfer`() = runTest {
        seed()
        val first = executor.transfer(input())
        assertEquals(TransferStatus.TRANSFERRED, first.status)

        val secondValidation = validation(
            responseId = otherResponseId,
            approvedPaths = listOf(helperPath),
        )
        val second = executor.transfer(
            input(
                patches = listOf(parse(helperPatch)),
                validation = secondValidation,
                signOff = signedOff(secondValidation),
                responseId = otherResponseId,
            ),
        )
        assertEquals(emptyList<String>(), second.failures.map { it.gate + " " + it.message })
        assertEquals(TransferStatus.TRANSFERRED, second.status)

        val tree = committer.tree(V31Fixture.TASK_ID)
        assertEquals("class Gate\nclass Helper2\n", String(tree.getValue(gatePath), Charsets.UTF_8))
        assertEquals("class Helper2\n", String(tree.getValue(helperPath), Charsets.UTF_8))
    }

    @Test
    fun `an induced conflict is recorded and routed for an explicit resolution`() = runTest {
        seed()
        val first = executor.transfer(input())
        assertEquals(TransferStatus.TRANSFERRED, first.status)
        val headAfterFirst = committer.head(V31Fixture.TASK_ID)

        val secondValidation = validation(
            responseId = otherResponseId,
            approvedPaths = listOf(gatePath),
        )
        val second = executor.transfer(
            input(
                patches = listOf(parse(conflictingPatch)),
                validation = secondValidation,
                signOff = signedOff(secondValidation),
                responseId = otherResponseId,
            ),
        )
        assertEquals(TransferStatus.CONFLICT, second.status)
        assertEquals(1, second.conflicts.size)
        assertEquals(gatePath, second.conflicts.first().path)
        assertEquals(headAfterFirst, committer.head(V31Fixture.TASK_ID))
        assertTrue(store.all().any { stored -> stored.kind == TransferRecord.CONFLICT_KIND })
        assertNull(second.record)
    }

    @Test
    fun `a stale but valid response is revalidated and not refused for being stale`() = runTest {
        seed()
        val first = executor.transfer(input())
        assertEquals(TransferStatus.TRANSFERRED, first.status)
        val headAfterFirst = committer.head(V31Fixture.TASK_ID)

        val secondValidation = validation(
            responseId = otherResponseId,
            approvedPaths = listOf(helperPath),
        )
        val second = executor.transfer(
            input(
                patches = listOf(parse(helperPatch)),
                validation = secondValidation,
                signOff = signedOff(secondValidation),
                responseId = otherResponseId,
            ),
        )
        assertEquals(emptyList<String>(), second.failures.map { it.gate + " " + it.message })
        assertEquals(TransferStatus.TRANSFERRED, second.status)
        assertEquals(headAfterFirst, second.record!!.priorTaskHeadSha)
    }

    @Test
    fun `a transfer that does not hold the lock of the task is refused`() = runTest {
        seed()
        assertTrue(lock.tryAcquire(V31Fixture.TASK_ID, "another-worker", "2026-12-08T15:25:00Z"))
        val outcome = executor.transfer(input())
        assertEquals(TransferStatus.REFUSED, outcome.status)
        assertTrue(outcome.failedGates().contains("T3"))
        assertEquals(taskHead, committer.head(V31Fixture.TASK_ID))
    }

    @Test
    fun `a transfer whose task head moved while it was prepared is refused`() = runTest {
        seed()
        val moving = MovingHeadReader(committer)
        val guarded = TransferExecutor(lock, committer, store, moving)
        val outcome = guarded.transfer(input())
        assertEquals(TransferStatus.REFUSED, outcome.status)
        assertTrue(outcome.failedGates().contains("T3"))
        assertEquals(taskHead, committer.head(V31Fixture.TASK_ID))
    }

    @Test
    fun `a transfer whose dependency is not complete is refused`() = runTest {
        seed()
        val graph = DependencyGraph(mapOf(V31Fixture.TASK_ID to listOf("task-other")))
        val outcome = executor.transfer(input(graph = graph))
        assertEquals(TransferStatus.REFUSED, outcome.status)
        assertTrue(outcome.failedGates().contains("T2"))
        assertEquals(taskHead, committer.head(V31Fixture.TASK_ID))
    }

    @Test
    fun `a transfer whose sign-off does not bind to the response is refused`() = runTest {
        seed()
        val loose = signedOff(validation()).copy(responseCommitSha = "c333333333333333333333333333333333333333")
        val outcome = executor.transfer(input(signOff = loose))
        assertEquals(TransferStatus.REFUSED, outcome.status)
        assertTrue(outcome.failedGates().contains("T1"))
        assertEquals(taskHead, committer.head(V31Fixture.TASK_ID))
    }

    @Test
    fun `a transfer that names a path that the gate did not approve is refused`() = runTest {
        seed()
        val narrow = validation(approvedPaths = listOf(helperPath))
        val outcome = executor.transfer(
            input(validation = narrow, signOff = signedOff(narrow)),
        )
        assertEquals(TransferStatus.REFUSED, outcome.status)
        assertTrue(outcome.failedGates().contains("T4"))
    }

    @Test
    fun `a transfer whose baseline carries a malformed repository is refused`() = runTest {
        seed()
        val outcome = executor.transfer(
            input().copy(baseline = baseline().copy(repository = "not-a-repo-slug")),
        )
        assertEquals(TransferStatus.REFUSED, outcome.status)
        assertTrue(outcome.failures.any { it.code == "REPOSITORY_INVALID" })
    }

    /** The gates that refused, for the assertions of the tests. */
    private fun TransferOutcome.failedGates(): List<String> = failures.map { it.gate }.distinct()

    /** A reader whose head moves between the two reads of a transfer. */
    private class MovingHeadReader(private val committer: InMemoryTransferCommitter) : TaskHeadReader {

        private var reads = 0

        override suspend fun head(repository: RepositoryRef, taskId: String): TaskHead {
            reads++
            val sha = if (reads == 1) {
                "1111111111111111111111111111111111111111"
            } else {
                "9999999999999999999999999999999999999999"
            }
            return TaskHead(sha, committer.tree(repository, taskId))
        }
    }
}
