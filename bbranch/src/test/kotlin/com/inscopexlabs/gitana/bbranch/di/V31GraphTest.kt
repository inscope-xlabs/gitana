package com.inscopexlabs.gitana.bbranch.di

import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.v31.delivery.InMemoryDeliveryBranchCommitter
import com.inscopexlabs.gitana.bbranch.v31.delivery.InMemoryPullRequestClient
import com.inscopexlabs.gitana.bbranch.v31.delivery.InMemoryTargetBranchReader
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubDeliveryBranchCommitter
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubOperatorIdentityVerifier
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubPullRequestClient
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubTargetBranchReader
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubTaskHeadReader
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubTransferCommitter
import com.inscopexlabs.gitana.bbranch.v31.github.RepositoryBinding
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.transfer.FileOperatorDirectory
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryOperatorIdentityVerifier
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTaskHeadReader
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTransferCommitter
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryOperatorDirectory
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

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
        val binding = RepositoryBinding().apply { bind(RepositoryRef("acme", "widgets")) }
        val directory = FileOperatorDirectory(File(folder.newFolder("operators"), "operators.json"))
        val graph = V31Graph(
            gitHub = fake,
            journal = journal,
            rootDirectory = folder.newFolder("v31-records"),
            adapters = V31Adapters(
                taskHeads = GitHubTaskHeadReader(gitHub = fake, repository = binding),
                transferCommitter = GitHubTransferCommitter(
                    gitHub = fake,
                    journal = journal,
                    repository = binding,
                ),
                targetHeads = GitHubTargetBranchReader(gitHub = fake, repository = binding),
                deliveryCommitter = GitHubDeliveryBranchCommitter(
                    gitHub = fake,
                    journal = journal,
                    repository = binding,
                ),
                pullRequests = GitHubPullRequestClient(gitHub = fake, repository = binding),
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
        val binding = RepositoryBinding().apply { bind(RepositoryRef("acme", "widgets")) }
        val directory = FileOperatorDirectory(File(folder.newFolder("operators-empty"), "operators.json"))
        val graph = V31Graph(
            gitHub = fake,
            journal = journal,
            rootDirectory = folder.newFolder("v31-empty"),
            adapters = V31Adapters(
                taskHeads = GitHubTaskHeadReader(gitHub = fake, repository = binding),
                transferCommitter = GitHubTransferCommitter(
                    gitHub = fake,
                    journal = journal,
                    repository = binding,
                ),
                targetHeads = GitHubTargetBranchReader(gitHub = fake, repository = binding),
                deliveryCommitter = GitHubDeliveryBranchCommitter(
                    gitHub = fake,
                    journal = journal,
                    repository = binding,
                ),
                pullRequests = GitHubPullRequestClient(gitHub = fake, repository = binding),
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
}
