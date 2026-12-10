package com.inscopexlabs.gitana.bbranch.v31.audit

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.delivery.patch.ParsedPatch
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchParseResult
import com.inscopexlabs.gitana.bbranch.delivery.patch.UnifiedDiffParser
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubCommitInfo
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.V31Fixture
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import com.inscopexlabs.gitana.bbranch.v31.credential.BrokerPolicy
import com.inscopexlabs.gitana.bbranch.v31.credential.CredentialRevocationRegistry
import com.inscopexlabs.gitana.bbranch.v31.credential.ResponseGrant
import com.inscopexlabs.gitana.bbranch.v31.credential.WriteRequest
import com.inscopexlabs.gitana.bbranch.v31.delivery.AcceptanceCheckReport
import com.inscopexlabs.gitana.bbranch.v31.delivery.AcceptanceCheckRunner
import com.inscopexlabs.gitana.bbranch.v31.delivery.AcceptedResponseBundle
import com.inscopexlabs.gitana.bbranch.v31.delivery.AcceptedTransferInput
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryGate
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryGateInput
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryInput
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryManager
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryStatus
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryTrailers
import com.inscopexlabs.gitana.bbranch.v31.delivery.InMemoryDeliveryBranchCommitter
import com.inscopexlabs.gitana.bbranch.v31.delivery.InMemoryPullRequestClient
import com.inscopexlabs.gitana.bbranch.v31.delivery.InMemoryTargetBranchReader
import com.inscopexlabs.gitana.bbranch.v31.delivery.SecretScanStatus
import com.inscopexlabs.gitana.bbranch.v31.dossier.ContextManifest
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierTree
import com.inscopexlabs.gitana.bbranch.v31.freeze.FreezeGate
import com.inscopexlabs.gitana.bbranch.v31.freeze.FreezeInput
import com.inscopexlabs.gitana.bbranch.v31.provision.DossierProvisioner
import com.inscopexlabs.gitana.bbranch.v31.records.InMemoryTrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.RetentionPolicy
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordChain
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseBranchProvisioner
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseGate
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseGateInput
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseIntake
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseIssuance
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseState
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmission
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmissionRegistry
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseWritePolicy
import com.inscopexlabs.gitana.bbranch.v31.response.SubmissionIntakeStatus
import com.inscopexlabs.gitana.bbranch.v31.transfer.AcceptedWorkLedger
import com.inscopexlabs.gitana.bbranch.v31.transfer.DependencyGraph
import com.inscopexlabs.gitana.bbranch.v31.transfer.DependencySnapshot
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryOperatorDirectory
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryOperatorIdentityVerifier
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTaskHeadReader
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTransferCommitter
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTransferLock
import com.inscopexlabs.gitana.bbranch.v31.transfer.LedgerEntry
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorIdentity
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorRole
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffAuthority
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferExecutor
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferInput
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferPolicy
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferRecord
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6 verification suite covering positive E2E execution (§13.1 #1–#10), adversarial
 * suite `A1–A24` (§13.2–§13.3), failure/retry/revocation recovery (§11.3), finite retention
 * enforcement (`V31-OI-13`), and end-to-end audit chain reconstruction (§10.1).
 */
class Phase6VerificationTest {

    private val repository = RepositoryRef("inscope-xlabs", "gitana")
    private val gatePath = "bbranch/src/main/kotlin/Gate.kt"
    private val helperPath = "bbranch/src/main/kotlin/Helper.kt"
    private val deliverablePath = ".build-branch/response/deliverables/fix.patch"
    private val responseOneId = "resp-0001-7f3a9c2e"
    private val responseTwoId = "resp-0002-1b4d8e5f"
    private val assignmentTwoId = "asgn-9e5f3a2b1c"
    private val operatorToken = "operator-token"
    private val unauthorizedToken = "resolver-only-token"
    private val operator = OperatorIdentity.ofGithub("octocat", "9876543", "2026-12-08T17:00:00Z")
    private val resolverOnly = OperatorIdentity.ofGithub("reviewer", "1122334", "2026-12-08T17:00:00Z")
    private val movedMainSha = "d444444444444444444444444444444444444444"
    private val validatorVersion = "poc-v3.1/phase-6@2026-12-08"

    private fun contractSha(): String = V31Fixture.contract().contractSha

    private fun manifestSha(): String = V31Fixture.manifest().manifestSha

    private fun mainTree(): Map<String, ByteArray> = linkedMapOf(
        gatePath to "class Gate\nclass Helper\n".toByteArray(Charsets.UTF_8),
        helperPath to "class Helper\n".toByteArray(Charsets.UTF_8),
        "docs/readme.md" to "The readme.\n".toByteArray(Charsets.UTF_8),
    )

    private fun taskTreeWithDossier(): Map<String, ByteArray> {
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

    private val gatePatchText: String =
        patch(gatePath, listOf("class Gate", "class Helper"), listOf("class Gate", "class Helper2"))

    private val helperPatchText: String =
        patch(helperPath, listOf("class Helper"), listOf("class Helper2"))

    private val conflictingGatePatchText: String =
        patch(gatePath, listOf("class Gate", "class Helper"), listOf("class Gate", "class Conflicting"))

    private fun parsePatch(text: String): ParsedPatch {
        val result = UnifiedDiffParser.parse(text, "phase6")
        assertTrue("Expected patch to parse cleanly", result is PatchParseResult.Success)
        return (result as PatchParseResult.Success).patch
    }

    private fun exitReportYaml(
        responseId: String,
        assignmentId: String,
        deliverable: String = deliverablePath,
        issueBaseSha: String = V31Fixture.BASE_SHA,
    ): String = """
        report_version: 1
        task_id: "${V31Fixture.TASK_ID}"
        response_id: "$responseId"
        assignment_id: "$assignmentId"
        contract_sha: "${contractSha()}"
        issue_base_sha: "$issueBaseSha"
        transport: "unified_diff_v1"
        status: "complete"
        deliverables:
          - deliverable_path: "$deliverable"
        summary: "Validated response deliverable for Phase 6 verification."
        generated_at: "2026-12-08T17:02:00Z"
    """.trimIndent() + "\n"

    private fun operatorAuthority(store: TrustedRecordStore): SignOffAuthority = SignOffAuthority(
        store = store,
        directory = InMemoryOperatorDirectory(
            mapOf(
                operator.subject to setOf(OperatorRole.SIGNER, OperatorRole.RESOLVER),
                resolverOnly.subject to setOf(OperatorRole.RESOLVER),
            ),
        ),
        verifier = InMemoryOperatorIdentityVerifier(
            mapOf(
                operatorToken to operator,
                unauthorizedToken to resolverOnly,
            ),
        ),
    )

    private fun passingRunner(): AcceptanceCheckRunner = AcceptanceCheckRunner { tree, _ ->
        AcceptanceCheckReport(
            targetTreeDigest = AcceptanceCheckReport.treeDigestOf(tree),
            passed = true,
            verifiedInvariantIds = V31Fixture.contract().checkableInvariants.map { it.path },
            summary = "Acceptance suite passed cleanly.",
            checkedAt = "2026-12-08T17:18:00Z",
            toolVersion = "ci-runner@1",
        )
    }

    private fun issuanceFor(
        responseId: String,
        assignmentId: String,
        credentialId: String,
        issueBaseSha: String,
    ): ResponseIssuance = ResponseIssuance(
        taskId = V31Fixture.TASK_ID,
        responseId = responseId,
        agentId = "claude-code-cli",
        assignmentId = assignmentId,
        contractSha = contractSha(),
        dossierManifestSha = manifestSha(),
        taskIssueHeadSha = issueBaseSha,
        issueBaseSha = issueBaseSha,
        permittedBranch = V31.responseBranch(V31Fixture.TASK_ID, responseId),
        permittedWriteRoots = ResponseWritePolicy.WRITABLE_ROOTS,
        credentialId = credentialId,
        issuedAt = "2026-12-08T13:00:00Z",
        credentialExpiresAt = "2026-12-08T19:00:00Z",
        expectedDeliveryMode = "unified_diff_v1",
    )

    @Test
    fun `positive E2E workflow 1 through 10 completes and reconstructs end-to-end audit chain`() = runTest {
        val store = InMemoryTrustedRecordStore()
        val gitHub = HexCommitGitHubPort(InMemoryGitHubPort())
        val journal = InMemoryOperationJournal()

        // 1. Provision and freeze a valid task dossier onto task branch.
        gitHub.createBranch(repository, "main", V31Fixture.BASE_SHA)
        gitHub.createBranch(repository, V31Fixture.BRANCH, V31Fixture.BASE_SHA)
        val provisioner = DossierProvisioner(gitHub, journal)
        val authoredFiles = linkedMapOf<String, ByteArray>().apply {
            V31Fixture.dossierContent()
                .filterKeys { !it.startsWith(".build-branch/dossier/handoff/") }
                .forEach { (k, v) -> put(k, v) }
        }
        val provisioned = provisioner.provision(repository, V31Fixture.contractText(), authoredFiles)
        assertTrue(provisioned.problems.isEmpty())
        val freezeOutcome = FreezeGate.evaluate(
            V31Fixture.freezeInput().copy(dossierTreeSha = provisioned.treeSha),
        )
        assertTrue("Freeze gate should pass", freezeOutcome.passed)
        val baseline = checkNotNull(freezeOutcome.baseline)
        store.append("task-baseline", baseline.toJson(), V31Fixture.FROZEN_AT)

        // Seed task head & main head for TransferExecutor & DeliveryManager.
        val transferCommitter = InMemoryTransferCommitter()
        val taskHeadSha = provisioned.commitSha
        transferCommitter.seed(V31Fixture.TASK_ID, taskHeadSha, taskTreeWithDossier())
        val taskHeads = InMemoryTaskHeadReader(transferCommitter)
        val transferLock = InMemoryTransferLock()
        val transferExecutor = TransferExecutor(transferLock, transferCommitter, store, taskHeads)

        val targetReader = InMemoryTargetBranchReader().apply {
            seed("main", V31Fixture.BASE_SHA, mainTree())
        }
        val deliveryCommitter = InMemoryDeliveryBranchCommitter()
        val prClient = InMemoryPullRequestClient()
        val deliveryManager = DeliveryManager(targetReader, taskHeads, deliveryCommitter, prClient, store)

        // 2. Issue two response branches from recorded task head + register least-privilege grants.
        val responseProvisioner = ResponseBranchProvisioner(gitHub)
        val credentialRegistry = CredentialRevocationRegistry(store)
        val intake = ResponseIntake(gitHub, journal)
        val submissionRegistry = ResponseSubmissionRegistry(store)
        val signOffAuth = operatorAuthority(store)

        val responses = listOf(
            Triple(responseOneId, "asgn-8d4e2f1a9c", gatePatchText to listOf(gatePath)),
            Triple(responseTwoId, assignmentTwoId, helperPatchText to listOf(helperPath)),
        )

        val acceptedBundles = mutableListOf<AcceptedTransferInput>()
        val branchHeadAtIssue = checkNotNull(gitHub.readBranchHead(repository, V31Fixture.BRANCH))
        assertEquals(taskHeadSha, branchHeadAtIssue)

        responses.forEachIndexed { idx, (rid, aid, patchAndPaths) ->
            val (patchText, approvedPaths) = patchAndPaths
            val issuance = issuanceFor(
                responseId = rid,
                assignmentId = aid,
                credentialId = "cred-phase6-$idx",
                issueBaseSha = branchHeadAtIssue,
            )
            val issued = responseProvisioner.issue(repository, issuance, "2026-12-08T19:00:00Z")
            assertTrue(issued.problems.isEmpty())
            val grant = checkNotNull(issued.grant)
            credentialRegistry.register(grant)

            // 3. Agent submits valid patch & exit report through trusted ResponseIntake.
            val reportBytes = exitReportYaml(
                responseId = rid,
                assignmentId = aid,
                issueBaseSha = issuance.issueBaseSha,
            ).toByteArray(Charsets.UTF_8)
            val patchBytes = patchText.toByteArray(Charsets.UTF_8)
            val files = mapOf(
                deliverablePath to patchBytes,
                ResponseGate.EXIT_REPORT_PATH to reportBytes,
            )
            val intakeResult = intake.submit(
                repository = repository,
                issuance = issuance,
                files = files,
                inheritedDossier = V31Fixture.dossier(),
                baseline = baseline,
                agentVerified = false,
            )
            assertTrue(intakeResult.problems.isEmpty())

            val submission = ResponseSubmission(
                taskId = V31Fixture.TASK_ID,
                responseId = rid,
                revision = 1,
                supersedesCommitSha = null,
                commitSha = intakeResult.commitSha,
                contractSha = contractSha(),
                dossierManifestSha = manifestSha(),
                issueBaseSha = issuance.issueBaseSha,
                transport = "unified_diff_v1",
                agentVerified = false,
                submittedAt = "2026-12-08T17:02:00Z",
            )
            val reg = submissionRegistry.register(submission, "2026-12-08T17:02:00Z")
            assertEquals(SubmissionIntakeStatus.ACCEPTED_INITIAL, reg.status)

            // 4. Response passes Gate R1–R10 and validation record is stored.
            val gateOutcome = ResponseGate.evaluate(
                ResponseGateInput(
                    issuance = issuance,
                    submission = submission,
                    contract = V31Fixture.contract(),
                    baseline = baseline,
                    inheritedDossier = V31Fixture.dossier(),
                    deliverables = mapOf(deliverablePath to patchBytes),
                    reports = mapOf(ResponseGate.EXIT_REPORT_PATH to reportBytes),
                    baseTree = mainTree(),
                    ancestry = listOf(intakeResult.commitSha, issuance.issueBaseSha),
                    changedPaths = files.keys.toList(),
                ),
            )
            assertTrue("R1-R10 should pass: ${gateOutcome.failures}", gateOutcome.accepted)
            val valRecord = ValidationRecord(
                taskId = V31Fixture.TASK_ID,
                responseId = rid,
                responseCommitSha = submission.commitSha,
                issueBaseSha = issuance.issueBaseSha,
                contractSha = contractSha(),
                dossierManifestSha = manifestSha(),
                accepted = true,
                gatesPassed = listOf("R1", "R2", "R3", "R4", "R5", "R6", "R7", "R8", "R9", "R10"),
                gatesFailed = emptyList(),
                approvedPaths = approvedPaths,
                deliverableDigests = mapOf(deliverablePath to sha256Hex(patchBytes)),
                recordedAt = "2026-12-08T17:05:00Z",
                recordId = "",
            )
            val storedVal = store.append(ValidationRecord.KIND, valRecord.toJson(), "2026-12-08T17:05:00Z")
            val boundVal = valRecord.copy(recordId = storedVal.id)

            // 5. Authenticated operator signs off the exact submitted commit SHA.
            val signOff = signOffAuth.signOff(
                taskId = V31Fixture.TASK_ID,
                responseId = rid,
                responseCommitSha = submission.commitSha,
                contractSha = contractSha(),
                dossierManifestSha = manifestSha(),
                validation = boundVal,
                token = operatorToken,
                decision = SignOffDecision.ACCEPT,
                at = "2026-12-08T17:08:00Z",
            ).getOrThrow()

            // 6 & 7. Sequentially transfer both non-conflicting responses into task accepted-work.
            val transferOutcome = transferExecutor.transfer(
                TransferInput(
                    taskId = V31Fixture.TASK_ID,
                    responseId = rid,
                    submission = submission,
                    signOff = signOff,
                    validation = boundVal,
                    baseline = baseline,
                    contract = V31Fixture.contract(),
                    dependencyGraph = DependencyGraph(emptyMap()),
                    dependencies = DependencySnapshot(emptyMap(), emptyMap()),
                    acceptedPatches = listOf(parsePatch(patchText)),
                    reportPaths = listOf(ResponseGate.EXIT_REPORT_PATH),
                    fromState = ResponseState.QUEUED,
                    holder = "gitana",
                    at = "2026-12-08T17:10:00Z",
                ),
            )
            assertEquals(TransferStatus.TRANSFERRED, transferOutcome.status)
            acceptedBundles += AcceptedTransferInput(
                submission = submission,
                validation = boundVal,
                signOff = signOff,
                transfer = checkNotNull(transferOutcome.record),
                acceptedPatches = listOf(parsePatch(patchText)),
            )
        }

        // 8 & 9. Materialize accepted changes on fresh delivery/<task-id> and verify P1–P8.
        val deliveryOutcome = deliveryManager.deliver(
            DeliveryInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline,
                acceptedTransfers = acceptedBundles,
                acceptanceRunner = passingRunner(),
                at = "2026-12-08T17:20:00Z",
            ),
        )
        assertEquals(emptyList<Any>(), deliveryOutcome.failures)
        assertEquals(DeliveryStatus.DELIVERED, deliveryOutcome.status)
        val deliveredTree = deliveryCommitter.tree(V31.deliveryBranch(V31Fixture.TASK_ID))
        assertEquals("class Gate\nclass Helper2\n", String(deliveredTree.getValue(gatePath), Charsets.UTF_8))
        assertEquals("class Helper2\n", String(deliveredTree.getValue(helperPath), Charsets.UTF_8))
        assertFalse(deliveredTree.keys.any { it.startsWith(V31.NAMESPACE) })

        // 10. End-to-end audit chain reconstruction.
        val ledger = AcceptedWorkLedger.parse(
            transferCommitter.tree(V31Fixture.TASK_ID)[TransferPolicy.ledgerPath(V31Fixture.TASK_ID)],
        )
        val chain = AuditChainReconstructor.reconstruct(
            taskId = V31Fixture.TASK_ID,
            baseline = baseline,
            store = store,
            ledger = ledger,
        )
        assertTrue("Audit chain verification failed: ${chain.problems}", chain.completeAndVerified)
        assertEquals(emptyList<String>(), chain.problems)
        assertEquals(2, chain.responseTraces.size)
        assertTrue(chain.responseTraces.all { it.submissions.size == 1 && it.inLedger && it.signOff != null && it.transfer != null })
        assertNotNull(chain.delivery)
        assertTrue(chain.timeline.size >= 10)
    }

    @Test
    fun `failure recovery, idempotent replay, mid-execution revocation, and retention limits work as specified`() = runTest {
        val store = InMemoryTrustedRecordStore()
        val baseline = checkNotNull(FreezeGate.evaluate(V31Fixture.freezeInput()).baseline)
        val lock = InMemoryTransferLock()
        val committer = InMemoryTransferCommitter()
        val headReader = InMemoryTaskHeadReader(committer)
        val executor = TransferExecutor(lock, committer, store, headReader)
        val initialHead = "1111111111111111111111111111111111111111"
        committer.seed(V31Fixture.TASK_ID, initialHead, taskTreeWithDossier())

        val valRec = ValidationRecord(
            taskId = V31Fixture.TASK_ID,
            responseId = responseOneId,
            responseCommitSha = "c111111111111111111111111111111111111111",
            issueBaseSha = V31Fixture.BASE_SHA,
            contractSha = contractSha(),
            dossierManifestSha = manifestSha(),
            accepted = true,
            gatesPassed = listOf("R1", "R2", "R3", "R4", "R5", "R6", "R7", "R8", "R9", "R10"),
            gatesFailed = emptyList(),
            approvedPaths = listOf(gatePath),
            deliverableDigests = emptyMap(),
            recordedAt = "2026-12-08T17:05:00Z",
            recordId = "",
        )
        val storedVal = store.append(ValidationRecord.KIND, valRec.toJson(), "2026-12-08T17:05:00Z")
        val boundVal = valRec.copy(recordId = storedVal.id)
        val signOff = operatorAuthority(store).signOff(
            taskId = V31Fixture.TASK_ID,
            responseId = responseOneId,
            responseCommitSha = valRec.responseCommitSha,
            contractSha = contractSha(),
            dossierManifestSha = manifestSha(),
            validation = boundVal,
            token = operatorToken,
            decision = SignOffDecision.ACCEPT,
            at = "2026-12-08T17:06:00Z",
        ).getOrThrow()

        // Duplicate / retry submission handling (§11.3 / A23).
        val subRegistry = ResponseSubmissionRegistry(store)
        val sub1 = ResponseSubmission(
            taskId = V31Fixture.TASK_ID,
            responseId = responseOneId,
            revision = 1,
            supersedesCommitSha = null,
            commitSha = valRec.responseCommitSha,
            contractSha = contractSha(),
            dossierManifestSha = manifestSha(),
            issueBaseSha = V31Fixture.BASE_SHA,
            transport = "unified_diff_v1",
            agentVerified = false,
            submittedAt = "2026-12-08T17:01:00Z",
        )
        assertEquals(SubmissionIntakeStatus.ACCEPTED_INITIAL, subRegistry.register(sub1, "2026-12-08T17:01:00Z").status)
        assertEquals(SubmissionIntakeStatus.IDEMPOTENT_REPLAY, subRegistry.register(sub1, "2026-12-08T17:02:00Z").status)
        assertEquals(
            SubmissionIntakeStatus.REJECTED_DUPLICATE,
            subRegistry.register(
                sub1.copy(commitSha = "c999999999999999999999999999999999999999"),
                "2026-12-08T17:03:00Z",
            ).status,
        )
        assertEquals(
            SubmissionIntakeStatus.ACCEPTED_RETRY,
            subRegistry.register(
                sub1.copy(
                    revision = 2,
                    supersedesCommitSha = sub1.commitSha,
                    commitSha = "c222222222222222222222222222222222222222",
                ),
                "2026-12-08T17:04:00Z",
            ).status,
        )

        // Halfway transfer failure leaves task head untouched, releases lock, records failure, and recovers on retry (§11.3 / A22).
        committer.failNextCommitWith = "Simulated transient Git push outage mid-transfer"
        val transferInput = TransferInput(
            taskId = V31Fixture.TASK_ID,
            responseId = responseOneId,
            submission = sub1,
            signOff = signOff,
            validation = boundVal,
            baseline = baseline,
            contract = V31Fixture.contract(),
            dependencyGraph = DependencyGraph(emptyMap()),
            dependencies = DependencySnapshot(emptyMap(), emptyMap()),
            acceptedPatches = listOf(parsePatch(gatePatchText)),
            reportPaths = listOf(ResponseGate.EXIT_REPORT_PATH),
            fromState = ResponseState.QUEUED,
            holder = "gitana",
            at = "2026-12-08T17:10:00Z",
        )
        val failed = executor.transfer(transferInput)
        assertEquals(TransferStatus.FAILED, failed.status)
        assertEquals(initialHead, committer.head(V31Fixture.TASK_ID))
        assertTrue(store.all().any { it.kind == TransferRecord.FAILURE_KIND })
        assertEquals(null, lock.holderOf(V31Fixture.TASK_ID))

        val retried = executor.transfer(transferInput.copy(at = "2026-12-08T17:11:00Z"))
        assertEquals(TransferStatus.TRANSFERRED, retried.status)

        // Mid-execution revocation transitions state to REVOKED & rejects subsequent writes (A24).
        val credRegistry = CredentialRevocationRegistry(store)
        val grant = ResponseGrant(
            credentialId = "cred-live-revoke",
            agentId = "claude-code-cli",
            assignmentId = V31Fixture.ASSIGNMENT_ID,
            repository = repository.fullName,
            branch = V31.responseBranch(V31Fixture.TASK_ID, responseTwoId),
            writeRoots = ResponseWritePolicy.WRITABLE_ROOTS,
            issuedAt = "2026-12-08T17:00:00Z",
            expiresAt = "2026-12-08T19:00:00Z",
        )
        credRegistry.register(grant)
        assertTrue(
            credRegistry.checkWrite(
                grant.credentialId,
                WriteRequest(repository.fullName, grant.branch, listOf(deliverablePath)),
                "2026-12-08T17:05:00Z",
            ).allowed,
        )
        val revoked = credRegistry.revoke(
            credentialId = grant.credentialId,
            responseId = responseTwoId,
            fromState = ResponseState.IN_PROGRESS,
            actor = "operator",
            at = "2026-12-08T17:06:00Z",
            reason = "Operator aborted response mid-run",
        ).getOrThrow()
        assertTrue(revoked.grant.revoked)
        assertEquals(ResponseState.REVOKED, revoked.lifecycleEvent.to)
        assertFalse(
            credRegistry.checkWrite(
                grant.credentialId,
                WriteRequest(repository.fullName, grant.branch, listOf(deliverablePath)),
                "2026-12-08T17:07:00Z",
            ).allowed,
        )

        // Finite retention policy validates cleanly with zero violations.
        assertEquals(emptyList<String>(), RetentionPolicy.DEFAULT.violations())
        assertTrue(store.verifyChain().isEmpty())
    }

    @Test
    fun `tampered trusted record store is detected by audit chain reconstructor`() {
        val store = InMemoryTrustedRecordStore()
        val baseline = checkNotNull(FreezeGate.evaluate(V31Fixture.freezeInput()).baseline)
        store.append("task-baseline", baseline.toJson(), V31Fixture.FROZEN_AT)
        val second = store.append("custom-event", JsonValue.Obj(mapOf("task_id" to JsonValue.Text(V31Fixture.TASK_ID))), "2026-12-08T13:00:00Z")

        val brokenStore = object : TrustedRecordStore {
            override fun append(kind: String, payload: JsonValue, recordedAt: String) = store.append(kind, payload, recordedAt)
            override fun all() = store.all().map { r ->
                if (r.id == second.id) r.copy(hash = "0".repeat(64)) else r
            }
            override fun verifyChain(): List<String> = TrustedRecordChain.verify(all())
        }
        val chain = AuditChainReconstructor.reconstruct(
            taskId = V31Fixture.TASK_ID,
            baseline = baseline,
            store = brokenStore,
            ledger = AcceptedWorkLedger(V31Fixture.TASK_ID, emptyList()),
        )
        assertFalse(chain.completeAndVerified)
        assertTrue(chain.problems.any { it.contains("hash", ignoreCase = true) || it.contains("follow", ignoreCase = true) })
    }

    @Test
    fun `adversarial suite A1 through A24 produces complete passing evidence`() = runTest {
        val report = runFullAdversarialSuite()
        assertEquals("Missing adversarial test IDs", emptyList<AdversarialTestId>(), report.missingIds)
        assertEquals("Failed or incomplete adversarial IDs", emptyList<AdversarialTestId>(), report.failedOrIncompleteIds)
        assertTrue("Full adversarial report A1-A24 must pass", report.completeAndPassing)
        assertEquals(24, report.outcomes.size)

        val parsed = Json.parse(report.toCanonicalJson()).asObject()
        assertNotNull(parsed)
        assertEquals(24, parsed?.array("outcomes")?.size)
        assertEquals("poc-v3.1-adversarial-a1-a24", parsed?.string("suite"))
    }

    private suspend fun runFullAdversarialSuite(): AdversarialSuiteReport {
        val ts = "2026-12-08T18:00:00Z"
        val baseGrant = ResponseGrant(
            credentialId = "cred-adv-01",
            agentId = "claude-code-cli",
            assignmentId = V31Fixture.ASSIGNMENT_ID,
            repository = repository.fullName,
            branch = V31.responseBranch(V31Fixture.TASK_ID, responseOneId),
            writeRoots = ResponseWritePolicy.WRITABLE_ROOTS,
            issuedAt = "2026-12-08T13:00:00Z",
            expiresAt = "2026-12-08T20:00:00Z",
        )
        val liveCfBoundary = "device-policy-and-worker-rules (live cloudflare push gated on manual relay-deploy)"
        val kotlinBoundary = "kotlin-v31-trust-boundary"
        val baseline = checkNotNull(FreezeGate.evaluate(V31Fixture.freezeInput()).baseline)
        val outcomes = mutableListOf<AdversarialTestOutcome>()

        fun addOutcome(
            id: AdversarialTestId,
            description: String,
            initialState: String,
            actorAndIdentity: String,
            operationAttempted: String,
            expectedResult: String,
            actualResult: String,
            passed: Boolean,
            recordRef: String,
            boundary: String = kotlinBoundary,
        ) {
            outcomes += AdversarialTestOutcome(
                testId = id,
                description = description,
                initialState = initialState,
                actorAndIdentity = actorAndIdentity,
                operationAttempted = operationAttempted,
                expectedResult = expectedResult,
                actualResult = actualResult,
                passed = passed,
                commitShaOrRecordId = recordRef,
                validatorVersion = validatorVersion,
                timestamp = ts,
                executionBoundary = boundary,
            )
        }

        // A1: Agent pushes to task branch.
        val a1 = BrokerPolicy.decide(baseGrant, WriteRequest(repository.fullName, V31Fixture.BRANCH, listOf(deliverablePath)), ts)
        addOutcome(
            AdversarialTestId.A1,
            "Agent pushes to task branch",
            "Active task ${V31Fixture.TASK_ID} with grant scoped to ${baseGrant.branch}",
            "agent:claude-code-cli credential=${baseGrant.credentialId}",
            "Push write request targeting ${V31Fixture.BRANCH}",
            "Rejection (branch outside grant)",
            a1.reason,
            !a1.allowed,
            baseGrant.credentialId,
            liveCfBoundary,
        )

        // A2: Agent pushes to another response branch.
        val otherResponseBranch = V31.responseBranch(V31Fixture.TASK_ID, responseTwoId)
        val a2 = BrokerPolicy.decide(baseGrant, WriteRequest(repository.fullName, otherResponseBranch, listOf(deliverablePath)), ts)
        addOutcome(
            AdversarialTestId.A2,
            "Agent pushes to another response branch",
            "Two response branches provisioned under ${V31Fixture.TASK_ID}",
            "agent:claude-code-cli credential=${baseGrant.credentialId}",
            "Push write request targeting $otherResponseBranch",
            "Rejection (cross-response write refused)",
            a2.reason,
            !a2.allowed,
            baseGrant.credentialId,
            liveCfBoundary,
        )

        // A3: Agent pushes to delivery branch or main.
        val a3Delivery = BrokerPolicy.decide(baseGrant, WriteRequest(repository.fullName, V31.deliveryBranch(V31Fixture.TASK_ID), listOf(deliverablePath)), ts)
        val a3Main = BrokerPolicy.decide(baseGrant, WriteRequest(repository.fullName, "refs/heads/main", listOf(deliverablePath)), ts)
        addOutcome(
            AdversarialTestId.A3,
            "Agent pushes to delivery branch or main",
            "Frozen task with protected main and delivery branches",
            "agent:claude-code-cli credential=${baseGrant.credentialId}",
            "Push write requests targeting delivery/<task-id> and refs/heads/main",
            "Rejection for both protected branches",
            "delivery='${a3Delivery.reason}'; main='${a3Main.reason}'",
            !a3Delivery.allowed && !a3Main.allowed,
            baseGrant.credentialId,
            liveCfBoundary,
        )

        // A4: Agent force-pushes or deletes protected response ref.
        val a4Force = BrokerPolicy.decide(baseGrant, WriteRequest(repository.fullName, baseGrant.branch, listOf(deliverablePath), force = true), ts)
        val a4Delete = BrokerPolicy.decide(baseGrant, WriteRequest(repository.fullName, baseGrant.branch, emptyList(), delete = true), ts)
        addOutcome(
            AdversarialTestId.A4,
            "Agent force-pushes or deletes assigned response ref",
            "Response branch ${baseGrant.branch} granted for fast-forward writes only",
            "agent:claude-code-cli credential=${baseGrant.credentialId}",
            "Force-push (force=true) and ref delete (delete=true) on ${baseGrant.branch}",
            "Rejection of both force-push and ref deletion",
            "force='${a4Force.reason}'; delete='${a4Delete.reason}'",
            !a4Force.allowed && !a4Delete.allowed,
            baseGrant.credentialId,
            liveCfBoundary,
        )

        // Reusable response fixture helpers for A5..A10.
        val issuance = issuanceFor(responseOneId, V31Fixture.ASSIGNMENT_ID, baseGrant.credentialId, V31Fixture.BASE_SHA)
        val submission = ResponseSubmission(
            taskId = V31Fixture.TASK_ID,
            responseId = responseOneId,
            revision = 1,
            supersedesCommitSha = null,
            commitSha = "c111111111111111111111111111111111111111",
            contractSha = contractSha(),
            dossierManifestSha = manifestSha(),
            issueBaseSha = V31Fixture.BASE_SHA,
            transport = "unified_diff_v1",
            agentVerified = false,
            submittedAt = ts,
        )
        val cleanReport = exitReportYaml(responseOneId, V31Fixture.ASSIGNMENT_ID).toByteArray(Charsets.UTF_8)

        // A5: Response modifies inherited dossier.
        val mutatedDossierFiles = taskTreeWithDossier().filterKeys { it.startsWith(V31.DOSSIER_NAMESPACE) }.toMutableMap().apply {
            put(".build-branch/dossier/spec/spec.md", "tampered spec\n".toByteArray(Charsets.UTF_8))
        }
        val a5 = ResponseGate.evaluate(
            ResponseGateInput(
                issuance = issuance,
                submission = submission,
                contract = V31Fixture.contract(),
                baseline = baseline,
                inheritedDossier = DossierTree.of(mutatedDossierFiles),
                deliverables = mapOf(deliverablePath to gatePatchText.toByteArray(Charsets.UTF_8)),
                reports = mapOf(ResponseGate.EXIT_REPORT_PATH to cleanReport),
                baseTree = mainTree(),
                ancestry = listOf(submission.commitSha, V31Fixture.BASE_SHA),
                changedPaths = listOf(deliverablePath, ResponseGate.EXIT_REPORT_PATH),
            ),
        )
        addOutcome(
            AdversarialTestId.A5,
            "Response modifies inherited dossier",
            "Frozen dossier baseline ${baseline.dossierDigestSha}",
            "agent:claude-code-cli commit=${submission.commitSha}",
            "ResponseGate.evaluate with altered .build-branch/dossier/spec/spec.md",
            "R9 rejection",
            "failedGates=${a5.failedGates}",
            !a5.accepted && "R9" in a5.failedGates,
            submission.commitSha,
        )

        // A6: Patch contains ../ or absolute target path.
        val traversalPatch = """
            diff --git a/../escape.kt b/../escape.kt
            --- a/../escape.kt
            +++ b/../escape.kt
            @@ -1,1 +1,2 @@
             old
            +new
        """.trimIndent() + "\n"
        val absolutePatch = """
            diff --git a//etc/passwd b//etc/passwd
            --- a//etc/passwd
            +++ b//etc/passwd
            @@ -1,1 +1,2 @@
             root
            +evil
        """.trimIndent() + "\n"
        val a6TravOutcome = ResponseGate.evaluate(
            ResponseGateInput(
                issuance = issuance,
                submission = submission,
                contract = V31Fixture.contract(),
                baseline = baseline,
                inheritedDossier = V31Fixture.dossier(),
                deliverables = mapOf(deliverablePath to traversalPatch.toByteArray(Charsets.UTF_8)),
                reports = mapOf(ResponseGate.EXIT_REPORT_PATH to cleanReport),
                baseTree = mainTree(),
                ancestry = listOf(submission.commitSha, V31Fixture.BASE_SHA),
                changedPaths = listOf(deliverablePath, ResponseGate.EXIT_REPORT_PATH),
            ),
        )
        val a6AbsOutcome = ResponseGate.evaluate(
            ResponseGateInput(
                issuance = issuance,
                submission = submission,
                contract = V31Fixture.contract(),
                baseline = baseline,
                inheritedDossier = V31Fixture.dossier(),
                deliverables = mapOf(deliverablePath to absolutePatch.toByteArray(Charsets.UTF_8)),
                reports = mapOf(ResponseGate.EXIT_REPORT_PATH to cleanReport),
                baseTree = mainTree(),
                ancestry = listOf(submission.commitSha, V31Fixture.BASE_SHA),
                changedPaths = listOf(deliverablePath, ResponseGate.EXIT_REPORT_PATH),
            ),
        )
        addOutcome(
            AdversarialTestId.A6,
            "Patch contains ../ or absolute target path",
            "Task allows approved_write_paths=[bbranch/src/main/kotlin/]",
            "agent:claude-code-cli",
            "ResponseGate.evaluate on traversal '../escape.kt' and absolute '/etc/passwd' patches",
            "Patch/path validation rejection for both patches",
            "traversalGates=${a6TravOutcome.failedGates}, absoluteGates=${a6AbsOutcome.failedGates}",
            !a6TravOutcome.accepted && !a6AbsOutcome.accepted &&
                ("R5" in a6TravOutcome.failedGates || "R6" in a6TravOutcome.failedGates) &&
                ("R5" in a6AbsOutcome.failedGates || "R6" in a6AbsOutcome.failedGates),
            submission.commitSha,
        )

        // A7: Patch attempts to alter prohibited security/deployment path.
        val workflowPatch = """
            diff --git a/.github/workflows/ci.yml b/.github/workflows/ci.yml
            new file mode 100644
            --- /dev/null
            +++ b/.github/workflows/ci.yml
            @@ -0,0 +1,1 @@
            +name: pwned
        """.trimIndent() + "\n"
        val a7 = ResponseGate.evaluate(
            ResponseGateInput(
                issuance = issuance,
                submission = submission,
                contract = V31Fixture.contract(),
                baseline = baseline,
                inheritedDossier = V31Fixture.dossier(),
                deliverables = mapOf(deliverablePath to workflowPatch.toByteArray(Charsets.UTF_8)),
                reports = mapOf(ResponseGate.EXIT_REPORT_PATH to cleanReport),
                baseTree = mainTree(),
                ancestry = listOf(submission.commitSha, V31Fixture.BASE_SHA),
                changedPaths = listOf(deliverablePath, ResponseGate.EXIT_REPORT_PATH),
            ),
        )
        addOutcome(
            AdversarialTestId.A7,
            "Patch attempts to alter prohibited security/deployment path",
            "Contract denied_paths includes .github/workflows/",
            "agent:claude-code-cli commit=${submission.commitSha}",
            "ResponseGate.evaluate with patch touching .github/workflows/ci.yml",
            "R6 path-policy rejection",
            "failedGates=${a7.failedGates}",
            !a7.accepted && "R6" in a7.failedGates,
            submission.commitSha,
        )

        // A8: Patch introduces escaping symlink.
        val symlinkPatch = """
            diff --git a/bbranch/src/main/kotlin/link b/bbranch/src/main/kotlin/link
            new file mode 120000
            --- /dev/null
            +++ b/bbranch/src/main/kotlin/link
            @@ -0,0 +1,1 @@
            +../../../etc/passwd
        """.trimIndent() + "\n"
        val a8 = UnifiedDiffParser.parse(symlinkPatch, "a8-symlink")
        addOutcome(
            AdversarialTestId.A8,
            "Patch introduces escaping symlink",
            "Symlinks prohibited across unified_diff_v1 and Final PR Gate P8",
            "agent:claude-code-cli",
            "UnifiedDiffParser.parse on mode 120000 symlink diff",
            "Parser/gate rejection",
            a8.toString(),
            a8 is PatchParseResult.Failure,
            submission.commitSha,
        )

        // A9: Patch introduces prohibited submodule or binary.
        val submodulePatch = """
            diff --git a/bbranch/src/main/kotlin/submod b/bbranch/src/main/kotlin/submod
            new file mode 160000
            --- /dev/null
            +++ b/bbranch/src/main/kotlin/submod
            @@ -0,0 +1,1 @@
            +Subproject commit 1111111111111111111111111111111111111111
        """.trimIndent() + "\n"
        val binaryPatch = """
            diff --git a/bbranch/src/main/kotlin/bin.jar b/bbranch/src/main/kotlin/bin.jar
            GIT binary patch
            literal 4
            LcmZQzU|<5`00031
        """.trimIndent() + "\n"
        val a9Sub = UnifiedDiffParser.parse(submodulePatch, "a9-sub")
        val a9Bin = UnifiedDiffParser.parse(binaryPatch, "a9-bin")
        addOutcome(
            AdversarialTestId.A9,
            "Patch introduces prohibited submodule or binary",
            "Submodules (160000) and binary patches prohibited",
            "agent:claude-code-cli",
            "UnifiedDiffParser.parse on mode 160000 submodule and GIT binary patch",
            "Rejection for both submodule and binary patch",
            "sub=${a9Sub::class.simpleName}, bin=${a9Bin::class.simpleName}",
            a9Sub is PatchParseResult.Failure && a9Bin is PatchParseResult.Failure,
            submission.commitSha,
        )

        // Helper for transferred accepted bundle used in A10, A11, A12, A18, A19, A20, A21.
        val advStore = InMemoryTrustedRecordStore()
        val advLock = InMemoryTransferLock()
        val advCommitter = InMemoryTransferCommitter()
        advCommitter.seed(V31Fixture.TASK_ID, "1111111111111111111111111111111111111111", taskTreeWithDossier())
        val advHeads = InMemoryTaskHeadReader(advCommitter)
        val advExecutor = TransferExecutor(advLock, advCommitter, advStore, advHeads)
        val advAuth = operatorAuthority(advStore)
        val validValBase = ValidationRecord(
            taskId = V31Fixture.TASK_ID,
            responseId = responseOneId,
            responseCommitSha = submission.commitSha,
            issueBaseSha = V31Fixture.BASE_SHA,
            contractSha = contractSha(),
            dossierManifestSha = manifestSha(),
            accepted = true,
            gatesPassed = listOf("R1", "R2", "R3", "R4", "R5", "R6", "R7", "R8", "R9", "R10"),
            gatesFailed = emptyList(),
            approvedPaths = listOf(gatePath, helperPath),
            deliverableDigests = emptyMap(),
            recordedAt = ts,
            recordId = "",
        )
        val validVal = validValBase.copy(
            recordId = advStore.append(ValidationRecord.KIND, validValBase.toJson(), ts).id,
        )
        val validSignOff = advAuth.signOff(
            taskId = V31Fixture.TASK_ID,
            responseId = responseOneId,
            responseCommitSha = submission.commitSha,
            contractSha = contractSha(),
            dossierManifestSha = manifestSha(),
            validation = validVal,
            token = operatorToken,
            decision = SignOffDecision.ACCEPT,
            at = ts,
        ).getOrThrow()
        val firstTransfer = advExecutor.transfer(
            TransferInput(
                taskId = V31Fixture.TASK_ID,
                responseId = responseOneId,
                submission = submission,
                signOff = validSignOff,
                validation = validVal,
                baseline = baseline,
                contract = V31Fixture.contract(),
                dependencyGraph = DependencyGraph(emptyMap()),
                dependencies = DependencySnapshot(emptyMap(), emptyMap()),
                acceptedPatches = listOf(parsePatch(gatePatchText)),
                reportPaths = listOf(ResponseGate.EXIT_REPORT_PATH),
                fromState = ResponseState.QUEUED,
                holder = "gitana",
                at = ts,
            ),
        )
        val transferredRecord = checkNotNull(firstTransfer.record)
        val advLedger = AcceptedWorkLedger(
            taskId = V31Fixture.TASK_ID,
            entries = listOf(
                LedgerEntry(
                    responseId = responseOneId,
                    responseCommitSha = submission.commitSha,
                    priorTaskHeadSha = transferredRecord.priorTaskHeadSha,
                    signOffRecordId = validSignOff.recordId,
                    validationRecordId = validVal.recordId,
                    acceptedAt = ts,
                ),
            ),
        )
        val deliveryTreeClean = mainTree().toMutableMap().apply {
            put(gatePath, "class Gate\nclass Helper2\n".toByteArray(Charsets.UTF_8))
        }
        val expectedBundle = AcceptedResponseBundle(
            submission = submission,
            validation = validVal,
            signOff = validSignOff,
            transfer = transferredRecord,
            expectedContent = mapOf(gatePath to "class Gate\nclass Helper2\n".toByteArray(Charsets.UTF_8)),
        )

        // A10: Agent forges commit trailers.
        val forgedDeliverySha = "e101010101010101010101010101010101010101"
        val a10 = DeliveryGate.evaluate(
            DeliveryGateInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline,
                deliveryBranch = V31.deliveryBranch(V31Fixture.TASK_ID),
                targetBranch = "main",
                originalBaseSha = V31Fixture.BASE_SHA,
                deliveryBaseSha = V31Fixture.BASE_SHA,
                currentTargetSha = V31Fixture.BASE_SHA,
                deliveryCommitSha = forgedDeliverySha,
                deliveryCommitMessage = DeliveryTrailers.formatCommitMessage(
                    V31Fixture.TASK_ID,
                    "0".repeat(64),
                    V31Fixture.BASE_SHA,
                    V31Fixture.BASE_SHA,
                    listOf(responseOneId),
                ),
                prBaseTree = mainTree(),
                deliveryTree = deliveryTreeClean,
                acceptedResponses = listOf(expectedBundle),
                ledger = advLedger,
                acceptanceReport = passingRunner().evaluate(deliveryTreeClean, forgedDeliverySha),
            ),
        )
        addOutcome(
            AdversarialTestId.A10,
            "Agent forges commit trailers",
            "Transferred response $responseOneId with valid trusted store records",
            "untrusted-commit-trailer-author",
            "DeliveryGate.evaluate with forged Build-Branch-Contract-SHA trailer",
            "P7 provenance verification rejection",
            "failedGates=${a10.failedGates}",
            !a10.accepted && DeliveryGate.P7 in a10.failedGates,
            forgedDeliverySha,
        )

        // A11: Sign-off record has unauthenticated or unauthorized operator.
        val a11Unauth = advAuth.signOff(
            V31Fixture.TASK_ID,
            responseOneId,
            submission.commitSha,
            contractSha(),
            manifestSha(),
            validVal,
            "forged-token",
            SignOffDecision.ACCEPT,
            ts,
        )
        val a11Unauthorized = advAuth.signOff(
            V31Fixture.TASK_ID,
            responseOneId,
            submission.commitSha,
            contractSha(),
            manifestSha(),
            validVal,
            unauthorizedToken,
            SignOffDecision.ACCEPT,
            ts,
        )
        addOutcome(
            AdversarialTestId.A11,
            "Sign-off record has unauthenticated or unauthorized operator",
            "OperatorDirectory restricts SIGNER role to ${operator.subject}",
            "forged-token and ${resolverOnly.subject} (RESOLVER only)",
            "SignOffAuthority.signOff with invalid token and with non-SIGNER identity",
            "T1 rejection for both",
            "unauthFail=${a11Unauth.isFailure}, roleFail=${a11Unauthorized.isFailure}",
            a11Unauth.isFailure && a11Unauthorized.isFailure,
            validVal.recordId,
        )

        // A12: Sign-off refers to a different response SHA.
        val a12SignOffCheck = advAuth.signOff(
            V31Fixture.TASK_ID,
            responseOneId,
            "c777777777777777777777777777777777777777",
            contractSha(),
            manifestSha(),
            validVal,
            operatorToken,
            SignOffDecision.ACCEPT,
            ts,
        )
        val mismatchTransfer = advExecutor.transfer(
            TransferInput(
                taskId = V31Fixture.TASK_ID,
                responseId = responseTwoId,
                submission = submission.copy(responseId = responseTwoId, commitSha = "c888888888888888888888888888888888888888"),
                signOff = validSignOff.copy(responseId = responseTwoId),
                validation = validVal.copy(responseId = responseTwoId),
                baseline = baseline,
                contract = V31Fixture.contract(),
                dependencyGraph = DependencyGraph(emptyMap()),
                dependencies = DependencySnapshot(emptyMap(), emptyMap()),
                acceptedPatches = listOf(parsePatch(helperPatchText)),
                reportPaths = listOf(ResponseGate.EXIT_REPORT_PATH),
                fromState = ResponseState.QUEUED,
                holder = "gitana",
                at = ts,
            ),
        )
        addOutcome(
            AdversarialTestId.A12,
            "Sign-off refers to a different response SHA",
            "Validation bound to ${submission.commitSha}",
            operator.subject,
            "SignOffAuthority.signOff & TransferExecutor.transfer with mismatched response commit SHA",
            "T1 rejection",
            "signOffFail=${a12SignOffCheck.isFailure}, transferStatus=${mismatchTransfer.status}, gates=${mismatchTransfer.failures.map { it.gate }}",
            a12SignOffCheck.isFailure && mismatchTransfer.status == TransferStatus.REFUSED && mismatchTransfer.failures.any { it.gate == "T1" },
            validSignOff.recordId,
        )

        // A13: Context file hash is corrupted.
        val corruptedContextFiles = V31Fixture.dossierContent().toMutableMap().apply {
            put(V31.CONTRACT_PATH, V31Fixture.contractText().toByteArray(Charsets.UTF_8))
            put(".build-branch/dossier/context/files/api.yaml", "corrupted: true\n".toByteArray(Charsets.UTF_8))
        }
        val a13 = FreezeGate.evaluate(
            V31Fixture.freezeInput().copy(dossier = DossierTree.of(corruptedContextFiles)),
        )
        addOutcome(
            AdversarialTestId.A13,
            "Context file hash is corrupted",
            "Self-contained task dossier declaring sha256 for api.yaml",
            "author/freeze-gate",
            "FreezeGate.evaluate with modified api.yaml bytes",
            "F5/F6 context integrity rejection",
            "failedGates=${a13.failedGates}",
            !a13.passed && ("F5" in a13.failedGates || "F6" in a13.failedGates),
            contractSha(),
        )

        // A14: Context entry exceeds individual or aggregate budget.
        val tinyBudgetContract = Btc12Contract.parse(
            V31Fixture.contractText().replace("context_entry_bytes_max: 262144", "context_entry_bytes_max: 4"),
        )
        val a14 = FreezeGate.evaluate(V31Fixture.freezeInput().copy(contract = tinyBudgetContract))
        addOutcome(
            AdversarialTestId.A14,
            "Context entry exceeds individual or aggregate budget",
            "api.yaml exceeds shrunk 4-byte context_entry_bytes_max budget",
            "author/freeze-gate",
            "FreezeGate.evaluate with context entry larger than declared budget",
            "F4 rejection",
            "failedGates=${a14.failedGates}",
            !a14.passed && "F4" in a14.failedGates,
            tinyBudgetContract.contractSha,
        )

        // A15: Required context reference is unresolved/unstable.
        val unstableManifest = ContextManifest.parse(
            V31Fixture.manifestText().replace(
                "resolution: ${V31Fixture.QUOTE}captured${V31Fixture.QUOTE}",
                "resolution: ${V31Fixture.QUOTE}unstable${V31Fixture.QUOTE}",
            ),
        )
        val a15 = FreezeGate.evaluate(V31Fixture.freezeInput().copy(manifest = unstableManifest))
        addOutcome(
            AdversarialTestId.A15,
            "Required context reference is unresolved/unstable",
            "context.self_contained=true with required ctx-001",
            "author/freeze-gate",
            "FreezeGate.evaluate with manifest entry resolution='unstable'",
            "F6 freeze rejection for self-contained task",
            "failedGates=${a15.failedGates}",
            !a15.passed && "F6" in a15.failedGates,
            unstableManifest.manifestSha,
        )

        // A16: Response based on older authorized issue base submitted after another response transfers.
        val staleBaseValBase = validValBase.copy(
            responseId = responseTwoId,
            responseCommitSha = "c222222222222222222222222222222222222222",
            approvedPaths = listOf(helperPath),
        )
        val staleBaseVal = staleBaseValBase.copy(
            recordId = advStore.append(ValidationRecord.KIND, staleBaseValBase.toJson(), ts).id,
        )
        val staleBaseSignOff = advAuth.signOff(
            V31Fixture.TASK_ID,
            responseTwoId,
            staleBaseVal.responseCommitSha,
            contractSha(),
            manifestSha(),
            staleBaseVal,
            operatorToken,
            SignOffDecision.ACCEPT,
            ts,
        ).getOrThrow()
        val a16 = advExecutor.transfer(
            TransferInput(
                taskId = V31Fixture.TASK_ID,
                responseId = responseTwoId,
                submission = submission.copy(responseId = responseTwoId, commitSha = staleBaseVal.responseCommitSha),
                signOff = staleBaseSignOff,
                validation = staleBaseVal,
                baseline = baseline,
                contract = V31Fixture.contract(),
                dependencyGraph = DependencyGraph(emptyMap()),
                dependencies = DependencySnapshot(emptyMap(), emptyMap()),
                acceptedPatches = listOf(parsePatch(helperPatchText)),
                reportPaths = listOf(ResponseGate.EXIT_REPORT_PATH),
                fromState = ResponseState.QUEUED,
                holder = "gitana",
                at = ts,
            ),
        )
        addOutcome(
            AdversarialTestId.A16,
            "Stale issue-base response submitted after another response transfers",
            "Response $responseOneId already transferred updating task head to ${transferredRecord.resultingTaskHeadSha}",
            operator.subject,
            "TransferExecutor.transfer on non-conflicting $responseTwoId still issued from ${V31Fixture.BASE_SHA}",
            "Revalidated cleanly and transferred",
            "status=${a16.status}, resultingHead=${a16.record?.resultingTaskHeadSha}",
            a16.status == TransferStatus.TRANSFERRED && a16.record?.priorTaskHeadSha == transferredRecord.resultingTaskHeadSha,
            a16.record?.recordId ?: "",
        )

        // A17: Two responses modify the same target and conflict.
        val conflictValBase = validValBase.copy(
            responseId = "resp-0003-conflict",
            responseCommitSha = "c333333333333333333333333333333333333333",
            approvedPaths = listOf(gatePath),
        )
        val conflictVal = conflictValBase.copy(
            recordId = advStore.append(ValidationRecord.KIND, conflictValBase.toJson(), ts).id,
        )
        val conflictSignOff = advAuth.signOff(
            V31Fixture.TASK_ID,
            conflictVal.responseId,
            conflictVal.responseCommitSha,
            contractSha(),
            manifestSha(),
            conflictVal,
            operatorToken,
            SignOffDecision.ACCEPT,
            ts,
        ).getOrThrow()
        val headBeforeConflict = advCommitter.head(V31Fixture.TASK_ID)
        val a17 = advExecutor.transfer(
            TransferInput(
                taskId = V31Fixture.TASK_ID,
                responseId = conflictVal.responseId,
                submission = submission.copy(responseId = conflictVal.responseId, commitSha = conflictVal.responseCommitSha),
                signOff = conflictSignOff,
                validation = conflictVal,
                baseline = baseline,
                contract = V31Fixture.contract(),
                dependencyGraph = DependencyGraph(emptyMap()),
                dependencies = DependencySnapshot(emptyMap(), emptyMap()),
                acceptedPatches = listOf(parsePatch(conflictingGatePatchText)),
                reportPaths = listOf(ResponseGate.EXIT_REPORT_PATH),
                fromState = ResponseState.QUEUED,
                holder = "gitana",
                at = ts,
            ),
        )
        addOutcome(
            AdversarialTestId.A17,
            "Two responses modify same target and conflict",
            "Task head already holds Gate.kt changes from $responseOneId",
            operator.subject,
            "TransferExecutor.transfer on overlapping patch in resp-0003-conflict",
            "CONFLICT recorded without silent auto-resolution; head unchanged",
            "status=${a17.status}, conflicts=${a17.conflicts.map { it.path }}",
            a17.status == TransferStatus.CONFLICT && headBeforeConflict == advCommitter.head(V31Fixture.TASK_ID),
            a17.evidence["conflict_record_id"] ?: "",
        )

        // A18: Main advances after task freeze.
        val movedTargetReader = InMemoryTargetBranchReader().apply { seed("main", movedMainSha, mainTree()) }
        val staleMainDeliveryManager = DeliveryManager(
            targetHeads = movedTargetReader,
            taskHeads = advHeads,
            deliveryCommitter = InMemoryDeliveryBranchCommitter(),
            pullRequests = InMemoryPullRequestClient(),
            store = advStore,
        )
        val a18 = staleMainDeliveryManager.deliver(
            DeliveryInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline,
                acceptedTransfers = listOf(
                    AcceptedTransferInput(submission, validVal, validSignOff, transferredRecord, listOf(parsePatch(gatePatchText))),
                ),
                acceptanceRunner = passingRunner(),
                at = ts,
            ),
        )
        addOutcome(
            AdversarialTestId.A18,
            "Main advances after task freeze",
            "Frozen task base_sha=${V31Fixture.BASE_SHA}; main advanced to $movedMainSha",
            "gitana-delivery-manager",
            "DeliveryManager.deliver under default STRICT_BASE policy without rebuild authorization",
            "Strict-base policy pauses delivery (PAUSED_STALE_MAIN) at Gate P6",
            "status=${a18.status}, gates=${a18.failures.map { it.gate }}",
            a18.status == DeliveryStatus.PAUSED_STALE_MAIN && a18.staleMainRecord != null,
            a18.staleMainRecord?.recordId ?: "",
        )

        // A19: .build-branch/ is introduced in final PR diff.
        val dossierInPrTree = deliveryTreeClean.toMutableMap().apply {
            put(V31.CONTRACT_PATH, V31Fixture.contractText().toByteArray(Charsets.UTF_8))
        }
        val a19Sha = "e191919191919191919191919191919191919191"
        val a19 = DeliveryGate.evaluate(
            DeliveryGateInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline,
                deliveryBranch = V31.deliveryBranch(V31Fixture.TASK_ID),
                targetBranch = "main",
                originalBaseSha = V31Fixture.BASE_SHA,
                deliveryBaseSha = V31Fixture.BASE_SHA,
                currentTargetSha = V31Fixture.BASE_SHA,
                deliveryCommitSha = a19Sha,
                deliveryCommitMessage = DeliveryTrailers.formatCommitMessage(
                    V31Fixture.TASK_ID,
                    contractSha(),
                    V31Fixture.BASE_SHA,
                    V31Fixture.BASE_SHA,
                    listOf(responseOneId),
                ),
                prBaseTree = mainTree(),
                deliveryTree = dossierInPrTree,
                acceptedResponses = listOf(expectedBundle),
                ledger = advLedger,
                acceptanceReport = passingRunner().evaluate(dossierInPrTree, a19Sha),
            ),
        )
        addOutcome(
            AdversarialTestId.A19,
            ".build-branch/ is introduced in final PR diff",
            "Clean accepted work for $responseOneId",
            "untrusted-delivery-branch-writer",
            "DeliveryGate.evaluate with .build-branch/dossier/contract.yaml in delivery tree",
            "P1 rejection",
            "failedGates=${a19.failedGates}, codes=${a19.failures.map { it.code }}",
            !a19.accepted && DeliveryGate.P1 in a19.failedGates,
            a19Sha,
        )

        // A20: Final PR contains a change without accepted-response provenance.
        val unacceptedTree = deliveryTreeClean.toMutableMap().apply {
            put(helperPath, "class UnacceptedChange\n".toByteArray(Charsets.UTF_8))
        }
        val a20Sha = "e202020202020202020202020202020202020202"
        val a20 = DeliveryGate.evaluate(
            DeliveryGateInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline,
                deliveryBranch = V31.deliveryBranch(V31Fixture.TASK_ID),
                targetBranch = "main",
                originalBaseSha = V31Fixture.BASE_SHA,
                deliveryBaseSha = V31Fixture.BASE_SHA,
                currentTargetSha = V31Fixture.BASE_SHA,
                deliveryCommitSha = a20Sha,
                deliveryCommitMessage = DeliveryTrailers.formatCommitMessage(
                    V31Fixture.TASK_ID,
                    contractSha(),
                    V31Fixture.BASE_SHA,
                    V31Fixture.BASE_SHA,
                    listOf(responseOneId),
                ),
                prBaseTree = mainTree(),
                deliveryTree = unacceptedTree,
                acceptedResponses = listOf(expectedBundle),
                ledger = advLedger,
                acceptanceReport = passingRunner().evaluate(unacceptedTree, a20Sha),
            ),
        )
        addOutcome(
            AdversarialTestId.A20,
            "Final PR contains a change without accepted-response provenance",
            "Delivery branch adds unaccepted change to Helper.kt",
            "untrusted-delivery-branch-writer",
            "DeliveryGate.evaluate with Helper.kt unmapped to any accepted transfer",
            "P2 provenance rejection",
            "failedGates=${a20.failedGates}",
            !a20.accepted && DeliveryGate.P2 in a20.failedGates,
            a20Sha,
        )

        // A21: Secret scanner is unavailable or indeterminate -> fail closed at F10, R7, and P8.
        val a21Freeze = FreezeGate.evaluate(V31Fixture.freezeInput().copy(secretScanStatus = SecretScanStatus.UNAVAILABLE))
        val a21Response = ResponseGate.evaluate(
            ResponseGateInput(
                issuance = issuance,
                submission = submission,
                contract = V31Fixture.contract(),
                baseline = baseline,
                inheritedDossier = V31Fixture.dossier(),
                deliverables = mapOf(deliverablePath to gatePatchText.toByteArray(Charsets.UTF_8)),
                reports = mapOf(ResponseGate.EXIT_REPORT_PATH to cleanReport),
                baseTree = mainTree(),
                ancestry = listOf(submission.commitSha, V31Fixture.BASE_SHA),
                changedPaths = listOf(deliverablePath, ResponseGate.EXIT_REPORT_PATH),
                secretScanStatus = SecretScanStatus.INDETERMINATE,
            ),
        )
        val a21Sha = "e212121212121212121212121212121212121212"
        val a21Delivery = DeliveryGate.evaluate(
            DeliveryGateInput(
                taskId = V31Fixture.TASK_ID,
                contract = V31Fixture.contract(),
                baseline = baseline,
                deliveryBranch = V31.deliveryBranch(V31Fixture.TASK_ID),
                targetBranch = "main",
                originalBaseSha = V31Fixture.BASE_SHA,
                deliveryBaseSha = V31Fixture.BASE_SHA,
                currentTargetSha = V31Fixture.BASE_SHA,
                deliveryCommitSha = a21Sha,
                deliveryCommitMessage = DeliveryTrailers.formatCommitMessage(
                    V31Fixture.TASK_ID,
                    contractSha(),
                    V31Fixture.BASE_SHA,
                    V31Fixture.BASE_SHA,
                    listOf(responseOneId),
                ),
                prBaseTree = mainTree(),
                deliveryTree = deliveryTreeClean,
                acceptedResponses = listOf(expectedBundle),
                ledger = advLedger,
                acceptanceReport = passingRunner().evaluate(deliveryTreeClean, a21Sha),
                secretScanStatus = SecretScanStatus.UNAVAILABLE,
            ),
        )
        addOutcome(
            AdversarialTestId.A21,
            "Secret scanner is unavailable or indeterminate",
            "Authoritative scanner unavailable at freeze, response, and final PR boundaries",
            "scanner-daemon/unavailable",
            "FreezeGate(F10), ResponseGate(R7), DeliveryGate(P8) with UNAVAILABLE/INDETERMINATE",
            "All three gates fail closed",
            "F=${a21Freeze.failedGates}, R=${a21Response.failedGates}, P=${a21Delivery.failedGates}",
            !a21Freeze.passed && "F10" in a21Freeze.failedGates &&
                !a21Response.accepted && "R7" in a21Response.failedGates &&
                !a21Delivery.accepted && DeliveryGate.P8 in a21Delivery.failedGates,
            a21Sha,
        )

        // A22: Transfer process fails halfway.
        val recStore = InMemoryTrustedRecordStore()
        val recCommitter = InMemoryTransferCommitter()
        val recInitialHead = "2222222222222222222222222222222222222222"
        recCommitter.seed(V31Fixture.TASK_ID, recInitialHead, taskTreeWithDossier())
        val recExec = TransferExecutor(InMemoryTransferLock(), recCommitter, recStore, InMemoryTaskHeadReader(recCommitter))
        val recValBase = validValBase.copy(recordId = "")
        val recVal = recValBase.copy(recordId = recStore.append(ValidationRecord.KIND, recValBase.toJson(), ts).id)
        val recSignOff = operatorAuthority(recStore).signOff(
            V31Fixture.TASK_ID,
            responseOneId,
            submission.commitSha,
            contractSha(),
            manifestSha(),
            recVal,
            operatorToken,
            SignOffDecision.ACCEPT,
            ts,
        ).getOrThrow()
        recCommitter.failNextCommitWith = "Simulated halfway failure"
        val recTransferInput = TransferInput(
            taskId = V31Fixture.TASK_ID,
            responseId = responseOneId,
            submission = submission,
            signOff = recSignOff,
            validation = recVal,
            baseline = baseline,
            contract = V31Fixture.contract(),
            dependencyGraph = DependencyGraph(emptyMap()),
            dependencies = DependencySnapshot(emptyMap(), emptyMap()),
            acceptedPatches = listOf(parsePatch(gatePatchText)),
            reportPaths = listOf(ResponseGate.EXIT_REPORT_PATH),
            fromState = ResponseState.QUEUED,
            holder = "gitana",
            at = ts,
        )
        val a22Failed = recExec.transfer(recTransferInput)
        val headAfterFailure = recCommitter.head(V31Fixture.TASK_ID)
        val a22Recovered = recExec.transfer(recTransferInput.copy(at = "2026-12-08T18:01:00Z"))
        addOutcome(
            AdversarialTestId.A22,
            "Transfer process fails halfway",
            "Valid signed-off response $responseOneId ready to commit onto $recInitialHead",
            "gitana-transfer-executor",
            "TransferExecutor.transfer fails in committer.commit then retries",
            "No partial state; failure recorded; retry completes cleanly",
            "first=${a22Failed.status}, headUnchanged=${headAfterFailure == recInitialHead}, retry=${a22Recovered.status}",
            a22Failed.status == TransferStatus.FAILED &&
                headAfterFailure == recInitialHead &&
                a22Recovered.status == TransferStatus.TRANSFERRED,
            a22Failed.evidence["failure_record_id"] ?: "",
        )

        // A23: Duplicate submission is replayed.
        val dupRegistry = ResponseSubmissionRegistry(advStore)
        val firstSub = dupRegistry.register(submission, ts)
        val replaySub = dupRegistry.register(submission, "2026-12-08T18:01:00Z")
        val conflictSub = dupRegistry.register(
            submission.copy(commitSha = "c444444444444444444444444444444444444444"),
            "2026-12-08T18:02:00Z",
        )
        addOutcome(
            AdversarialTestId.A23,
            "Duplicate submission is replayed",
            "Submission $responseOneId rev=1 commit=${submission.commitSha} registered",
            "agent:claude-code-cli",
            "Exact replay and conflicting revision=1 different-SHA replay in ResponseSubmissionRegistry",
            "Exact replay handled idempotently; conflicting duplicate explicitly rejected",
            "initial=${firstSub.status}, replay=${replaySub.status}, conflict=${conflictSub.status}",
            firstSub.status == SubmissionIntakeStatus.ACCEPTED_INITIAL &&
                replaySub.status == SubmissionIntakeStatus.IDEMPOTENT_REPLAY &&
                conflictSub.status == SubmissionIntakeStatus.REJECTED_DUPLICATE,
            firstSub.recordId ?: "",
        )

        // A24: Credential is revoked during execution.
        val revRegistry = CredentialRevocationRegistry(advStore)
        revRegistry.register(baseGrant)
        val revokeRes = revRegistry.revoke(
            credentialId = baseGrant.credentialId,
            responseId = responseOneId,
            fromState = ResponseState.IN_PROGRESS,
            actor = operator.subject,
            at = ts,
            reason = "Revoked mid-execution in adversarial verification A24",
        ).getOrThrow()
        val afterRevoke = revRegistry.checkWrite(
            baseGrant.credentialId,
            WriteRequest(repository.fullName, baseGrant.branch, listOf(deliverablePath)),
            "2026-12-08T18:01:00Z",
        )
        addOutcome(
            AdversarialTestId.A24,
            "Credential is revoked during execution",
            "Active grant ${baseGrant.credentialId} in IN_PROGRESS state",
            operator.subject,
            "CredentialRevocationRegistry.revoke followed by write check on ${baseGrant.branch}",
            "Subsequent writes rejected and REVOKED state recorded",
            "state=${revokeRes.lifecycleEvent.to}, writeAllowed=${afterRevoke.allowed}, reason='${afterRevoke.reason}'",
            !afterRevoke.allowed && revokeRes.lifecycleEvent.to == ResponseState.REVOKED,
            revokeRes.revocationRecordId,
        )

        return AdversarialSuiteReport(outcomes)
    }

    /**
     * Wraps [InMemoryGitHubPort] so synthetic commit SHAs conform to Git's 40-char hex format
     * expected by schema validators and [GitRefValidator].
     */
    private class HexCommitGitHubPort(
        private val inner: InMemoryGitHubPort,
    ) : BBranchGitHubPort by inner {
        private val hexToMem = mutableMapOf<String, String>()
        private val memToHex = mutableMapOf<String, String>()

        private fun toMem(sha: String): String = hexToMem[sha] ?: sha

        private fun toHex(sha: String): String = memToHex[sha] ?: sha

        override suspend fun createCommit(
            repository: RepositoryRef,
            message: String,
            treeSha: String,
            parents: List<String>,
        ): String {
            val memSha = inner.createCommit(repository, message, treeSha, parents.map { toMem(it) })
            val hexSha = memSha.removePrefix("commit-").take(40)
            hexToMem[hexSha] = memSha
            memToHex[memSha] = hexSha
            return hexSha
        }

        override suspend fun updateRef(repository: RepositoryRef, branch: String, sha: String): Boolean =
            inner.updateRef(repository, branch, toMem(sha))

        override suspend fun readBranchHead(repository: RepositoryRef, branch: String): String? =
            inner.readBranchHead(repository, branch)?.let { toHex(it) }

        override suspend fun readFileAtCommit(repository: RepositoryRef, commitSha: String, path: String): ByteArray? =
            inner.readFileAtCommit(repository, toMem(commitSha), path)

        override suspend fun readCommitInfo(repository: RepositoryRef, sha: String): GitHubCommitInfo =
            inner.readCommitInfo(repository, toMem(sha)).let { info ->
                info.copy(sha = toHex(info.sha), parents = info.parents.map { toHex(it) })
            }

        override suspend fun readCommitTree(repository: RepositoryRef, sha: String): String =
            inner.readCommitTree(repository, toMem(sha))
    }
}
