package com.inscopexlabs.gitana.bbranch.v31.delivery

import com.inscopexlabs.gitana.bbranch.delivery.patch.ParsedPatch
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchParseResult
import com.inscopexlabs.gitana.bbranch.delivery.patch.UnifiedDiffParser
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.V31Fixture
import com.inscopexlabs.gitana.bbranch.v31.freeze.FreezeGate
import com.inscopexlabs.gitana.bbranch.v31.records.InMemoryTrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseGate
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseState
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmission
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryOperatorIdentityVerifier
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTaskHeadReader
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTransferCommitter
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTransferLock
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryOperatorDirectory
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorDirectory
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorIdentity
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorRole
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffAuthority
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffRecord
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferExecutor
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferInput
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferRecord
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for Phase 5 delivery materialization, strict-base stale-`main` policy, and Final PR Gate
 * P1–P8 (`poc-v3.1-remediation-addendum.md` §7 and §14 Phase 5).
 */
class DeliveryTest {

    private val responseId = "resp-0001-7f3a9c2e"
    private val secondResponseId = "resp-0002-1b4d8e5f"
    private val responseCommit = "c111111111111111111111111111111111111111"
    private val secondResponseCommit = "c222222222222222222222222222222222222222"
    private val taskHead = "1111111111111111111111111111111111111111"
    private val movedMainSha = "d444444444444444444444444444444444444444"
    private val token = "operator-token"
    private val operator = OperatorIdentity.ofGithub("octocat", "9876543", "2026-12-08T17:00:00Z")

    private val gatePath = "bbranch/src/main/kotlin/Gate.kt"
    private val helperPath = "bbranch/src/main/kotlin/Helper.kt"
    private val readmePath = "docs/readme.md"

    private val store = InMemoryTrustedRecordStore()
    private val lock = InMemoryTransferLock()
    private val transferCommitter = InMemoryTransferCommitter()
    private val taskReader = InMemoryTaskHeadReader(transferCommitter)
    private val transferExecutor = TransferExecutor(lock, transferCommitter, store, taskReader)

    private val targetReader = InMemoryTargetBranchReader()
    private val deliveryCommitter = InMemoryDeliveryBranchCommitter()
    private val prClient = InMemoryPullRequestClient()
    private val deliveryManager = DeliveryManager(
        targetHeads = targetReader,
        taskHeads = taskReader,
        deliveryCommitter = deliveryCommitter,
        pullRequests = prClient,
        store = store,
    )

    private fun contractSha(): String = V31Fixture.contract().contractSha

    private fun manifestSha(): String = V31Fixture.manifest().manifestSha

    private fun baseline(): TaskBaselineRecord = FreezeGate.evaluate(V31Fixture.freezeInput()).baseline!!

    private fun mainTree(): Map<String, ByteArray> = linkedMapOf(
        gatePath to "class Gate\nclass Helper\n".toByteArray(Charsets.UTF_8),
        helperPath to "class Helper\n".toByteArray(Charsets.UTF_8),
        readmePath to "The readme.\n".toByteArray(Charsets.UTF_8),
    )

    private fun taskTree(): Map<String, ByteArray> {
        val tree = mainTree().toMutableMap()
        V31Fixture.dossierContent().forEach { (path, bytes) -> tree[path] = bytes }
        tree[V31.CONTRACT_PATH] = V31Fixture.contractText().toByteArray(Charsets.UTF_8)
        return tree
    }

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
        assertTrue(result is PatchParseResult.Success)
        return (result as PatchParseResult.Success).patch
    }

    private val gatePatch: String =
        patch(gatePath, listOf("class Gate", "class Helper"), listOf("class Gate", "class Helper2"))

    private val helperPatch: String =
        patch(helperPath, listOf("class Helper"), listOf("class Helper2"))

    private fun operatorDirectory(): OperatorDirectory = InMemoryOperatorDirectory(
        mapOf(operator.subject to setOf(OperatorRole.SIGNER, OperatorRole.RESOLVER)),
    )

    private fun verifier(): InMemoryOperatorIdentityVerifier =
        InMemoryOperatorIdentityVerifier(mapOf(token to operator))

    private fun signOffAuthority(): SignOffAuthority =
        SignOffAuthority(store, operatorDirectory(), verifier())

    private fun rebuildAuthority(): RebuildAuthority =
        RebuildAuthority(store, operatorDirectory(), verifier())

    private fun passingRunner(): AcceptanceCheckRunner = AcceptanceCheckRunner { tree, _ ->
        AcceptanceCheckReport(
            targetTreeDigest = AcceptanceCheckReport.treeDigestOf(tree),
            passed = true,
            verifiedInvariantIds = V31Fixture.contract().checkableInvariants.map { it.path },
            summary = "CI checks passed",
            checkedAt = "2026-12-08T17:15:00Z",
            toolVersion = "ci-runner@1",
        )
    }

    private suspend fun transferAcceptedResponse(
        rid: String = responseId,
        commitSha: String = responseCommit,
        rawPatch: String = gatePatch,
        approvedPaths: List<String> = listOf(gatePath),
    ): AcceptedTransferInput {
        val parsed = parse(rawPatch)
        val validation = ValidationRecord(
            taskId = V31Fixture.TASK_ID,
            responseId = rid,
            responseCommitSha = commitSha,
            issueBaseSha = V31Fixture.BASE_SHA,
            contractSha = contractSha(),
            dossierManifestSha = manifestSha(),
            accepted = true,
            gatesPassed = listOf("R1", "R2", "R3", "R4", "R5", "R6", "R7", "R8", "R9", "R10"),
            gatesFailed = emptyList(),
            approvedPaths = approvedPaths,
            deliverableDigests = emptyMap(),
            recordedAt = "2026-12-08T17:05:00Z",
            recordId = "val-$rid",
        )
        val storedVal = store.append(ValidationRecord.KIND, validation.toJson(), "2026-12-08T17:05:00Z")
        val boundValidation = validation.copy(recordId = storedVal.id)
        val signOff = signOffAuthority().signOff(
            taskId = V31Fixture.TASK_ID,
            responseId = rid,
            responseCommitSha = commitSha,
            contractSha = contractSha(),
            dossierManifestSha = manifestSha(),
            validation = boundValidation,
            token = token,
            decision = SignOffDecision.ACCEPT,
            at = "2026-12-08T17:08:00Z",
        ).getOrThrow()
        val submission = ResponseSubmission(
            taskId = V31Fixture.TASK_ID,
            responseId = rid,
            revision = 1,
            supersedesCommitSha = null,
            commitSha = commitSha,
            contractSha = contractSha(),
            dossierManifestSha = manifestSha(),
            issueBaseSha = V31Fixture.BASE_SHA,
            transport = "unified_diff_v1",
            agentVerified = false,
            submittedAt = "2026-12-08T17:02:00Z",
        )
        val outcome = transferExecutor.transfer(
            TransferInput(
                taskId = V31Fixture.TASK_ID,
                responseId = rid,
                submission = submission,
                signOff = signOff,
                validation = boundValidation,
                baseline = baseline(),
                contract = V31Fixture.contract(),
                dependencyGraph = com.inscopexlabs.gitana.bbranch.v31.transfer.DependencyGraph(emptyMap()),
                dependencies = com.inscopexlabs.gitana.bbranch.v31.transfer.DependencySnapshot(emptyMap(), emptyMap()),
                acceptedPatches = listOf(parsed),
                reportPaths = listOf(ResponseGate.EXIT_REPORT_PATH),
                fromState = ResponseState.QUEUED,
                holder = "gitana",
                at = "2026-12-08T17:10:00Z",
            ),
        )
        assertEquals(TransferStatus.TRANSFERRED, outcome.status)
        return AcceptedTransferInput(
            submission = submission,
            validation = boundValidation,
            signOff = signOff,
            transfer = outcome.record!!,
            acceptedPatches = listOf(parsed),
        )
    }

    private fun seedBranches(mainSha: String = V31Fixture.BASE_SHA, mainFiles: Map<String, ByteArray> = mainTree()) {
        transferCommitter.seed(V31Fixture.TASK_ID, taskHead, taskTree())
        targetReader.seed("main", mainSha, mainFiles)
    }

    @Test
    fun `delivery materializes accepted work onto explicit delivery branch and opens PR`() = runTest {
        seedBranches()
        val accepted = transferAcceptedResponse()

        val outcome = deliveryManager.deliver(
            DeliveryInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline(),
                acceptedTransfers = listOf(accepted),
                acceptanceRunner = passingRunner(),
                at = "2026-12-08T17:20:00Z",
            ),
        )

        assertEquals(emptyList<DeliveryFailure>(), outcome.failures)
        assertEquals(DeliveryStatus.DELIVERED, outcome.status)
        assertNotNull(outcome.pullRequest)
        assertNotNull(outcome.record)

        val branch = V31.deliveryBranch(V31Fixture.TASK_ID)
        assertEquals(V31Fixture.BASE_SHA, deliveryCommitter.baseSha(branch))
        val deliveredTree = deliveryCommitter.tree(branch)
        assertEquals("class Gate\nclass Helper2\n", String(deliveredTree.getValue(gatePath), Charsets.UTF_8))
        // No .build-branch/ dossier or accepted-work metadata leaks onto delivery/<task-id>.
        assertFalse(deliveredTree.keys.any { it.startsWith(V31.NAMESPACE) })

        val record = outcome.record!!
        assertEquals(V31Fixture.BASE_SHA, record.originalBaseSha)
        assertEquals(V31Fixture.BASE_SHA, record.deliveryBaseSha)
        assertEquals(listOf(responseId), record.responseIds)
        assertEquals(listOf(accepted.signOff.recordId), record.signOffRecordIds)
        assertEquals(listOf(accepted.transfer.recordId), record.transferRecordIds)
        assertTrue(store.verifyChain().isEmpty())
    }

    @Test
    fun `delivery materializes multiple accepted responses cleanly`() = runTest {
        seedBranches()
        val first = transferAcceptedResponse(responseId, responseCommit, gatePatch, listOf(gatePath))
        val second = transferAcceptedResponse(secondResponseId, secondResponseCommit, helperPatch, listOf(helperPath))

        val outcome = deliveryManager.deliver(
            DeliveryInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline(),
                acceptedTransfers = listOf(first, second),
                acceptanceRunner = passingRunner(),
                at = "2026-12-08T17:20:00Z",
            ),
        )

        assertEquals(DeliveryStatus.DELIVERED, outcome.status)
        assertEquals(listOf(responseId, secondResponseId), outcome.record!!.responseIds)
        val tree = deliveryCommitter.tree(V31.deliveryBranch(V31Fixture.TASK_ID))
        assertEquals("class Gate\nclass Helper2\n", String(tree.getValue(gatePath), Charsets.UTF_8))
        assertEquals("class Helper2\n", String(tree.getValue(helperPath), Charsets.UTF_8))
    }

    @Test
    fun `A18 main advances after freeze pauses delivery under strict-base policy`() = runTest {
        seedBranches(mainSha = movedMainSha)
        val accepted = transferAcceptedResponse()

        val outcome = deliveryManager.deliver(
            DeliveryInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline(),
                acceptedTransfers = listOf(accepted),
                acceptanceRunner = passingRunner(),
                at = "2026-12-08T17:20:00Z",
            ),
        )

        assertEquals(DeliveryStatus.PAUSED_STALE_MAIN, outcome.status)
        assertEquals(listOf(DeliveryGate.P6), outcome.failures.map { it.gate })
        assertNull(outcome.pullRequest)
        assertNotNull(outcome.staleMainRecord)
        assertEquals(V31Fixture.BASE_SHA, outcome.staleMainRecord!!.originalBaseSha)
        assertEquals(movedMainSha, outcome.staleMainRecord!!.observedTargetSha)
        assertTrue(prClient.all().isEmpty())
        assertNull(deliveryCommitter.head(V31.deliveryBranch(V31Fixture.TASK_ID)))
    }

    @Test
    fun `operator-authorized rebuild after main advances records both base SHAs and passes`() = runTest {
        val movedFiles = mainTree().toMutableMap().apply {
            put(readmePath, "Updated readme on moved main.\n".toByteArray(Charsets.UTF_8))
        }
        seedBranches(mainSha = movedMainSha, mainFiles = movedFiles)
        val accepted = transferAcceptedResponse()
        val rebuildAuth = rebuildAuthority().authorizeRebuild(
            taskId = V31Fixture.TASK_ID,
            originalBaseSha = V31Fixture.BASE_SHA,
            newBaseSha = movedMainSha,
            token = token,
            at = "2026-12-08T17:18:00Z",
            reason = "Approved rebuild onto moved main after docs-only commit.",
        ).getOrThrow()

        val outcome = deliveryManager.deliver(
            DeliveryInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline(),
                acceptedTransfers = listOf(accepted),
                rebuildAuthorization = rebuildAuth,
                acceptanceRunner = passingRunner(),
                at = "2026-12-08T17:20:00Z",
            ),
        )

        assertEquals(emptyList<DeliveryFailure>(), outcome.failures)
        assertEquals(DeliveryStatus.DELIVERED, outcome.status)
        assertNotNull(outcome.pullRequest)
        assertEquals(V31Fixture.BASE_SHA, outcome.record!!.originalBaseSha)
        assertEquals(movedMainSha, outcome.record!!.deliveryBaseSha)
        assertEquals(rebuildAuth.recordId, outcome.record!!.rebuildAuthorizationRecordId)
        val trailers = DeliveryTrailers.parse(deliveryCommitter.message(V31.deliveryBranch(V31Fixture.TASK_ID))!!)
        assertEquals(V31Fixture.BASE_SHA, trailers[DeliveryTrailers.BASE_SHA])
        assertEquals(movedMainSha, trailers[DeliveryTrailers.DELIVERY_BASE_SHA])
    }

    @Test
    fun `rebuilding onto moved main with conflict stops without auto-resolving`() = runTest {
        val conflictingMain = mainTree().toMutableMap().apply {
            put(gatePath, "class Gate\nclass DifferentMainChange\n".toByteArray(Charsets.UTF_8))
        }
        seedBranches(mainSha = movedMainSha, mainFiles = conflictingMain)
        val accepted = transferAcceptedResponse()
        val rebuildAuth = rebuildAuthority().authorizeRebuild(
            taskId = V31Fixture.TASK_ID,
            originalBaseSha = V31Fixture.BASE_SHA,
            newBaseSha = movedMainSha,
            token = token,
            at = "2026-12-08T17:18:00Z",
            reason = "Attempt rebuild onto moved main.",
        ).getOrThrow()

        val outcome = deliveryManager.deliver(
            DeliveryInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline(),
                acceptedTransfers = listOf(accepted),
                rebuildAuthorization = rebuildAuth,
                acceptanceRunner = passingRunner(),
                at = "2026-12-08T17:20:00Z",
            ),
        )

        assertEquals(DeliveryStatus.CONFLICT, outcome.status)
        assertEquals(listOf(gatePath), outcome.conflicts)
        assertTrue(prClient.all().isEmpty())
    }

    @Test
    fun `pseudo-ref base SHA like main@sha is rejected by P6`() = runTest {
        seedBranches(mainSha = "main@${V31Fixture.BASE_SHA}")
        val accepted = transferAcceptedResponse()

        val outcome = deliveryManager.deliver(
            DeliveryInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline(),
                acceptedTransfers = listOf(accepted),
                acceptanceRunner = passingRunner(),
                at = "2026-12-08T17:20:00Z",
            ),
        )

        assertEquals(DeliveryStatus.REFUSED, outcome.status)
        assertTrue(outcome.failures.any { it.gate == DeliveryGate.P6 })
    }

    @Test
    fun `A19 dossier namespace or copied dossier content in PR diff is rejected by P1`() = runTest {
        seedBranches()
        val accepted = transferAcceptedResponse()
        val ledger = com.inscopexlabs.gitana.bbranch.v31.transfer.AcceptedWorkLedger(
            taskId = V31Fixture.TASK_ID,
            entries = listOf(
                com.inscopexlabs.gitana.bbranch.v31.transfer.LedgerEntry(
                    responseId = responseId,
                    responseCommitSha = responseCommit,
                    priorTaskHeadSha = taskHead,
                    signOffRecordId = accepted.signOff.recordId,
                    validationRecordId = accepted.validation.recordId,
                    acceptedAt = "2026-12-08T17:10:00Z",
                ),
            ),
        )
        val taintedTree = mainTree().toMutableMap().apply {
            put(gatePath, "class Gate\nclass Helper2\n".toByteArray(Charsets.UTF_8))
            put(V31.CONTRACT_PATH, V31Fixture.contractText().toByteArray(Charsets.UTF_8))
            put("bbranch/src/main/kotlin/CopiedSpec.kt", V31Fixture.specContent.toByteArray(Charsets.UTF_8))
        }
        val commitSha = "e555555555555555555555555555555555555555"
        val gate = DeliveryGate.evaluate(
            DeliveryGateInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline(),
                deliveryBranch = V31.deliveryBranch(V31Fixture.TASK_ID),
                targetBranch = "main",
                originalBaseSha = V31Fixture.BASE_SHA,
                deliveryBaseSha = V31Fixture.BASE_SHA,
                currentTargetSha = V31Fixture.BASE_SHA,
                deliveryCommitSha = commitSha,
                deliveryCommitMessage = DeliveryTrailers.formatCommitMessage(
                    V31Fixture.TASK_ID,
                    contractSha(),
                    V31Fixture.BASE_SHA,
                    V31Fixture.BASE_SHA,
                    listOf(responseId),
                ),
                prBaseTree = mainTree(),
                deliveryTree = taintedTree,
                acceptedResponses = listOf(
                    AcceptedResponseBundle(
                        accepted.submission,
                        accepted.validation,
                        accepted.signOff,
                        accepted.transfer,
                        mapOf(gatePath to "class Gate\nclass Helper2\n".toByteArray(Charsets.UTF_8)),
                    ),
                ),
                ledger = ledger,
                acceptanceReport = passingRunner().evaluate(taintedTree, commitSha),
            ),
        )

        assertFalse(gate.accepted)
        assertTrue(gate.failedGates.contains(DeliveryGate.P1))
        assertTrue(gate.failures.any { it.code == "DOSSIER_NAMESPACE_IN_PR" })
        assertTrue(gate.failures.any { it.code == "COPIED_DOSSIER_CONTENT" })
    }

    @Test
    fun `A20 unaccepted change or forged trailers fail P2 and P7`() = runTest {
        seedBranches()
        val accepted = transferAcceptedResponse()
        val ledger = com.inscopexlabs.gitana.bbranch.v31.transfer.AcceptedWorkLedger(
            taskId = V31Fixture.TASK_ID,
            entries = listOf(
                com.inscopexlabs.gitana.bbranch.v31.transfer.LedgerEntry(
                    responseId = responseId,
                    responseCommitSha = responseCommit,
                    priorTaskHeadSha = taskHead,
                    signOffRecordId = accepted.signOff.recordId,
                    validationRecordId = accepted.validation.recordId,
                    acceptedAt = "2026-12-08T17:10:00Z",
                ),
            ),
        )
        val smuggledTree = mainTree().toMutableMap().apply {
            put(gatePath, "class Gate\nclass Helper2\n".toByteArray(Charsets.UTF_8))
            put(helperPath, "class HelperUnaccepted\n".toByteArray(Charsets.UTF_8))
        }
        val commitSha = "e666666666666666666666666666666666666666"
        val gate = DeliveryGate.evaluate(
            DeliveryGateInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline(),
                deliveryBranch = V31.deliveryBranch(V31Fixture.TASK_ID),
                targetBranch = "main",
                originalBaseSha = V31Fixture.BASE_SHA,
                deliveryBaseSha = V31Fixture.BASE_SHA,
                currentTargetSha = V31Fixture.BASE_SHA,
                deliveryCommitSha = commitSha,
                deliveryCommitMessage = DeliveryTrailers.formatCommitMessage(
                    V31Fixture.TASK_ID,
                    "0".repeat(64), // forged contract SHA
                    V31Fixture.BASE_SHA,
                    V31Fixture.BASE_SHA,
                    listOf(responseId),
                ),
                prBaseTree = mainTree(),
                deliveryTree = smuggledTree,
                acceptedResponses = listOf(
                    AcceptedResponseBundle(
                        accepted.submission,
                        accepted.validation,
                        accepted.signOff,
                        accepted.transfer,
                        mapOf(gatePath to "class Gate\nclass Helper2\n".toByteArray(Charsets.UTF_8)),
                    ),
                ),
                ledger = ledger,
                acceptanceReport = passingRunner().evaluate(smuggledTree, commitSha),
            ),
        )

        assertFalse(gate.accepted)
        assertTrue(gate.failedGates.contains(DeliveryGate.P2))
        assertTrue(gate.failedGates.contains(DeliveryGate.P7))
    }

    @Test
    fun `unresolved required response or failed acceptance checks refuse delivery under P3 and P5`() = runTest {
        seedBranches()
        val accepted = transferAcceptedResponse()

        val outcome = deliveryManager.deliver(
            DeliveryInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline(),
                acceptedTransfers = listOf(accepted),
                unresolvedRequiredResponses = listOf(secondResponseId),
                acceptanceRunner = AcceptanceCheckRunner { tree, _ ->
                    AcceptanceCheckReport(
                        targetTreeDigest = AcceptanceCheckReport.treeDigestOf(tree),
                        passed = false,
                        verifiedInvariantIds = emptyList(),
                        summary = "unit tests failed",
                        checkedAt = "2026-12-08T17:15:00Z",
                        toolVersion = "ci-runner@1",
                    )
                },
                at = "2026-12-08T17:20:00Z",
            ),
        )

        assertEquals(DeliveryStatus.REFUSED, outcome.status)
        assertTrue(outcome.failures.any { it.gate == DeliveryGate.P3 })
        assertTrue(outcome.failures.any { it.gate == DeliveryGate.P5 })
        assertTrue(prClient.all().isEmpty())
    }

    @Test
    fun `A21 unavailable secret scanner fails P8 closed`() = runTest {
        seedBranches()
        val accepted = transferAcceptedResponse()

        val outcome = deliveryManager.deliver(
            DeliveryInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline(),
                acceptedTransfers = listOf(accepted),
                acceptanceRunner = passingRunner(),
                secretScanStatus = SecretScanStatus.UNAVAILABLE,
                at = "2026-12-08T17:20:00Z",
            ),
        )

        assertEquals(DeliveryStatus.REFUSED, outcome.status)
        assertTrue(outcome.failures.any { it.gate == DeliveryGate.P8 && it.code == "SECRET_SCANNER_NOT_CLEAN" })
        assertTrue(prClient.all().isEmpty())
    }

    @Test
    fun `delivery whose baseline carries a malformed repository is refused`() = runTest {
        seedBranches()
        val accepted = transferAcceptedResponse()

        val outcome = deliveryManager.deliver(
            DeliveryInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline().copy(repository = "bad-slug"),
                acceptedTransfers = listOf(accepted),
                acceptanceRunner = passingRunner(),
                at = "2026-12-08T17:20:00Z",
            ),
        )

        assertEquals(DeliveryStatus.REFUSED, outcome.status)
        assertTrue(outcome.failures.any { it.code == "REPOSITORY_INVALID" })
        assertTrue(prClient.all().isEmpty())
    }
}
