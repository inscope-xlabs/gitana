package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolArguments
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectedPathRule
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectedPaths
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectionMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S5 acceptance: one test per grant rule, each run on both paths through the real gate, bridge
 * service, pipeline and policy engine. A refused request reaches neither the operator nor GitHub
 * and uses none of the session's change budget.
 */
abstract class SessionGrantRulesS5Contract(private val channel: PlanChannel) {

    private val fixture = S5Fixture(channel)

    @Test
    fun `only the session repository may be used`() = runTest {
        assertOutOfScope(read(repo = "example-org/other"), ListBranchesArgs("example-org/other"))
    }

    @Test
    fun `only the task branch may be read`() = runTest {
        assertOutOfScope(read(ref = "main"), read(ref = "refs/heads/$BRANCH"))
    }

    @Test
    fun `only listed paths may be read, on segment boundaries`() = runTest {
        assertOutOfScope(read("README.md"), read("docs/guidebook.md"), read("docs/guide/../secret.md"))
        assertAllowed(read("docs/guide/intro.md"), read("docs/guide"))
    }

    @Test
    fun `a protected path may not be read or written`() = runTest {
        fixture.policy = fixture.policy.withChanges(
            protectedPaths = ProtectedPaths(
                listOf(
                    ProtectedPathRule("docs/guide/private.md", "private", ProtectionMode.REQUIRES_APPROVAL),
                    ProtectedPathRule("$DIRECTORY/locked.md", "locked", ProtectionMode.REQUIRES_APPROVAL),
                ),
            ),
        )
        assertOutOfScope(read("docs/guide/private.md"), write("$DIRECTORY/locked.md"))
    }

    @Test
    fun `only the task directory may be written`() = runTest {
        assertOutOfScope(
            write("docs/guide/intro.md"),
            write("$DIRECTORY-other/note.md"),
            write(DIRECTORY),
            write("$DIRECTORY/../escape.md"),
        )
        assertOutOfScope(write(branch = "main"))
    }

    @Test
    fun `the task file is read-only`() = runTest {
        assertOutOfScope(write("$DIRECTORY/TASK.md"))
        assertAllowed(read("$DIRECTORY/TASK.md"))
    }

    @Test
    fun `a pull request must run from the task branch to the plan base`() = runTest {
        assertOutOfScope(
            pullRequest(head = "main"),
            pullRequest(head = "example-org:$BRANCH"),
            pullRequest(base = "release"),
        )
        assertAllowed(pullRequest())
    }

    @Test
    fun `an agent may not create a branch or delete a file`() = runTest {
        assertOutOfScope(
            CreateBranchArgs(REPO, "main", BRANCH),
            DeleteFileArgs(REPO, "$DIRECTORY/note.md", BRANCH, "Remove"),
        )
    }

    @Test
    fun `a branch list shows only the task branch`() = runTest {
        val session = fixture.open()
        val response = fixture.service.submit(
            fixture.request("req-list-0001", ListBranchesArgs(REPO)),
            fixture.guard(session.secret),
        )
        assertEquals(ToolResult.BranchList(listOf(BRANCH), hasMore = true), response.result)
    }

    @Test
    fun `every change needs the operator's approval and a read does not`() = runTest {
        assertAllowed(read())
        assertTrue(fixture.approvals.isEmpty())
        assertAllowed(write(), pullRequest())
        assertEquals(2, fixture.approvals.size)
    }

    @Test
    fun `a session is refused on the other path`() = runTest {
        val session = fixture.open()
        val other = PlanChannel.entries.single { it != channel }

        assertEquals(
            AgentAccess.Refused(ErrorCode.AUTH_FAILED),
            fixture.gate.authenticate(session.secret, other),
        )
        val response = fixture.service.submit(
            fixture.request("req-path-0001", read(), transport = other.transport),
            fixture.guard(session.secret),
        )
        assertEquals(ErrorCode.SCOPE_VIOLATION, response.error?.code)
        assertTrue(fixture.dispatched.isEmpty())
    }

    private suspend fun assertOutOfScope(vararg refused: ToolArguments) {
        val session = fixture.openOnce()
        refused.forEach { arguments ->
            val response = fixture.service.submit(fixture.nextRequest(arguments), fixture.guard(session.secret))
            assertEquals("$arguments", RequestState.REJECTED, response.state)
            assertEquals("$arguments", ErrorCode.SCOPE_VIOLATION, response.error?.code)
        }
        assertTrue(fixture.dispatched.isEmpty())
        assertTrue(fixture.approvals.isEmpty())
        assertEquals(0, fixture.repository.find(session.id)?.mutationsUsed)
    }

    private suspend fun assertAllowed(vararg allowed: ToolArguments) {
        val session = fixture.openOnce()
        allowed.forEach { arguments ->
            val response = fixture.service.submit(fixture.nextRequest(arguments), fixture.guard(session.secret))
            assertEquals("$arguments: ${response.error}", RequestState.SUCCEEDED, response.state)
        }
    }

    private var opened: OpenSession? = null
    private var sequence = 0

    private suspend fun S5Fixture.openOnce(): OpenSession = opened ?: open().also { opened = it }

    private fun S5Fixture.nextRequest(arguments: ToolArguments) = request("req-rule-${1000 + sequence++}", arguments)
}

class SessionGrantRulesLocalS5Test : SessionGrantRulesS5Contract(PlanChannel.LOCAL)

class SessionGrantRulesRelayS5Test : SessionGrantRulesS5Contract(PlanChannel.RELAY)
