package com.inscopexlabs.gitana.gitbridge.di

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.GuardDecision
import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.core.policy.AllowListDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import com.inscopexlabs.gitana.gitbridge.storage.policy.AndroidPolicySnapshotStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Plan task F1: the two agent transports are built from one policy graph, and the GitHub adapter
 * is joined to the pipeline.
 */
@RunWith(AndroidJUnit4::class)
// BridgeApplication builds the app's own BridgeGraph in onCreate and loads policy from the same
// DataStore file. These tests build their own graph, so they run on a plain Application: with two
// graphs the second DataStore on the file fails with "multiple DataStores active for the same file".
@Config(sdk = [34], application = Application::class)
class BridgeGraphTransportsF1Test {

    private val permitGuard = object : RequestGuard {
        override val owner: String = "session-owner-f1"
        override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision =
            GuardDecision.Permit()
        override fun admit(request: RequestEnvelope): GuardDecision = GuardDecision.Permit()
        override fun filter(result: ToolResult): ToolResult = result
    }

    private fun clearPersistedStorage(context: Context) {
        context.deleteDatabase(BridgeDatabase.DEFAULT_DB_NAME)
        AndroidPolicySnapshotStore.storageFile(context).delete()
    }

    private fun readRequest(
        requestId: String,
        principal: Principal,
        repo: String,
        ref: String = "main",
    ): RequestEnvelope {
        val now = System.currentTimeMillis()
        return RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = requestId,
            issuedAtMillis = now,
            expiresAtMillis = now + 60_000L,
            principal = principal,
            operation = ToolOperation.READ_FILE,
            arguments = ReadFileArgs(repo, "README.md", ref),
        )
    }

    @Test
    fun `local and relay transports share one bridge, access gate, policy engine and policy source`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearPersistedStorage(context)
        val graph = BridgeGraph(context)
        try {
            val local = graph.localBinding
            val relay = graph.relayBinding

            assertEquals(TransportKind.LOCALHOST, local.kind)
            assertEquals(TransportKind.RELAY, relay.kind)
            assertNotEquals(local.kind, relay.kind)

            assertSame(graph.bridgeService, local.bridge)
            assertSame(local.bridge, relay.bridge)
            assertSame(local.accessGate, relay.accessGate)
            assertSame(local.policyEngine, relay.policyEngine)
            assertSame(graph.policyEngine, relay.policyEngine)
            assertSame(local.policyConfig, relay.policyConfig)
        } finally {
            graph.close()
        }
    }

    @Test
    fun `a policy change saved through the graph is seen by both transports`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            clearPersistedStorage(context)
            val graph = BridgeGraph(context)
            try {
                val initial = (graph.loadPolicyConfig() as PolicyConfigLoadResult.Ok).config
                assertTrue(
                    graph.localBinding.policyConfig().repositoryAllowList
                        .evaluate("example-org/sandbox") is AllowListDecision.Denied,
                )
                assertTrue(
                    graph.relayBinding.policyConfig().repositoryAllowList
                        .evaluate("example-org/sandbox") is AllowListDecision.Denied,
                )

                val allowed: PolicyConfig = initial.withChanges(
                    repositoryAllowList = RepositoryAllowList(
                        listOf(RepositoryAllowListEntry("example-org/sandbox")),
                    ),
                )
                assertTrue(graph.savePolicyConfig(allowed) is PolicyConfigLoadResult.Ok)

                assertEquals(AllowListDecision.Allowed, graph.localBinding.policyConfig().repositoryAllowList.evaluate("example-org/sandbox"))
                assertEquals(AllowListDecision.Allowed, graph.relayBinding.policyConfig().repositoryAllowList.evaluate("example-org/sandbox"))
            } finally {
                graph.close()
            }
        }

    @Test
    fun `the same request is denied the same way on both transports under the default policy`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            clearPersistedStorage(context)
            val graph = BridgeGraph(context)
            try {
                val local = graph.localBinding.bridge.submit(
                    readRequest("req-f1-local-deny", Principal("local-agent", TransportKind.LOCALHOST), "example-org/sandbox"),
                    permitGuard,
                )
                val relay = graph.relayBinding.bridge.submit(
                    readRequest("req-f1-relay-deny", Principal("relay-agent:f1", TransportKind.RELAY), "example-org/sandbox"),
                    permitGuard,
                )

                assertEquals(RequestState.REJECTED, local.state)
                assertEquals(RequestState.REJECTED, relay.state)
                assertEquals(ErrorCode.POLICY_DENIED, local.error?.code)
                assertEquals(ErrorCode.POLICY_DENIED, relay.error?.code)
            } finally {
                graph.close()
            }
        }

    @Test
    fun `an allowed read reaches the joined GitHub adapter and stops at the fail-closed credential store`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            clearPersistedStorage(context)
            val graph = BridgeGraph(context)
            try {
                graph.loadPolicyConfig()
                val allowed = graph.currentPolicyConfig().withChanges(
                    repositoryAllowList = RepositoryAllowList(
                        listOf(RepositoryAllowListEntry("example-org/sandbox")),
                    ),
                )
                assertTrue(graph.savePolicyConfig(allowed) is PolicyConfigLoadResult.Ok)

                val response = graph.relayBinding.bridge.submit(
                    readRequest(
                        "req-f1-joined",
                        Principal("relay-agent:f1", TransportKind.RELAY),
                        "example-org/sandbox",
                        ref = "feature/f1",
                    ),
                    permitGuard,
                )

                // Now the call reaches the GitHub client, which asks the Keystore-backed
                // credential vault for a PAT and fails closed with AUTH_FAILED when unprovisioned.
                assertEquals(ErrorCode.AUTH_FAILED, response.error?.code)
                assertNotEquals(RequestState.SUCCEEDED, response.state)
            } finally {
                graph.close()
            }
        }
}
