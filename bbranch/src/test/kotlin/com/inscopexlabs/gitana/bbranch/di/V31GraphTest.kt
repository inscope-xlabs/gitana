package com.inscopexlabs.gitana.bbranch.di

import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.FileOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.v31.Budgets
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import com.inscopexlabs.gitana.bbranch.v31.delivery.InMemoryDeliveryBranchCommitter
import com.inscopexlabs.gitana.bbranch.v31.delivery.InMemoryPullRequestClient
import com.inscopexlabs.gitana.bbranch.v31.delivery.InMemoryTargetBranchReader
import com.inscopexlabs.gitana.bbranch.v31.delivery.StructuralAcceptanceRunner
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubDeliveryBranchCommitter
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubOperatorIdentityVerifier
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubPullRequestClient
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubTargetBranchReader
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubTaskHeadReader
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubTransferCommitter
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.transfer.FileOperatorDirectory
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryOperatorDirectory
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryOperatorIdentityVerifier
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTaskHeadReader
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTransferCommitter
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import com.inscopexlabs.gitana.bbranch.v31.workflow.PatternSecretScanner
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

/**
 * Tests for the composition root of the POC v3.1 services.
 */
class V31GraphTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `provider-only services are built and the trusted paths stay absent without adapters`() {
        val graph = V31Graph(FakeGitHubPort(), InMemoryOperationJournal(), folder.newFolder("v31"))

        assertNotNull(graph.dossierProvisioner)
        assertNotNull(graph.responseBranchProvisioner)
        assertNotNull(graph.responseIntake)
        assertNotNull(graph.trustedRecords)
        assertNull(graph.signOffAuthority)
        assertNull(graph.rebuildAuthority)
        assertNull(graph.transferExecutor)
        assertNull(graph.deliveryManager)
        assertEquals(
            listOf(
                "taskHeads",
                "transferCommitter",
                "targetHeads",
                "deliveryCommitter",
                "pullRequests",
                "operatorVerifier",
                "operatorDirectory",
            ),
            graph.missingAdapters,
        )
    }

    @Test
    fun `every trusted path is built when all adapters are supplied`() {
        val committer = InMemoryTransferCommitter()
        val adapters = V31Adapters(
            taskHeads = InMemoryTaskHeadReader(committer),
            transferCommitter = committer,
            targetHeads = InMemoryTargetBranchReader(),
            deliveryCommitter = InMemoryDeliveryBranchCommitter(),
            pullRequests = InMemoryPullRequestClient(),
            operatorVerifier = InMemoryOperatorIdentityVerifier(emptyMap()),
            operatorDirectory = InMemoryOperatorDirectory(emptyMap()),
        )

        val graph = V31Graph(FakeGitHubPort(), InMemoryOperationJournal(), folder.newFolder("v31"), adapters)

        assertNotNull(graph.signOffAuthority)
        assertNotNull(graph.rebuildAuthority)
        assertNotNull(graph.transferExecutor)
        assertNotNull(graph.deliveryManager)
        assertTrue(graph.missingAdapters.isEmpty())
    }

    @Test
    fun `the real adapters build every trusted path of the graph`() {
        val fake = FakeGitHubPort()
        val journal = InMemoryOperationJournal()
        val directory = FileOperatorDirectory(File(folder.newFolder("operators"), "operators.json"))
        val graph = V31Graph(
            gitHub = fake,
            journal = journal,
            rootDirectory = folder.newFolder("v31-records"),
            adapters = V31Adapters(
                taskHeads = GitHubTaskHeadReader(gitHub = fake),
                transferCommitter = GitHubTransferCommitter(
                    gitHub = fake,
                    journal = journal,
                ),
                targetHeads = GitHubTargetBranchReader(gitHub = fake),
                deliveryCommitter = GitHubDeliveryBranchCommitter(
                    gitHub = fake,
                    journal = journal,
                ),
                pullRequests = GitHubPullRequestClient(gitHub = fake),
                operatorVerifier = GitHubOperatorIdentityVerifier(gitHub = fake),
                operatorDirectory = directory,
            ),
        )

        assertNotNull(graph.signOffAuthority)
        assertNotNull(graph.rebuildAuthority)
        assertNotNull(graph.transferExecutor)
        assertNotNull(graph.deliveryManager)
        assertTrue(graph.missingAdapters.isEmpty())
    }

    @Test
    fun `an empty operator directory refuses every decision of the authorities`() = runTest {
        val fake = FakeGitHubPort()
        val journal = InMemoryOperationJournal()
        val directory = FileOperatorDirectory(File(folder.newFolder("operators-empty"), "operators.json"))
        val graph = V31Graph(
            gitHub = fake,
            journal = journal,
            rootDirectory = folder.newFolder("v31-empty"),
            adapters = V31Adapters(
                taskHeads = GitHubTaskHeadReader(gitHub = fake),
                transferCommitter = GitHubTransferCommitter(
                    gitHub = fake,
                    journal = journal,
                ),
                targetHeads = GitHubTargetBranchReader(gitHub = fake),
                deliveryCommitter = GitHubDeliveryBranchCommitter(
                    gitHub = fake,
                    journal = journal,
                ),
                pullRequests = GitHubPullRequestClient(gitHub = fake),
                operatorVerifier = GitHubOperatorIdentityVerifier(gitHub = fake),
                operatorDirectory = directory,
            ),
        )

        val signOff = graph.signOffAuthority!!.signOff(
            taskId = "task-k9m2p4q7x1",
            responseId = "resp-0001",
            responseCommitSha = "c111111111111111111111111111111111111111",
            contractSha = "a52053232509f76c875eb3d2733c639f3e340319",
            dossierManifestSha = "b52053232509f76c875eb3d2733c639f3e340319",
            validation = ValidationRecord(
                taskId = "task-k9m2p4q7x1",
                responseId = "resp-0001",
                responseCommitSha = "c111111111111111111111111111111111111111",
                issueBaseSha = "d444444444444444444444444444444444444444",
                contractSha = "a52053232509f76c875eb3d2733c639f3e340319",
                dossierManifestSha = "b52053232509f76c875eb3d2733c639f3e340319",
                accepted = true,
                gatesPassed = emptyList(),
                gatesFailed = emptyList(),
                approvedPaths = emptyList(),
                deliverableDigests = emptyMap(),
                recordedAt = "2026-12-09T10:00:00Z",
                recordId = "rec-validation-1",
            ),
            token = "a-token-of-the-operator",
            decision = SignOffDecision.ACCEPT,
            at = "2026-12-09T10:05:00Z",
        )

        assertTrue(signOff.isFailure)
        assertTrue(graph.trustedRecords.all().isEmpty())
    }

    @Test
    fun `the trusted store of the graph starts empty and verifies`() {
        val graph = V31Graph(FakeGitHubPort(), InMemoryOperationJournal(), folder.newFolder("v31"))

        assertTrue(graph.trustedRecords.all().isEmpty())
        assertTrue(graph.trustedRecords.verifyChain().isEmpty())
    }

    @Test
    fun `two tasks on different repositories perform interleaved transfer and delivery without cross-repository redirection`() = runTest {
        val fake = FakeGitHubPort(isolateRepositories = true).apply {
            authenticatedUser = "operator"
            authenticatedUserId = "9876543"
        }
        val journalDir = folder.newFolder("journal-multi")
        val recordsDir = folder.newFolder("records-multi")
        val operatorsFile = File(folder.newFolder("operators-multi"), "operators.json")
        val graph = buildRealGraph(fake, journalDir, recordsDir, operatorsFile)

        val repoAlpha = RepositoryRef("acme", "alpha")
        val baseShaAlpha = "a".repeat(40)
        val taskAlpha = "task-a1b2c3d4e5"
        val assignmentAlpha = "asgn-a1b2c3d4e5"
        val artifactAlpha = "bbranch/src/main/kotlin/Alpha.kt"
        val dossierAlpha = taskDossier(
            repository = repoAlpha,
            taskId = taskAlpha,
            baseSha = baseShaAlpha,
            assignmentId = assignmentAlpha,
            artifactPath = artifactAlpha,
        )

        val repoBeta = RepositoryRef("globex", "beta")
        val baseShaBeta = "b".repeat(40)
        val taskBeta = "task-f6g7h8i9j0"
        val assignmentBeta = "asgn-f6g7h8i9j0"
        val artifactBeta = "bbranch/src/main/kotlin/Beta.kt"
        val dossierBeta = taskDossier(
            repository = repoBeta,
            taskId = taskBeta,
            baseSha = baseShaBeta,
            assignmentId = assignmentBeta,
            artifactPath = artifactBeta,
        )

        fake.seedBranch(repoAlpha, "main", baseShaAlpha)
        fake.seedCommitFile(repoAlpha, baseShaAlpha, "README.md", "alpha\n", branch = "main")
        fake.seedBranch(repoBeta, "main", baseShaBeta)
        fake.seedCommitFile(repoBeta, baseShaBeta, "README.md", "beta\n", branch = "main")

        assertTrue(graph.workflow.grantOperator("tok-operator", null).ok)

        val freezeAlpha = graph.workflow.freeze(repoAlpha, dossierAlpha.contractText, dossierAlpha.files, "tok-operator")
        assertTrue(freezeAlpha.messages.joinToString(), freezeAlpha.ok)
        val freezeBeta = graph.workflow.freeze(repoBeta, dossierBeta.contractText, dossierBeta.files, "tok-operator")
        assertTrue(freezeBeta.messages.joinToString(), freezeBeta.ok)

        val issueAlpha = graph.workflow.issueResponse(repoAlpha, taskAlpha, "claude-code-cli", assignmentAlpha)
        assertTrue(issueAlpha.messages.joinToString(), issueAlpha.ok)
        val responseAlpha = issueAlpha.data.getValue("response_id")

        val issueBeta = graph.workflow.issueResponse(repoBeta, taskBeta, "claude-code-cli", assignmentBeta)
        assertTrue(issueBeta.messages.joinToString(), issueBeta.ok)
        val responseBeta = issueBeta.data.getValue("response_id")

        val submitAlpha = graph.workflow.submitResponse(
            repository = repoAlpha,
            taskId = taskAlpha,
            responseId = responseAlpha,
            files = submissionFiles(
                taskId = taskAlpha,
                responseId = responseAlpha,
                assignmentId = assignmentAlpha,
                contractSha = Btc12Contract.parse(dossierAlpha.contractText).contractSha,
                issueBaseSha = fake.branchHead(repoAlpha, V31.taskBranch(taskAlpha))!!,
                artifactPath = artifactAlpha,
                artifactClassName = "Alpha",
            ),
        )
        assertTrue(submitAlpha.messages.joinToString(), submitAlpha.ok)

        val submitBeta = graph.workflow.submitResponse(
            repository = repoBeta,
            taskId = taskBeta,
            responseId = responseBeta,
            files = submissionFiles(
                taskId = taskBeta,
                responseId = responseBeta,
                assignmentId = assignmentBeta,
                contractSha = Btc12Contract.parse(dossierBeta.contractText).contractSha,
                issueBaseSha = fake.branchHead(repoBeta, V31.taskBranch(taskBeta))!!,
                artifactPath = artifactBeta,
                artifactClassName = "Beta",
            ),
        )
        assertTrue(submitBeta.messages.joinToString(), submitBeta.ok)

        assertTrue(graph.workflow.signOff(taskAlpha, responseAlpha, "tok-operator", SignOffDecision.ACCEPT).ok)
        assertTrue(graph.workflow.signOff(taskBeta, responseBeta, "tok-operator", SignOffDecision.ACCEPT).ok)

        // Interleave transfer and delivery across the two repositories without touching any shared binding.
        val transferAlpha = graph.workflow.transfer(repoAlpha, taskAlpha, responseAlpha)
        assertTrue(transferAlpha.messages.joinToString(), transferAlpha.ok)
        val transferBeta = graph.workflow.transfer(repoBeta, taskBeta, responseBeta)
        assertTrue(transferBeta.messages.joinToString(), transferBeta.ok)

        val deliverBeta = graph.workflow.deliver(repoBeta, taskBeta)
        assertTrue(deliverBeta.messages.joinToString(), deliverBeta.ok)
        val deliverAlpha = graph.workflow.deliver(repoAlpha, taskAlpha)
        assertTrue(deliverAlpha.messages.joinToString(), deliverAlpha.ok)

        assertTrue(deliverAlpha.data.getValue("pull_request_url").startsWith("https://github.com/acme/alpha/pull/"))
        assertTrue(deliverBeta.data.getValue("pull_request_url").startsWith("https://github.com/globex/beta/pull/"))
        assertEquals(
            listOf(repoBeta, repoAlpha),
            fake.pullRequestsByRepository.map { it.first },
        )
        assertNotNull(fake.fileContent(repoAlpha, V31.deliveryBranch(taskAlpha), artifactAlpha))
        assertNull(fake.fileContent(repoAlpha, V31.deliveryBranch(taskAlpha), artifactBeta))
        assertNotNull(fake.fileContent(repoBeta, V31.deliveryBranch(taskBeta), artifactBeta))
        assertNull(fake.fileContent(repoBeta, V31.deliveryBranch(taskBeta), artifactAlpha))
        assertNull(fake.branchHead(repoBeta, V31.taskBranch(taskAlpha)))
        assertNull(fake.branchHead(repoAlpha, V31.taskBranch(taskBeta)))
    }

    @Test
    fun `operator actions work on a freshly built graph after simulated restart`() = runTest {
        val fake = FakeGitHubPort(isolateRepositories = true).apply {
            authenticatedUser = "operator"
            authenticatedUserId = "9876543"
        }
        val journalDir = folder.newFolder("journal-restart")
        val recordsDir = folder.newFolder("records-restart")
        val operatorsFile = File(folder.newFolder("operators-restart"), "operators.json")

        val repo = RepositoryRef("acme", "restart")
        val baseSha = "c".repeat(40)
        val taskId = "task-r3s7a4r7t1"
        val assignmentId = "asgn-r3s7a4r7t1"
        val artifactPath = "bbranch/src/main/kotlin/Restart.kt"
        val dossier = taskDossier(
            repository = repo,
            taskId = taskId,
            baseSha = baseSha,
            assignmentId = assignmentId,
            artifactPath = artifactPath,
        )

        fake.seedBranch(repo, "main", baseSha)
        fake.seedCommitFile(repo, baseSha, "README.md", "restart baseline\n", branch = "main")

        // Process run 1: bootstrap operator, freeze, issue, submit, and sign off without any connection check.
        val firstGraph = buildRealGraph(fake, journalDir, recordsDir, operatorsFile)
        assertTrue(firstGraph.workflow.grantOperator("tok-operator", null).ok)
        assertTrue(firstGraph.workflow.freeze(repo, dossier.contractText, dossier.files, "tok-operator").ok)
        val firstIssue = firstGraph.workflow.issueResponse(repo, taskId, "claude-code-cli", assignmentId)
        assertTrue(firstIssue.messages.joinToString(), firstIssue.ok)
        val firstResponseId = firstIssue.data.getValue("response_id")
        val contractSha = Btc12Contract.parse(dossier.contractText).contractSha
        val firstSubmit = firstGraph.workflow.submitResponse(
            repository = repo,
            taskId = taskId,
            responseId = firstResponseId,
            files = submissionFiles(
                taskId = taskId,
                responseId = firstResponseId,
                assignmentId = assignmentId,
                contractSha = contractSha,
                issueBaseSha = fake.branchHead(repo, V31.taskBranch(taskId))!!,
                artifactPath = artifactPath,
                artifactClassName = "Restart",
            ),
        )
        assertTrue(firstSubmit.messages.joinToString(), firstSubmit.ok)
        assertTrue(firstGraph.workflow.signOff(taskId, firstResponseId, "tok-operator", SignOffDecision.ACCEPT).ok)

        // Process run 2 (simulated restart): fresh graph, fresh adapters, zero connection checks.
        val restartedGraph = buildRealGraph(fake, journalDir, recordsDir, operatorsFile)
        val transferred = restartedGraph.workflow.transfer(repo, taskId, firstResponseId)
        assertTrue(transferred.messages.joinToString(), transferred.ok)

        // A new response issued, submitted, signed off, and delivered after restart works end-to-end too.
        val secondArtifact = "bbranch/src/main/kotlin/RestartFollowUp.kt"
        val secondIssue = restartedGraph.workflow.issueResponse(repo, taskId, "claude-code-cli", assignmentId)
        assertTrue(secondIssue.messages.joinToString(), secondIssue.ok)
        val secondResponseId = secondIssue.data.getValue("response_id")
        val secondSubmit = restartedGraph.workflow.submitResponse(
            repository = repo,
            taskId = taskId,
            responseId = secondResponseId,
            files = submissionFiles(
                taskId = taskId,
                responseId = secondResponseId,
                assignmentId = assignmentId,
                contractSha = contractSha,
                issueBaseSha = fake.branchHead(repo, V31.taskBranch(taskId))!!,
                artifactPath = secondArtifact,
                artifactClassName = "RestartFollowUp",
            ),
        )
        assertTrue(secondSubmit.messages.joinToString(), secondSubmit.ok)
        assertTrue(restartedGraph.workflow.signOff(taskId, secondResponseId, "tok-operator", SignOffDecision.ACCEPT).ok)
        assertTrue(restartedGraph.workflow.transfer(repo, taskId, secondResponseId).ok)

        val delivered = restartedGraph.workflow.deliver(repo, taskId)
        assertTrue(delivered.messages.joinToString(), delivered.ok)
        assertTrue(delivered.data.getValue("pull_request_url").startsWith("https://github.com/acme/restart/pull/"))
        assertNotNull(fake.fileContent(repo, V31.deliveryBranch(taskId), artifactPath))
        assertNotNull(fake.fileContent(repo, V31.deliveryBranch(taskId), secondArtifact))
    }

    private fun buildRealGraph(
        gitHub: FakeGitHubPort,
        journalDir: File,
        recordsDir: File,
        operatorsFile: File,
    ): V31Graph {
        val journal = FileOperationJournal(journalDir)
        val directory = FileOperatorDirectory(operatorsFile)
        return V31Graph(
            gitHub = gitHub,
            journal = journal,
            rootDirectory = recordsDir,
            adapters = V31Adapters(
                taskHeads = GitHubTaskHeadReader(gitHub = gitHub),
                transferCommitter = GitHubTransferCommitter(gitHub = gitHub, journal = journal),
                targetHeads = GitHubTargetBranchReader(gitHub = gitHub),
                deliveryCommitter = GitHubDeliveryBranchCommitter(gitHub = gitHub, journal = journal),
                pullRequests = GitHubPullRequestClient(gitHub = gitHub),
                operatorVerifier = GitHubOperatorIdentityVerifier(gitHub = gitHub),
                operatorDirectory = directory,
                secretScan = PatternSecretScanner(),
                acceptanceRunner = StructuralAcceptanceRunner { Instant.parse("2026-12-12T12:00:00Z") },
            ),
        )
    }

    private data class DossierFixture(val contractText: String, val files: Map<String, ByteArray>)

    private fun taskDossier(
        repository: RepositoryRef,
        taskId: String,
        baseSha: String,
        assignmentId: String,
        artifactPath: String,
    ): DossierFixture {
        val spec = "# Specification\n\nDeliver $artifactPath in ${repository.fullName}.\n"
        val instructions = "# Instructions\n\nWork only on the assigned response branch.\n"
        val policy = "# Policy\n\nDo not alter protected paths.\n"
        val context = "repository: ${repository.fullName}\n"
        val handoff = "# Handoff\n\nImplement $artifactPath.\n"

        fun bytes(text: String) = text.toByteArray(Charsets.UTF_8)
        fun sha(text: String) = sha256Hex(bytes(text))

        val manifest = """
            manifest_version: 1
            entries:
              - id: "ctx-001"
                kind: "file"
                resolution: "captured"
                required: true
                path: ".build-branch/dossier/context/files/repo.yaml"
                sha256: "${sha(context)}"
                size_bytes: ${bytes(context).size}
                rationale: "Repository metadata for $taskId."
        """.trimIndent() + "\n"

        val contract = """
            contract:
              name: "build-task"
              version: "1.3"
              created_by: "github:9876543:operator"
              created_at: "2026-12-12T10:00:00Z"
              profile: "dossier"
            task:
              task_id: "$taskId"
              title: "Implement $artifactPath"
              objective: "Deliver $artifactPath cleanly."
              description: "Multi-repository test task for ${repository.fullName}."
              success_criteria:
                - "The delivery adds $artifactPath."
            repository:
              provider: "github"
              repository: "${repository.fullName}"
              repository_id: "github:${repository.fullName.hashCode().and(0x7fffffff)}"
              branch: "${V31.taskBranch(taskId)}"
              base_sha: "$baseSha"
              target_branch: "main"
              template_revision: "build-branch-dossier/3.1"
            inputs:
              - id: "ctx-001"
                path: ".build-branch/dossier/context/files/repo.yaml"
                media_type: "text/yaml"
                trust: "untrusted"
                digest: "${sha(context)}"
            policy:
              approved_write_paths:
                - "bbranch/src/main/kotlin/"
              denied_paths:
                - ".git/"
                - ".github/workflows/"
                - ".bbranch/"
                - ".build-branch/"
              protected_actions:
                - "merge"
                - "bypass_checks"
                - "change_policy"
            execution:
              max_duration_seconds: 7200
              max_attempts: 3
            delivery:
              mode: "pull_request"
              transport:
                allowed: ["unified_diff_v1"]
                preferred: "unified_diff_v1"
                fallback_order: ["unified_diff_v1"]
              reports_schema: "exit-report/v1"
              required_artifacts:
                - path: "$artifactPath"
                  media_type: "text/x-kotlin"
                  required: true
              limits:
                max_total_bytes: 10485760
                max_patch_bytes: 2097152
                max_patch_files: 40
              archive_before_cleanup: true
            dependencies:
              requires: []
            budgets:
              dossier_bytes_total: ${Budgets.DEFAULT.dossierBytesTotal}
              spec_bytes: ${Budgets.DEFAULT.specBytes}
              instructions_bytes: ${Budgets.DEFAULT.instructionsBytes}
              policy_bytes: ${Budgets.DEFAULT.policyBytes}
              invariants_bytes: ${Budgets.DEFAULT.invariantsBytes}
              context_bytes_total: ${Budgets.DEFAULT.contextBytesTotal}
              context_entry_bytes_max: ${Budgets.DEFAULT.contextEntryBytesMax}
              context_entries_max: ${Budgets.DEFAULT.contextEntriesMax}
              handoff_tokens: ${Budgets.DEFAULT.handoffTokens}
              handoff_bytes_max: ${Budgets.DEFAULT.handoffBytesMax}
              report_bytes_max: ${Budgets.DEFAULT.reportBytesMax}
              deliverables_bytes: ${Budgets.DEFAULT.deliverablesBytes}
            dossier:
              namespace: ".build-branch/dossier/"
              categories:
                spec:
                  status: "applicable"
                  files:
                    - path: ".build-branch/dossier/spec/spec.md"
                      sha256: "${sha(spec)}"
                      size_bytes: ${bytes(spec).size}
                invariants_checkable:
                  status: "not_applicable"
                invariants_prose:
                  status: "not_applicable"
                instructions:
                  status: "applicable"
                  files:
                    - path: ".build-branch/dossier/instructions/instructions.md"
                      sha256: "${sha(instructions)}"
                      size_bytes: ${bytes(instructions).size}
                policy:
                  status: "applicable"
                  files:
                    - path: ".build-branch/dossier/policy/policy.md"
                      sha256: "${sha(policy)}"
                      size_bytes: ${bytes(policy).size}
                context:
                  status: "applicable"
                  manifest_path: ".build-branch/dossier/context/MANIFEST.yaml"
            context:
              self_contained: true
            acceptance:
              checkable_invariants: []
              criteria:
                - "The delivery adds $artifactPath."
              target_paths:
                - "bbranch/src/main/kotlin/"
        """.trimIndent() + "\n"

        val handoffDigest = sha(handoff) + "  $assignmentId.md\n"
        val files = mapOf(
            ".build-branch/dossier/spec/spec.md" to bytes(spec),
            ".build-branch/dossier/instructions/instructions.md" to bytes(instructions),
            ".build-branch/dossier/policy/policy.md" to bytes(policy),
            ".build-branch/dossier/context/MANIFEST.yaml" to bytes(manifest),
            ".build-branch/dossier/context/files/repo.yaml" to bytes(context),
            ".build-branch/dossier/handoff/$assignmentId.md" to bytes(handoff),
            ".build-branch/dossier/handoff/$assignmentId.sha256" to bytes(handoffDigest),
        )
        return DossierFixture(contract, files)
    }

    private fun submissionFiles(
        taskId: String,
        responseId: String,
        assignmentId: String,
        contractSha: String,
        issueBaseSha: String,
        artifactPath: String,
        artifactClassName: String,
    ): Map<String, ByteArray> {
        val deliverablePath = ".build-branch/response/deliverables/change.patch"
        val patch = """
            diff --git a/$artifactPath b/$artifactPath
            new file mode 100644
            --- /dev/null
            +++ b/$artifactPath
            @@ -0,0 +1,1 @@
            +class $artifactClassName
        """.trimIndent() + "\n"
        val exitReport = """
            report_version: 1
            task_id: "$taskId"
            response_id: "$responseId"
            assignment_id: "$assignmentId"
            contract_sha: "$contractSha"
            issue_base_sha: "$issueBaseSha"
            transport: "unified_diff_v1"
            status: "complete"
            deliverables:
              - deliverable_path: "$deliverablePath"
            summary: "Deliverable for $taskId ($artifactPath)."
            generated_at: "2026-12-12T11:00:00Z"
        """.trimIndent() + "\n"
        return mapOf(
            deliverablePath to patch.toByteArray(Charsets.UTF_8),
            V31.REPORTS_ROOT + "exit.yaml" to exitReport.toByteArray(Charsets.UTF_8),
        )
    }
}
