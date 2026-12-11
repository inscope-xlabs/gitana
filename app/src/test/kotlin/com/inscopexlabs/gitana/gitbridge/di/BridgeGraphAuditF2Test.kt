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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Plan task F2: the graph's pipeline and bridge write into the graph's real Room audit sink, and
 * the operator can clear what was written.
 */
@RunWith(AndroidJUnit4::class)
// BridgeApplication builds the app's own BridgeGraph in onCreate and loads policy from the same
// DataStore file. These tests build their own graph, so they run on a plain Application: with two
// graphs the second DataStore on the file fails with "multiple DataStores active for the same file".
@Config(sdk = [34], application = Application::class)
class BridgeGraphAuditF2Test {

    private val permitGuard = object : RequestGuard {
        override val owner: String = "session-owner-f2"
        override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision =
            GuardDecision.Permit()
        override fun admit(request: RequestEnvelope): GuardDecision = GuardDecision.Permit()
        override fun filter(result: ToolResult): ToolResult = result
    }

    private fun clearPersistedStorage(context: Context) {
        context.deleteDatabase(BridgeDatabase.DEFAULT_DB_NAME)
        AndroidPolicySnapshotStore.storageFile(context).delete()
    }

    private fun readRequest(requestId: String, principal: Principal) = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = requestId,
        issuedAtMillis = System.currentTimeMillis(),
        expiresAtMillis = System.currentTimeMillis() + 60_000L,
        principal = principal,
        operation = ToolOperation.READ_FILE,
        arguments = ReadFileArgs("example-org/sandbox", "README.md", "main"),
    )

    @Test
    fun `a request denied by policy on the relay is stored by the graph's Room sink and can be cleared`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            clearPersistedStorage(context)
            val graph = BridgeGraph(context)
            try {
                val response = graph.relayBinding.bridge.submit(
                    readRequest("req-f2-graph-deny", Principal("relay-agent:f2", TransportKind.RELAY)),
                    permitGuard,
                )
                assertEquals(RequestState.REJECTED, response.state)

                val auditPort = GraphAuditPort(graph)
                val stored = auditPort.listRecent().single { it.requestId == "req-f2-graph-deny" }
                assertEquals("denied", stored.decision)
                assertEquals("rejected", stored.outcome)
                assertEquals("relay-agent:f2", stored.principalId)

                assertTrue(auditPort.clearAll() >= 1)
                assertTrue(graph.roomAuditSink.listRecent().isEmpty())
            } finally {
                graph.close()
            }
        }
}
