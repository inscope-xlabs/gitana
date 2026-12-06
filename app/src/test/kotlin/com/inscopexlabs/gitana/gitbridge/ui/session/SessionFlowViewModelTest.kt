package com.inscopexlabs.gitana.gitbridge.ui.session

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Plan task F5: the operator's path from task entry to a paired session, driven with a fake port. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionFlowViewModelTest {

    private class FakePort : SessionFlowPort {
        var submit: FlowResult<String> = FlowResult.Ok("task-1")
        var bootstrapResult: FlowResult<BootstrapView> = FlowResult.Ok(BootstrapView("agent/task-1", "0123456789abcdef"))
        var state = SessionStateView("sess-1", "AWAITING_PIN", 9_000L, "123456", false)
        var open: FlowResult<SessionStateView?> = FlowResult.Ok(null)
        val calls = mutableListOf<String>()
        var draftedOverRelay: Boolean? = null

        private val plan = PlanView(
            "task-1", "example-org/sandbox", "main", "agent/task-1", "tasks/task-1",
            listOf("read_file", "write_file"), listOf("TASK.md"), 3_600L, "digest-1",
        )

        override suspend fun submitTask(entry: TaskEntry): FlowResult<String> { calls += "submit"; return submit }
        override suspend fun draftPlan(taskId: String, overRelay: Boolean): FlowResult<PlanView> {
            calls += "draft"; draftedOverRelay = overRelay; return FlowResult.Ok(plan.copy(overRelay = overRelay))
        }
        override suspend fun approvePlan(taskId: String, digest: String): FlowResult<PlanView> {
            calls += "approve:$digest"; return FlowResult.Ok(plan)
        }
        override suspend fun discardPlan(taskId: String): FlowResult<Unit> { calls += "discard"; return FlowResult.Ok(Unit) }
        override suspend fun bootstrap(taskId: String): FlowResult<BootstrapView> { calls += "bootstrap"; return bootstrapResult }
        override suspend fun startSession(taskId: String): FlowResult<HandoverView> {
            calls += "start"; return FlowResult.Ok(HandoverView("sess-1", "secret-handover", 9_000L))
        }
        override suspend fun openSession(): FlowResult<SessionStateView?> = open
        override suspend fun sessionState(sessionId: String) = FlowResult.Ok(state)
        override suspend fun confirmPairing(sessionId: String): FlowResult<SessionStateView> {
            calls += "confirm"; state = state.copy(state = "ACTIVE", pairingChallenge = null); return FlowResult.Ok(state)
        }
        override suspend fun pause(sessionId: String): FlowResult<SessionStateView> {
            calls += "pause"; state = state.copy(state = "SUSPENDED"); return FlowResult.Ok(state)
        }
        override suspend fun resume(sessionId: String): FlowResult<SessionStateView> {
            calls += "resume"; state = state.copy(state = "ACTIVE"); return FlowResult.Ok(state)
        }
        override suspend fun revoke(sessionId: String): FlowResult<SessionStateView> {
            calls += "revoke"; state = state.copy(state = "REVOKED", terminal = true, pairingChallenge = null); return FlowResult.Ok(state)
        }
    }

    private val entry = TaskEntry("task-1", "example-org/sandbox", "Add a document", "Propose docs/hello.md.")

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `a submitted task is drafted and shown for review`() {
        val port = FakePort()
        val vm = SessionFlowViewModel(port)

        vm.submitTask(entry)

        val state = vm.uiState.value
        assertEquals(SessionStage.PLAN_REVIEW, state.stage)
        assertEquals("digest-1", state.plan?.digest)
        assertFalse(state.planApproved)
        assertEquals(listOf("submit", "draft"), port.calls)
    }

    @Test
    fun `the plan is drafted for the path the operator chose`() {
        val port = FakePort()
        val vm = SessionFlowViewModel(port)

        vm.submitTask(entry.copy(overRelay = true))

        assertEquals(true, port.draftedOverRelay)
        assertTrue(vm.uiState.value.plan?.overRelay == true)
    }

    @Test
    fun `a refused task stays on entry and shows the reason`() {
        val port = FakePort().apply { submit = FlowResult.Failed("repository: malformed") }
        val vm = SessionFlowViewModel(port)

        vm.submitTask(entry)

        assertEquals(SessionStage.ENTRY, vm.uiState.value.stage)
        assertEquals("repository: malformed", vm.uiState.value.errorMessage)
        assertEquals(listOf("submit"), port.calls)
    }

    @Test
    fun `approving the plan approves its digest, bootstraps and starts a session awaiting pairing`() {
        val port = FakePort()
        val vm = SessionFlowViewModel(port)
        vm.submitTask(entry)

        vm.approvePlanAndStart()

        val state = vm.uiState.value
        assertEquals(SessionStage.SESSION, state.stage)
        assertTrue(state.planApproved)
        assertEquals("agent/task-1", state.bootstrap?.taskBranch)
        assertNotNull(state.handover)
        assertEquals("123456", state.session?.pairingChallenge)
        assertEquals(listOf("submit", "draft", "approve:digest-1", "bootstrap", "start"), port.calls)
    }

    @Test
    fun `a failed bootstrap leaves the plan on screen and starts no session`() {
        val port = FakePort().apply { bootstrapResult = FlowResult.Failed("Bootstrap failed at CREATE_BRANCH") }
        val vm = SessionFlowViewModel(port)
        vm.submitTask(entry)

        vm.approvePlanAndStart()

        val state = vm.uiState.value
        assertEquals(SessionStage.PLAN_REVIEW, state.stage)
        assertNull(state.handover)
        assertEquals("Bootstrap failed at CREATE_BRANCH", state.errorMessage)
        assertFalse(port.calls.contains("start"))
    }

    @Test
    fun `copying the handover clears the secret from the state`() {
        val vm = SessionFlowViewModel(FakePort())
        vm.submitTask(entry)
        vm.approvePlanAndStart()

        vm.handoverCopied()

        assertNull(vm.uiState.value.handover)
    }

    @Test
    fun `pairing, pause, resume and revoke each reach the port and end the session on revoke`() {
        val port = FakePort()
        val vm = SessionFlowViewModel(port)
        vm.submitTask(entry)
        vm.approvePlanAndStart()

        vm.confirmPairing()
        assertEquals("ACTIVE", vm.uiState.value.session?.state)
        assertNull(vm.uiState.value.session?.pairingChallenge)

        vm.pause()
        assertEquals("SUSPENDED", vm.uiState.value.session?.state)
        vm.resume()
        assertEquals("ACTIVE", vm.uiState.value.session?.state)

        vm.revoke()
        assertTrue(vm.uiState.value.session?.terminal == true)
        assertNull(vm.uiState.value.handover)
        assertEquals(listOf("confirm", "pause", "resume", "revoke"), port.calls.takeLast(4))
    }

    @Test
    fun `discarding the plan returns to entry`() {
        val port = FakePort()
        val vm = SessionFlowViewModel(port)
        vm.submitTask(entry)

        vm.rejectPlan()

        assertEquals(SessionStage.ENTRY, vm.uiState.value.stage)
        assertNull(vm.uiState.value.plan)
        assertTrue(port.calls.contains("discard"))
    }

    @Test
    fun `a new screen shows the session that is still open, without a handover, and can revoke it`() {
        val port = FakePort().apply {
            state = state.copy(state = "ACTIVE", pairingChallenge = null)
            open = FlowResult.Ok(state)
        }

        val vm = SessionFlowViewModel(port)

        assertEquals(SessionStage.SESSION, vm.uiState.value.stage)
        assertEquals("sess-1", vm.uiState.value.session?.sessionId)
        assertNull(vm.uiState.value.handover)
        assertEquals(SessionFlowViewModel.RECOVERED_MESSAGE, vm.uiState.value.statusMessage)

        vm.revoke()

        assertTrue(vm.uiState.value.session?.terminal == true)
        assertEquals(listOf("revoke"), port.calls)
    }

    @Test
    fun `a task is not submitted until it is known that no session is open`() {
        val port = FakePort().apply { open = FlowResult.Failed("unreadable") }
        val vm = SessionFlowViewModel(port)

        vm.submitTask(entry)

        assertEquals(SessionStage.ENTRY, vm.uiState.value.stage)
        assertEquals("unreadable", vm.uiState.value.errorMessage)
        assertTrue(port.calls.isEmpty())

        port.open = FlowResult.Ok(port.state)
        vm.submitTask(entry)

        assertEquals(SessionStage.SESSION, vm.uiState.value.stage)
        assertTrue(port.calls.isEmpty())
    }

    @Test
    fun `the handover never appears in its string form`() {
        assertFalse(HandoverView("sess-1", "secret-handover", 1L).toString().contains("secret-handover"))
    }
}
