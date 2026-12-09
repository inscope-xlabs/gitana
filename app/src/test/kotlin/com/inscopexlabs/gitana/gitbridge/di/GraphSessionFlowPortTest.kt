package com.inscopexlabs.gitana.gitbridge.di

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import com.inscopexlabs.gitana.gitbridge.core.session.PlanChannel
import com.inscopexlabs.gitana.gitbridge.core.session.PlanOptions
import com.inscopexlabs.gitana.gitbridge.core.session.SessionBootstrapper
import com.inscopexlabs.gitana.gitbridge.core.session.SessionPlanResult
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import com.inscopexlabs.gitana.gitbridge.storage.policy.AndroidPolicySnapshotStore
import com.inscopexlabs.gitana.gitbridge.ui.session.FlowResult
import com.inscopexlabs.gitana.gitbridge.ui.session.TaskEntry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class GraphSessionFlowPortTest {

    private fun newGraph(context: Context, onBranchRead: (String) -> BranchHeadRead = { BranchHeadRead.Missing }): BridgeGraph {
        context.deleteDatabase(BridgeDatabase.DEFAULT_DB_NAME)
        AndroidPolicySnapshotStore.storageFile(context).delete()
        return BridgeGraph(
            context = context,
            repositoryInfoPort = object : RepositoryInfoPort {
                override suspend fun read(repository: String): RepositoryInfoResult =
                    RepositoryInfoResult.Found(RepositoryInfo("example-org/sandbox", isPrivate = true, defaultBranch = "main"))
            },
        ).also { graph ->
            runBlocking {
                graph.loadPolicyConfig()
                val updated = graph.currentPolicyConfig().withChanges(
                    repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("example-org/sandbox"))),
                )
                assertTrue(graph.savePolicyConfig(updated) is PolicyConfigLoadResult.Ok)
            }
        }
    }

    @Test
    fun `draftPlan maps IR-006 digested fields and custom task options into SessionPlan`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = newGraph(context)
        try {
            val port = GraphSessionFlowPort(graph)
            val entry = TaskEntry(
                taskId = "task-f5-opts",
                repository = "example-org/sandbox",
                title = "Read-only investigation",
                objective = "Inspect docs/README.md",
                baseBranch = "develop",
                readablePathsRaw = "docs/README.md",
                allowedOperations = setOf("list_branches", "read_file"),
                lifetimeMinutes = 45,
            )

            assertTrue(port.submitTask(entry) is FlowResult.Ok)
            val drafted = port.draftPlan(entry.taskId, overRelay = false) as FlowResult.Ok
            val view = drafted.value

            assertEquals(1, view.taskRevision)
            assertEquals("develop", view.baseBranch)
            assertEquals(listOf("list_branches", "read_file"), view.operations)
            assertEquals(listOf("list_branches", "read_file"), view.steps)
            assertTrue(view.readablePaths.contains("docs/README.md"))
            assertTrue(view.readablePaths.contains("tasks/task-f5-opts"))
            assertEquals(45 * 60L, view.lifetimeSeconds)
            assertEquals(20, view.maxMutations)
            assertEquals(512, view.maxCommands)
            assertEquals(64 * 1024, view.maxDraftBytes)
            assertTrue(view.digest.length == 64)

            // Duplicate task id returns P2 collision flag
            val duplicate = port.submitTask(entry) as FlowResult.Failed
            assertTrue(duplicate.isCollision)
        } finally {
            graph.close()
        }
    }

    @Test
    fun `confirmPairing validates verification code against live SessionService`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = newGraph(context)
        try {
            val port = GraphSessionFlowPort(graph)
            assertTrue(
                port.submitTask(
                    TaskEntry(
                        taskId = "task-pin-verify",
                        repository = "example-org/sandbox",
                        title = "Verify PIN",
                        objective = "Test challenge entry",
                    ),
                ) is FlowResult.Ok,
            )
            val drafted = graph.sessionPlanService.draft(
                "task-pin-verify",
                PlanOptions(channel = PlanChannel.LOCAL),
            ) as SessionPlanResult.Drafted
            val approved = graph.sessionPlanService.approve("task-pin-verify", drafted.plan.digest) as SessionPlanResult.Approved

            val baseSha = "a".repeat(40)
            val headSha = "b".repeat(40)
            var branchCreated = false
            var taskContent: String? = null
            val bootstrapper = SessionBootstrapper(
                plans = graph.sessionPlanService,
                intake = graph.taskIntake,
                reads = object : BootstrapReadPort {
                    override suspend fun branchHead(repository: String, branch: String): BranchHeadRead =
                        when (branch) {
                            "main" -> BranchHeadRead.Found(baseSha)
                            approved.plan.taskBranch -> if (taskContent != null) BranchHeadRead.Found(headSha) else if (branchCreated) BranchHeadRead.Found(baseSha) else BranchHeadRead.Missing
                            else -> BranchHeadRead.Missing
                        }

                    override suspend fun commit(repository: String, sha: String): CommitRead =
                        CommitRead.Found(listOf(baseSha), listOf(CommitChange("tasks/task-pin-verify/TASK.md", "added")))

                    override suspend fun path(repository: String, path: String, sha: String): PathRead =
                        if (sha == headSha && taskContent != null) PathRead.File(taskContent!!) else PathRead.Missing
                },
                github = object : com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter {
                    override suspend fun dispatch(request: com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope, canonicalPath: String?): com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult =
                        when (request.operation) {
                            com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation.CREATE_BRANCH -> {
                                branchCreated = true
                                com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult.BranchCreated(approved.plan.taskBranch, baseSha)
                            }
                            com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation.WRITE_FILE -> {
                                val args = request.arguments as com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
                                taskContent = args.content
                                com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult.FileWritten(args.path, headSha)
                            }
                            else -> error("unexpected")
                        }
                },
                audit = object : com.inscopexlabs.gitana.gitbridge.core.application.AuditSink {
                    override suspend fun record(request: com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope, result: com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult) = Unit
                },
                writes = graph.writeCoordinator,
                policy = { graph.currentPolicyConfig() },
                clock = graph.clock,
            )
            val receipt = (bootstrapper.bootstrap("task-pin-verify") as BootstrapResult.Completed).receipt
            val created = graph.sessionService.create(receipt) as com.inscopexlabs.gitana.gitbridge.core.session.SessionResult.Created
            val challenge = graph.sessionService.pairingChallengeForOperator(created.session.id)
            assertNotNull(challenge)

            val wrong = port.confirmPairing(created.session.id, if (challenge == "000000") "999999" else "000000")
            assertTrue(wrong is FlowResult.Failed)
            assertFalse((port.openSession() as FlowResult.Ok).value?.state == "ACTIVE")

            val matched = port.confirmPairing(created.session.id, challenge)
            assertTrue(matched is FlowResult.Ok)
            assertEquals("ACTIVE", (matched as FlowResult.Ok).value.state)
        } finally {
            graph.close()
        }
    }
}
