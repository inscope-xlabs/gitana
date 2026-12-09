package com.inscopexlabs.gitana.bbranch.di

import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.v31.delivery.InMemoryDeliveryBranchCommitter
import com.inscopexlabs.gitana.bbranch.v31.delivery.InMemoryPullRequestClient
import com.inscopexlabs.gitana.bbranch.v31.delivery.InMemoryTargetBranchReader
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryOperatorIdentityVerifier
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTaskHeadReader
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTransferCommitter
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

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
            operatorDirectory = OperatorDirectory(emptyMap()),
        )

        val graph = V31Graph(FakeGitHubPort(), InMemoryOperationJournal(), folder.newFolder("v31"), adapters)

        assertNotNull(graph.signOffAuthority)
        assertNotNull(graph.rebuildAuthority)
        assertNotNull(graph.transferExecutor)
        assertNotNull(graph.deliveryManager)
        assertTrue(graph.missingAdapters.isEmpty())
    }

    @Test
    fun `the trusted store of the graph starts empty and verifies`() {
        val graph = V31Graph(FakeGitHubPort(), InMemoryOperationJournal(), folder.newFolder("v31"))

        assertTrue(graph.trustedRecords.all().isEmpty())
        assertTrue(graph.trustedRecords.verifyChain().isEmpty())
    }
}
