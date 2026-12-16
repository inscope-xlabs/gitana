package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The tests of the view model of the v3.1 workflow.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class V31ViewModelTest {

    private val repository = RepositoryRef("inscope-xlabs", "gitana")

    /** A workflow that records what it was asked and answers with what the test set. */
    private class ScriptedWorkflow : V31Workflow {
        var task: V31TaskView = V31TaskView.empty("task-k9m2p4q7x1")
        var answer: V31ActionResult = V31ActionResult.done(listOf("ok"))
        var failure: Exception? = null
        val calls = mutableListOf<String>()

        private fun <T> record(call: String, value: T): T {
            calls += call
            failure?.let { throw it }
            return value
        }

        override suspend fun view(taskId: String): V31TaskView = task

        override suspend fun freeze(repository: RepositoryRef, contractText: String, files: Map<String, ByteArray>, token: String) =
            record("freeze", answer)

        override suspend fun issueResponse(repository: RepositoryRef, taskId: String, agentId: String, assignmentId: String) =
            record("issue " + agentId + " " + assignmentId, answer)

        override suspend fun submitResponse(
            repository: RepositoryRef,
            taskId: String,
            responseId: String,
            files: Map<String, ByteArray>,
            agentVerified: Boolean,
        ) = record("submit " + responseId + " " + agentVerified, answer)

        override suspend fun signOff(taskId: String, responseId: String, token: String, decision: SignOffDecision, reason: String?) =
            record("signoff " + responseId + " " + decision, answer)

        override suspend fun transfer(repository: RepositoryRef, taskId: String, responseId: String) =
            record("transfer " + responseId, answer)

        override suspend fun deliver(repository: RepositoryRef, taskId: String, targetBranch: String) =
            record("deliver " + targetBranch, answer)

        override suspend fun authorizeRebuild(taskId: String, newBaseSha: String, token: String, reason: String) =
            record("rebuild " + newBaseSha, answer)
    }

    private val workflow = ScriptedWorkflow()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(): V31ViewModel = V31ViewModel(workflow, repository, "task-k9m2p4q7x1")

    @Test
    fun `the projection of the task is loaded when the view model starts`() {
        workflow.task = workflow.task.copy(frozen = true, baseSha = "a".repeat(40))
        val model = viewModel()
        assertTrue(model.state.value.task.frozen)
        assertFalse(model.state.value.busy)
    }

    @Test
    fun `an action shows its result and reloads the projection`() {
        val model = viewModel()
        workflow.task = workflow.task.copy(frozen = true)
        model.issueResponse("claude-code-cli", "asgn-8d4e2f1a9c")
        assertEquals(listOf("issue claude-code-cli asgn-8d4e2f1a9c"), workflow.calls)
        assertEquals(true, model.state.value.lastResult?.ok)
        assertTrue(model.state.value.task.frozen)
        assertFalse(model.state.value.busy)
    }

    @Test
    fun `a refusal stays on the screen until it is dismissed`() {
        workflow.answer = V31ActionResult.refused("The response is SUBMITTED.")
        val model = viewModel()
        model.transfer("resp-0001-7f3a9c2e")
        assertEquals(false, model.state.value.lastResult?.ok)
        assertEquals(listOf("The response is SUBMITTED."), model.state.value.lastResult?.messages)
        model.dismissResult()
        assertEquals(null, model.state.value.lastResult)
    }

    @Test
    fun `an exception becomes a refusal instead of a crash`() {
        workflow.failure = IllegalStateException("The provider is unreachable.")
        val model = viewModel()
        model.deliver()
        val result = model.state.value.lastResult
        assertNotNull(result)
        assertEquals(false, result?.ok)
        assertEquals(listOf("The provider is unreachable."), result?.messages)
        assertFalse(model.state.value.busy)
    }

    @Test
    fun `accepting and rejecting use the matching decision`() {
        val model = viewModel()
        model.acceptResponse("resp-0001-7f3a9c2e", "token")
        model.rejectResponse("resp-0001-7f3a9c2e", "token", "Not what the task asked for.")
        assertEquals(
            listOf("signoff resp-0001-7f3a9c2e ACCEPT", "signoff resp-0001-7f3a9c2e REJECT"),
            workflow.calls,
        )
    }
}
