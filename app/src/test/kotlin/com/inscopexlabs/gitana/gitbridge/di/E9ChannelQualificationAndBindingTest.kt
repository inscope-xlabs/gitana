package com.inscopexlabs.gitana.gitbridge.di

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.ports.BootstrapReadPort
import com.inscopexlabs.gitana.gitbridge.core.ports.BranchHeadRead
import com.inscopexlabs.gitana.gitbridge.core.ports.CommitChange
import com.inscopexlabs.gitana.gitbridge.core.ports.CommitRead
import com.inscopexlabs.gitana.gitbridge.core.ports.PathRead
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfo
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoPort
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoResult
import com.inscopexlabs.gitana.gitbridge.core.session.BootstrapResult
import com.inscopexlabs.gitana.gitbridge.core.session.ChannelTier
import com.inscopexlabs.gitana.gitbridge.core.session.CommandResult
import com.inscopexlabs.gitana.gitbridge.core.session.PlanChannel
import com.inscopexlabs.gitana.gitbridge.core.session.PlanOptions
import com.inscopexlabs.gitana.gitbridge.core.session.ProbeObservation
import com.inscopexlabs.gitana.gitbridge.core.session.ProbeResult
import com.inscopexlabs.gitana.gitbridge.core.session.SessionBootstrapper
import com.inscopexlabs.gitana.gitbridge.core.session.SessionPlanResult
import com.inscopexlabs.gitana.gitbridge.core.session.SessionResult
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import com.inscopexlabs.gitana.gitbridge.storage.policy.AndroidPolicySnapshotStore
import com.inscopexlabs.gitana.gitbridge.ui.session.FlowResult
import com.inscopexlabs.gitana.gitbridge.ui.session.QualifiedChannelRef
import com.inscopexlabs.gitana.gitbridge.ui.session.SessionFlowViewModel
import com.inscopexlabs.gitana.gitbridge.ui.session.SessionStage
import com.inscopexlabs.gitana.gitbridge.ui.session.TaskEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * E9 / IR-009: Composition tests verifying Setup -> BridgeGraph -> Session binding ->
 * DraftCommandService E9 gate, remaining fail-closed unless a Tier-C qualified channel is bound.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class E9ChannelQualificationAndBindingTest {

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun clearStorage(context: Context) {
        context.deleteDatabase(BridgeDatabase.DEFAULT_DB_NAME)
        AndroidPolicySnapshotStore.storageFile(context).delete()
    }

    private fun newGraph(context: Context): BridgeGraph = BridgeGraph(
        context = context,
        repositoryInfoPort = object : RepositoryInfoPort {
            override suspend fun read(repository: String): RepositoryInfoResult =
                RepositoryInfoResult.Found(RepositoryInfo("example-org/sandbox", isPrivate = true, defaultBranch = "main"))
        },
    )

    private fun tierBObservations(): List<ProbeObservation> = listOf(
        ProbeObservation("PRB-01", ProbeResult.PASS),
        ProbeObservation("PRB-03", ProbeResult.PASS),
        ProbeObservation("PRB-11", ProbeResult.PASS),
        ProbeObservation("PRB-04", ProbeResult.FAIL),
    )

    private fun tierCObservations(): List<ProbeObservation> {
        val app = listOf("PRB-01", "PRB-03", "PRB-04", "PRB-05", "PRB-07", "PRB-09", "PRB-11")
            .map { ProbeObservation(it, ProbeResult.PASS) } +
            listOf(
                ProbeObservation("PRB-06", ProbeResult.PASS, measured = mapOf("max_url_chars" to "900")),
                ProbeObservation("PRB-12", ProbeResult.PASS, measured = mapOf("execution" to "none", "consumption" to "none")),
            )
        val impl = listOf(
            "PRB-13", "PRB-14", "PRB-15", "PRB-16", "PRB-17", "PRB-18", "PRB-19", "PRB-20",
            "PRB-21", "PRB-22", "PRB-23", "PRB-24", "PRB-25", "PRB-26", "PRB-27", "PRB-28",
        ).map { ProbeObservation(it, ProbeResult.PASS) }
        return app + impl
    }

    private suspend fun bootstrapLocalSession(graph: BridgeGraph, taskId: String): String {
        graph.loadPolicyConfig()
        val allowed = graph.currentPolicyConfig().withChanges(
            repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("example-org/sandbox"))),
        )
        assertTrue(graph.savePolicyConfig(allowed) is PolicyConfigLoadResult.Ok)

        val port = GraphSessionFlowPort(graph)
        assertTrue(
            port.submitTask(
                TaskEntry(
                    taskId = taskId,
                    repository = "example-org/sandbox",
                    title = "E9 Binding Test",
                    objective = "Test channel binding gate",
                    overRelay = false,
                ),
            ) is FlowResult.Ok,
        )
        val drafted = graph.sessionPlanService.draft(
            taskId,
            PlanOptions(
                readablePaths = listOf("tasks/$taskId"),
                operations = setOf(ToolOperation.READ_FILE, ToolOperation.WRITE_FILE, ToolOperation.CREATE_PULL_REQUEST),
                channel = PlanChannel.LOCAL,
            ),
        ) as SessionPlanResult.Drafted
        val approved = graph.sessionPlanService.approve(taskId, drafted.plan.digest) as SessionPlanResult.Approved

        val baseSha = "a".repeat(40)
        val headSha = "b".repeat(40)
        var branchCreated = false
        var writtenTaskFile: String? = null
        val bootstrapper = SessionBootstrapper(
            plans = graph.sessionPlanService,
            intake = graph.taskIntake,
            reads = object : BootstrapReadPort {
                override suspend fun branchHead(repository: String, branch: String): BranchHeadRead =
                    when (branch) {
                        "main" -> BranchHeadRead.Found(baseSha)
                        approved.plan.taskBranch -> if (writtenTaskFile != null) BranchHeadRead.Found(headSha) else if (branchCreated) BranchHeadRead.Found(baseSha) else BranchHeadRead.Missing
                        else -> BranchHeadRead.Missing
                    }

                override suspend fun commit(repository: String, sha: String): CommitRead =
                    CommitRead.Found(listOf(baseSha), listOf(CommitChange("tasks/$taskId/TASK.md", "added")))

                override suspend fun path(repository: String, path: String, sha: String): PathRead =
                    if (sha == headSha && path == "tasks/$taskId/TASK.md" && writtenTaskFile != null) PathRead.File(writtenTaskFile!!) else PathRead.Missing
            },
            github = object : com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter {
                override suspend fun dispatch(request: com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope, canonicalPath: String?): ToolResult =
                    when (request.operation) {
                        ToolOperation.CREATE_BRANCH -> {
                            branchCreated = true
                            ToolResult.BranchCreated(approved.plan.taskBranch, baseSha)
                        }
                        ToolOperation.WRITE_FILE -> {
                            val args = request.arguments as com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
                            writtenTaskFile = args.content
                            ToolResult.FileWritten(args.path, headSha)
                        }
                        else -> error("unexpected")
                    }
            },
            audit = object : com.inscopexlabs.gitana.gitbridge.core.application.AuditSink {
                override suspend fun record(request: com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope, result: ToolResult) = Unit
            },
            writes = graph.writeCoordinator,
            policy = { graph.currentPolicyConfig() },
            clock = graph.clock,
        )
        val receipt = (bootstrapper.bootstrap(taskId) as BootstrapResult.Completed).receipt
        val created = graph.sessionService.create(receipt) as SessionResult.Created
        graph.sessionService.confirmPairing(created.session.id)
        return created.session.id
    }

    @Test
    fun `setup port records channel qualifications and surfaces them to session flow port`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearStorage(context)
        val graph = newGraph(context)
        try {
            val setupPort = GraphSetupPort(graph)
            val sessionPort = GraphSessionFlowPort(graph)

            val recB = setupPort.recordChannelQualification("AppB", "Free", "Default", tierBObservations())
            assertEquals(ChannelTier.B, recB.applicationTier)
            assertFalse(recB.agentContentEnabled)

            val recC = setupPort.recordChannelQualification("AppC", "Pro", "Link", tierCObservations())
            assertEquals(ChannelTier.C, recC.applicationTier)
            assertTrue(recC.agentContentEnabled)

            val listed = sessionPort.availableChannels()
            assertEquals(2, listed.size)
            val refB = listed.first { it.applicationId == "AppB" }
            val refC = listed.first { it.applicationId == "AppC" }
            assertEquals("B", refB.tier)
            assertFalse(refB.agentContentEnabled)
            assertEquals("C", refC.tier)
            assertTrue(refC.agentContentEnabled)
        } finally {
            graph.close()
        }
    }

    @Test
    fun `session channel binding enforces Tier C gate and clears when session ends`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearStorage(context)
        val graph = newGraph(context)
        try {
            val sessionId = bootstrapLocalSession(graph, "task-e9-bind")
            val session = (graph.sessionService.current(sessionId) as SessionResult.Updated).session

            // Unbound session is fail-closed.
            assertNull(graph.sessionChannelQualification(sessionId))
            assertFalse(graph.isAgentContentQualifiedForSession(sessionId))
            val unboundRefused = graph.draftCommandService.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
            assertTrue(unboundRefused is CommandResult.Refused)
            assertEquals(ErrorCode.FORBIDDEN, (unboundRefused as CommandResult.Refused).errorCode)

            // Bound to Tier B remains fail-closed.
            graph.recordChannelQualification("AppB", "Free", "Default", tierBObservations())
            graph.bindSessionChannel(sessionId, "AppB", "Free", "Default")
            assertFalse(graph.isAgentContentQualifiedForSession(sessionId))
            assertEquals("AppB / Free / Default" to false, graph.sessionChannelQualification(sessionId))

            // Bound to Tier C qualifies write_file.
            graph.recordChannelQualification("AppC", "Pro", "Link", tierCObservations())
            graph.bindSessionChannel(sessionId, "AppC", "Pro", "Link")
            assertTrue(graph.isAgentContentQualifiedForSession(sessionId))
            assertEquals("AppC / Pro / Link" to true, graph.sessionChannelQualification(sessionId))
            val accepted = graph.draftCommandService.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
            assertTrue(accepted is CommandResult.Accepted)

            // Revoking the session drops both drafts and channel binding.
            assertTrue(graph.sessionService.revoke(sessionId) is SessionResult.Updated)
            assertNull(graph.sessionChannelQualification(sessionId))
            assertFalse(graph.isAgentContentQualifiedForSession(sessionId))
        } finally {
            graph.close()
        }
    }

    @Test
    fun `SessionFlowViewModel forwards selected relay channel to SessionFlowPort`() {
        val recordedChannel = QualifiedChannelRef("AppC", "Pro", "Link", "C", agentContentEnabled = true)
        var capturedChannel: QualifiedChannelRef? = null
        val port = object : com.inscopexlabs.gitana.gitbridge.ui.session.SessionFlowPort {
            override suspend fun availableChannels(): List<QualifiedChannelRef> = listOf(recordedChannel)
            override suspend fun submitTask(entry: TaskEntry): FlowResult<String> = FlowResult.Ok(entry.taskId)
            override suspend fun draftPlan(taskId: String, overRelay: Boolean): FlowResult<com.inscopexlabs.gitana.gitbridge.ui.session.PlanView> =
                draftPlan(taskId, overRelay, null)
            override suspend fun draftPlan(
                taskId: String,
                overRelay: Boolean,
                channel: QualifiedChannelRef?,
            ): FlowResult<com.inscopexlabs.gitana.gitbridge.ui.session.PlanView> {
                capturedChannel = channel
                return FlowResult.Ok(
                    com.inscopexlabs.gitana.gitbridge.ui.session.PlanView(
                        taskId, "example-org/sandbox", "main", "agent/$taskId", "tasks/$taskId",
                        listOf("read_file", "write_file"), listOf("TASK.md"), 3_600L, "digest-1",
                        overRelay = overRelay, channel = channel,
                    ),
                )
            }
            override suspend fun approvePlan(taskId: String, digest: String) = FlowResult.Failed("unused")
            override suspend fun discardPlan(taskId: String) = FlowResult.Ok(Unit)
            override suspend fun bootstrap(taskId: String) = FlowResult.Failed("unused")
            override suspend fun startSession(taskId: String) = FlowResult.Failed("unused")
            override suspend fun openSession() = FlowResult.Ok(null)
            override suspend fun sessionState(sessionId: String) = FlowResult.Failed("unused")
            override suspend fun confirmPairing(sessionId: String) = FlowResult.Failed("unused")
            override suspend fun pause(sessionId: String) = FlowResult.Failed("unused")
            override suspend fun resume(sessionId: String) = FlowResult.Failed("unused")
            override suspend fun revoke(sessionId: String) = FlowResult.Failed("unused")
        }

        val vm = SessionFlowViewModel(port)
        assertEquals(listOf(recordedChannel), vm.uiState.value.availableChannels)

        vm.submitTask(TaskEntry("task-r1", "example-org/sandbox", "Title", "Obj", overRelay = true, channel = recordedChannel))
        assertEquals(SessionStage.PLAN_REVIEW, vm.uiState.value.stage)
        assertEquals(recordedChannel, capturedChannel)
        assertEquals(recordedChannel, vm.uiState.value.plan?.channel)
    }
}
