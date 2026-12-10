package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubPort
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.v31.provision.DossierProvisioner
import com.inscopexlabs.gitana.bbranch.v31.records.InMemoryTrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseBranchProvisioner
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseIntake
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryOperatorDirectory
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryOperatorIdentityVerifier
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorIdentity
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorRole
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The tests of the way an operator is added. */
class V31OperatorGrantTest {

    private val first = OperatorIdentity.ofGithub("first", "1", "2026-12-09T09:00:00Z")
    private val second = OperatorIdentity.ofGithub("second", "2", "2026-12-09T09:00:00Z")
    private val stranger = OperatorIdentity.ofGithub("stranger", "3", "2026-12-09T09:00:00Z")

    private class Rig(
        val directory: InMemoryOperatorDirectory,
        val store: InMemoryTrustedRecordStore,
        val service: V31WorkflowService,
    )

    private fun rig(initial: Map<String, Set<OperatorRole>> = emptyMap()): Rig {
        val port = InMemoryGitHubPort()
        val store = InMemoryTrustedRecordStore()
        val journal = InMemoryOperationJournal()
        val directory = InMemoryOperatorDirectory(initial)
        val service = V31WorkflowService(
            gitHub = port,
            store = store,
            dossierProvisioner = DossierProvisioner(port, journal),
            responseBranchProvisioner = ResponseBranchProvisioner(port),
            responseIntake = ResponseIntake(port, journal),
            signOffAuthority = null,
            rebuildAuthority = null,
            transferExecutor = null,
            deliveryManager = null,
            operatorVerifier = InMemoryOperatorIdentityVerifier(
                mapOf("t-first" to first, "t-second" to second, "t-stranger" to stranger),
            ),
            operatorAdministration = directory,
            clock = { Instant.parse("2026-12-09T10:00:00Z") },
        )
        return Rig(directory, store, service)
    }

    @Test
    fun `the first operator may register with their own token`() = runBlocking {
        val r = rig()
        val result = r.service.grantOperator("t-first")
        assertTrue(result.messages.toString(), result.ok)
        assertTrue(r.directory.maySignOff(first.subject))
        assertTrue(r.directory.mayResolve(first.subject))
        assertEquals(1, r.store.all().count { it.kind == "operator-grant" })
    }

    @Test
    fun `a second operator cannot register without a grantor once one exists`() = runBlocking {
        val r = rig()
        r.service.grantOperator("t-first")
        val result = r.service.grantOperator("t-stranger")
        assertFalse(result.ok)
        assertFalse(r.directory.maySignOff(stranger.subject))
    }

    @Test
    fun `a signer may add another operator`() = runBlocking {
        val r = rig()
        r.service.grantOperator("t-first")
        val result = r.service.grantOperator("t-second", grantorToken = "t-first")
        assertTrue(result.messages.toString(), result.ok)
        assertTrue(r.directory.maySignOff(second.subject))
    }

    @Test
    fun `a grantor that is not a signer is refused`() = runBlocking {
        val r = rig(mapOf(first.subject to setOf(OperatorRole.SIGNER)))
        val result = r.service.grantOperator("t-second", grantorToken = "t-stranger")
        assertFalse(result.ok)
        assertFalse(r.directory.maySignOff(second.subject))
    }

    @Test
    fun `a token that does not verify grants nothing`() = runBlocking {
        val r = rig()
        val result = r.service.grantOperator("t-unknown")
        assertFalse(result.ok)
        assertTrue(r.directory.isEmpty())
        assertEquals(0, r.store.all().count { it.kind == "operator-grant" })
    }

    @Test
    fun `a first operator may not name a grantor`() = runBlocking {
        val r = rig()
        val result = r.service.grantOperator("t-first", grantorToken = "t-second")
        assertFalse(result.ok)
        assertTrue(r.directory.isEmpty())
    }

    @Test
    fun `the record of a grant holds no token`() = runBlocking {
        val r = rig()
        r.service.grantOperator("t-first")
        val text = r.store.all().filter { it.kind == "operator-grant" }.joinToString { Json.write(it.payload) }
        assertFalse(text.contains("t-first"))
    }
}
