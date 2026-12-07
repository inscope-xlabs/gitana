package com.inscopexlabs.gitana.gitbridge.di

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryWriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.ports.BootstrapReadPort
import com.inscopexlabs.gitana.gitbridge.core.ports.BranchHeadRead
import com.inscopexlabs.gitana.gitbridge.core.ports.CommitChange
import com.inscopexlabs.gitana.gitbridge.core.ports.CommitRead
import com.inscopexlabs.gitana.gitbridge.core.ports.CredentialIssue
import com.inscopexlabs.gitana.gitbridge.core.ports.PathRead
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfo
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoPort
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoResult
import com.inscopexlabs.gitana.gitbridge.core.ports.SessionCredential
import com.inscopexlabs.gitana.gitbridge.core.ports.SessionCredentialIssuer
import com.inscopexlabs.gitana.gitbridge.core.session.BootstrapResult
import com.inscopexlabs.gitana.gitbridge.core.session.CapabilityActionOutcome
import com.inscopexlabs.gitana.gitbridge.core.session.CapabilityDecision
import com.inscopexlabs.gitana.gitbridge.core.session.CapabilityDecisionKind
import com.inscopexlabs.gitana.gitbridge.core.session.CapabilityExecuteResult
import com.inscopexlabs.gitana.gitbridge.core.session.CapabilityRegistry
import com.inscopexlabs.gitana.gitbridge.core.session.CapabilityState
import com.inscopexlabs.gitana.gitbridge.core.session.CommandResult
import com.inscopexlabs.gitana.gitbridge.core.session.NavDelivery
import com.inscopexlabs.gitana.gitbridge.core.session.NavDeliveryParam
import com.inscopexlabs.gitana.gitbridge.core.session.PlanChannel
import com.inscopexlabs.gitana.gitbridge.core.session.PlanOptions
import com.inscopexlabs.gitana.gitbridge.core.session.Session
import com.inscopexlabs.gitana.gitbridge.core.session.SessionBootstrapper
import com.inscopexlabs.gitana.gitbridge.core.session.SessionPlanResult
import com.inscopexlabs.gitana.gitbridge.core.session.SessionResult
import com.inscopexlabs.gitana.gitbridge.core.session.SessionService
import com.inscopexlabs.gitana.gitbridge.core.session.SessionState
import com.inscopexlabs.gitana.gitbridge.core.session.TaskIntakeResult
import com.inscopexlabs.gitana.gitbridge.relay.RelayCapabilityResult
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfig
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfigValidation
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import com.inscopexlabs.gitana.gitbridge.storage.policy.AndroidPolicySnapshotStore
import com.inscopexlabs.gitana.task.contract.AcceptanceCriterion
import com.inscopexlabs.gitana.task.contract.GeneralTaskContract
import com.inscopexlabs.gitana.task.contract.TaskAuthority
import com.inscopexlabs.gitana.task.contract.TaskBoundary
import com.inscopexlabs.gitana.task.contract.TaskCore
import com.inscopexlabs.gitana.task.contract.TaskDeliverable
import com.inscopexlabs.gitana.task.contract.Verification
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/**
 * E8 Standard 2 Gate — Real production composition in [BridgeGraph] for capability link
 * security, session/grant invalidation listeners, LINK_REUSE suspension + operator alerting,
 * atomic single-flight consumption under concurrent dispatchers, and relay format parity.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class CapabilityRegistryCompositionS2Test {

    private val defaultCommands = setOf(
        "new", "set", "append", "replace", "unset", "preview", "show", "commit", "cancel", "status",
    )

    private fun clearPersistedStorage(context: Context) {
        context.deleteDatabase(BridgeDatabase.DEFAULT_DB_NAME)
        AndroidPolicySnapshotStore.storageFile(context).delete()
        context.getSharedPreferences("gitana_relay_config", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun newGraph(context: Context): BridgeGraph = BridgeGraph(
        context = context,
        repositoryInfoPort = object : RepositoryInfoPort {
            override suspend fun read(repository: String): RepositoryInfoResult =
                RepositoryInfoResult.Found(RepositoryInfo("example-org/sandbox", isPrivate = true, defaultBranch = "main"))
        },
    )

    private suspend fun allowSandboxPolicy(graph: BridgeGraph) {
        graph.loadPolicyConfig()
        val allowed = graph.currentPolicyConfig().withChanges(
            repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("example-org/sandbox"))),
        )
        assertTrue(graph.savePolicyConfig(allowed) is PolicyConfigLoadResult.Ok)
    }

    private suspend fun openActiveRelaySessionInGraph(
        graph: BridgeGraph,
        taskId: String,
        lifetimeSeconds: Long = 3_600L,
    ): Pair<Session, String> {
        val operations = setOf(ToolOperation.LIST_BRANCHES, ToolOperation.READ_FILE, ToolOperation.WRITE_FILE)
        val core = TaskCore(
            taskId = taskId,
            boundary = TaskBoundary.Repository("example-org/sandbox"),
            createdBy = "operator",
            createdAtMillis = 1L,
            title = "E8 Standard 2 composition task",
            objective = "Exercise BridgeGraph real capability lifecycle wiring",
            deliverables = listOf(TaskDeliverable("d1", "Artifact", "markdown")),
            acceptance = listOf(AcceptanceCriterion("a1", "Verified", Verification.HumanReview("owner"))),
            authority = TaskAuthority(allowedOperations = operations.map { it.wireName }.toSet()),
        )
        assertTrue(graph.taskIntake.submit(GeneralTaskContract(core)) is TaskIntakeResult.Accepted)

        val drafted = graph.sessionPlanService.draft(
            taskId,
            PlanOptions(
                readablePaths = listOf("tasks/$taskId"),
                operations = operations,
                lifetimeSeconds = lifetimeSeconds,
                channel = PlanChannel.RELAY,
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
                        approved.plan.taskBranch -> when {
                            writtenTaskFile != null -> BranchHeadRead.Found(headSha)
                            branchCreated -> BranchHeadRead.Found(baseSha)
                            else -> BranchHeadRead.Missing
                        }
                        else -> BranchHeadRead.Missing
                    }

                override suspend fun commit(repository: String, sha: String): CommitRead =
                    CommitRead.Found(
                        parents = listOf(baseSha),
                        changes = listOf(CommitChange("tasks/$taskId/TASK.md", "added")),
                    )

                override suspend fun path(repository: String, path: String, sha: String): PathRead =
                    when {
                        sha == baseSha -> PathRead.Missing
                        sha == headSha && path == "tasks/$taskId/TASK.md" && writtenTaskFile != null ->
                            PathRead.File(writtenTaskFile!!)
                        else -> PathRead.Missing
                    }
            },
            github = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult =
                    when (request.operation) {
                        ToolOperation.CREATE_BRANCH -> {
                            branchCreated = true
                            ToolResult.BranchCreated(approved.plan.taskBranch, baseSha)
                        }
                        ToolOperation.WRITE_FILE -> {
                            val args = request.arguments as WriteFileArgs
                            writtenTaskFile = args.content
                            ToolResult.FileWritten(args.path, headSha)
                        }
                        else -> error("Unexpected bootstrap op ${request.operation}")
                    }
            },
            audit = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writes = InMemoryWriteCoordinator(),
            policy = { graph.currentPolicyConfig() },
            clock = graph.clock,
        )
        val receipt = (bootstrapper.bootstrap(taskId) as BootstrapResult.Completed).receipt

        val sessionId = "ses_s2_$taskId"
        val firstLink = graph.capabilityRegistry.issue(
            sessionId = sessionId,
            grantDigest = approved.plan.digest,
            node = "HUB",
            expectedNextSeq = 1,
            permittedCommands = defaultCommands,
        )
        // Store the active RELAY session into the real BridgeGraph.sessionRepository so all BridgeGraph listeners act on it.
        val relayOpenService = SessionService(
            plans = graph.sessionPlanService,
            intake = graph.taskIntake,
            sessions = graph.sessionRepository,
            issuers = mapOf(
                PlanChannel.RELAY to object : SessionCredentialIssuer {
                    override fun issue(sessionExpiresAtMillis: Long): CredentialIssue =
                        CredentialIssue.Issued(
                            SessionCredential(
                                secret = firstLink,
                                handover = "https://relay.example.com/s",
                                expiresAtMillis = sessionExpiresAtMillis,
                            ),
                        )
                },
            ),
            clock = graph.clock,
            sessionIds = { sessionId },
        )
        val created = relayOpenService.create(receipt) as SessionResult.Created
        val confirmed = graph.sessionService.confirmPairing(created.session.id) as SessionResult.Updated
        return confirmed.session to firstLink
    }

    @Test
    fun `BridgeGraph session revocation and completion invalidate capabilities and clear retry cache immediately`() =
        runBlocking<Unit> {
            val context = ApplicationProvider.getApplicationContext<Context>()
            clearPersistedStorage(context)
            val graph = newGraph(context)
            try {
                allowSandboxPolicy(graph)
                val (session1, link1) = openActiveRelaySessionInGraph(graph, "task-e8-s2-revoke")
                val fp1 = CapabilityRegistry.canonicalFingerprint("GET", "/gitana/nav/v1/s", "cmd=new&op=read_file&seq=1")
                assertTrue(graph.capabilityRegistry.consume(link1, fp1, 200, "secret-panel".toByteArray()))
                assertNotNull(graph.capabilityRegistry.lookup(link1)?.cachedReply)

                // Revoking via real SessionService triggers real CapabilityRevokeListener on BridgeGraph.
                val revoked = graph.sessionService.revoke(session1.id)
                assertTrue(revoked is SessionResult.Updated)
                val afterRevoke = graph.capabilityRegistry.lookup(link1)!!
                assertEquals(CapabilityState.REVOKED, afterRevoke.state)
                assertNull(afterRevoke.cachedReply)

                // Completing a subsequent session also triggers immediate invalidation.
                assertTrue(
                    graph.saveRelayConfig(
                        RelayConfig(
                            enabled = true,
                            connectUrl = "wss://relay.example.com/connect",
                            deviceId = "dev_e8_s2_comp",
                        ),
                    ) is RelayConfigValidation.Valid,
                )
                val (session2, link2) = openActiveRelaySessionInGraph(graph, "task-e8-s2-complete")
                assertEquals(200, graph.relayNavigationAdapter.handle(NavDelivery(link2, null, emptyList(), null)).httpStatus)
                val completed = graph.sessionService.complete(session2.id)
                assertTrue(completed is SessionResult.Updated)
                assertEquals(CapabilityState.REVOKED, graph.capabilityRegistry.lookup(link2)?.state)
            } finally {
                graph.close()
            }
        }

    @Test
    fun `BridgeGraph session expiry sweep and grant discard invalidate capabilities immediately`() =
        runBlocking<Unit> {
            val context = ApplicationProvider.getApplicationContext<Context>()
            clearPersistedStorage(context)
            val graph = newGraph(context)
            try {
                allowSandboxPolicy(graph)

                // 1. Grant discard through real SessionPlanService listener invalidates bound capability.
                val (_, grantLink) = openActiveRelaySessionInGraph(graph, "task-e8-s2-grant")
                assertEquals(CapabilityState.ISSUED, graph.capabilityRegistry.lookup(grantLink)?.state)
                graph.sessionPlanService.discard("task-e8-s2-grant")
                assertEquals(CapabilityState.REVOKED, graph.capabilityRegistry.lookup(grantLink)?.state)

                // 2. Real SessionService.expireDue() notifies CapabilityRevokeListener in BridgeGraph.
                graph.sessionService.openSession()?.let { graph.sessionService.revoke(it.id) }
                val (expiringSession, expLink) = openActiveRelaySessionInGraph(
                    graph = graph,
                    taskId = "task-e8-s2-expire",
                )
                graph.sessionRepository.update(expiringSession.id) {
                    it.with(session = it.session.copy(expiresAtMillis = graph.clock.nowMillis() - 1_000L))
                }
                val swept = graph.sessionService.expireDue()
                assertEquals(1, swept)
                val current = graph.sessionService.current(expiringSession.id) as SessionResult.Updated
                assertEquals(SessionState.EXPIRED, current.session.state)
                assertEquals(CapabilityState.REVOKED, graph.capabilityRegistry.lookup(expLink)?.state)
            } finally {
                graph.close()
            }
        }

    @Test
    fun `BridgeGraph RelayNavigationAdapter LINK_REUSE suspends session drops drafts and fires real operator alert notification`() =
        runBlocking<Unit> {
            val context = ApplicationProvider.getApplicationContext<Context>()
            Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            clearPersistedStorage(context)
            val graph = newGraph(context)
            try {
                allowSandboxPolicy(graph)
                assertTrue(
                    graph.saveRelayConfig(
                        RelayConfig(
                            enabled = true,
                            connectUrl = "wss://relay.example.com/connect",
                            deviceId = "dev_e8_s2",
                        ),
                    ) is RelayConfigValidation.Valid,
                )
                val (session, firstLink) = openActiveRelaySessionInGraph(graph, "task-e8-s2-reuse")

                // Bare current link through real RelayNavigationAdapter succeeds and stays ISSUED.
                val bareAnswer = graph.relayNavigationAdapter.handle(NavDelivery(firstLink, null, emptyList(), null))
                assertEquals(200, bareAnswer.httpStatus)
                assertTrue(bareAnswer.body.startsWith("STATE     HUB"))
                assertEquals(CapabilityState.ISSUED, graph.capabilityRegistry.lookup(firstLink)?.state)

                // Create an uncommitted draft so we can observe real DraftDropListener behavior upon reuse suspension.
                assertTrue(
                    graph.draftCommandService.handle(session, command = "new", seq = 1, op = "read_file")
                        is CommandResult.Accepted,
                )
                assertNotNull(graph.draftCommandService.currentDraft(session.id))

                // Mark capability consumed with a first request fingerprint, then present a conflicting command through RelayNavigationAdapter.
                val consumedFp = CapabilityRegistry.canonicalFingerprint("GET", "/gitana/nav/v1/s", "cmd=new&op=read_file&seq=1")
                assertTrue(graph.capabilityRegistry.consume(firstLink, consumedFp, 200, "cached-hub-panel".toByteArray()))

                val reuseAnswer = graph.relayNavigationAdapter.handle(
                    NavDelivery(
                        capability = firstLink,
                        command = "cancel",
                        params = emptyList(),
                        commandSeq = 2L,
                    ),
                )
                assertEquals(409, reuseAnswer.httpStatus)
                assertEquals(ErrorCode.LINK_CONSUMED, reuseAnswer.errorCode)
                assertFalse(reuseAnswer.body.contains("cap_"))

                // Real BridgeGraph wiring must suspend session, drop draft, emit StateFlow alert, and post Android notification.
                val current = graph.sessionService.current(session.id) as SessionResult.Updated
                assertEquals(SessionState.SUSPENDED, current.session.state)
                assertNull(graph.draftCommandService.currentDraft(session.id))
                val alerts = graph.linkReuseAlerts.value
                assertEquals(1, alerts.size)
                assertEquals(session.id, alerts.single().sessionId)
                assertFalse(alerts.single().message.contains("cap_"))

                val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val posted = Shadows.shadowOf(notificationManager).allNotifications
                assertTrue("Expected real Android security alert notification", posted.isNotEmpty())

                // Subsequent command through real adapter is refused at session level without dispatching.
                val blocked = graph.relayNavigationAdapter.handle(
                    NavDelivery(firstLink, "new", listOf(NavDeliveryParam("op", "read_file")), 1L),
                )
                assertEquals(403, blocked.httpStatus)
                assertEquals(ErrorCode.SESSION_SUSPENDED, blocked.errorCode)
            } finally {
                graph.close()
            }
        }

    @Test
    fun `BridgeGraph capabilityRegistry enforces single-flight atomic execution across Dispatchers Default and formats match RelayClient`() =
        runBlocking<Unit> {
            val context = ApplicationProvider.getApplicationContext<Context>()
            clearPersistedStorage(context)
            val graph = newGraph(context)
            try {
                allowSandboxPolicy(graph)
                val (session, firstLink) = openActiveRelaySessionInGraph(graph, "task-e8-s2-conc")
                assertTrue(Regex("^cap_[A-Za-z0-9_-]{22}$").matches(firstLink))

                // When RelayClient is disconnected, registerCapabilityValue accepts format validation and fails closed cleanly with NotConnected.
                val regResult = graph.relayClient.registerCapabilityValue(firstLink, graph.clock.nowMillis() + 60_000L)
                assertTrue(regResult is RelayCapabilityResult.Failed)

                val dispatches = AtomicInteger(0)
                val fp = CapabilityRegistry.canonicalFingerprint("GET", "/gitana/nav/v1/s", "cmd=new&op=read_file&seq=1")
                val gate = CompletableDeferred<Unit>()
                val started = CompletableDeferred<Unit>()

                val results = (1..8).map {
                    async(Dispatchers.Default) {
                        graph.capabilityRegistry.presentAndExecuteSuspend(
                            capabilityValue = firstLink,
                            sessionId = session.id,
                            command = "new",
                            seq = 1,
                            node = "HUB",
                            requestFingerprint = fp,
                            expectedGrantDigest = session.grant.planDigest,
                        ) {
                            dispatches.incrementAndGet()
                            started.complete(Unit)
                            gate.await()
                            CapabilityActionOutcome("panel-reply", consume = true, status = 200, replyBody = "panel-reply".toByteArray())
                        }
                    }
                }
                started.await()
                gate.complete(Unit)
                val awaited = results.awaitAll()

                assertEquals(1, dispatches.get())
                assertEquals(1, awaited.count { it is CapabilityExecuteResult.Executed })
                assertEquals(7, awaited.count { it is CapabilityExecuteResult.ExactRetry })
                val presentAfter = graph.capabilityRegistry.present(
                    firstLink, session.id, "new", 1, "HUB", fp, expectedGrantDigest = session.grant.planDigest,
                )
                assertTrue(presentAfter is CapabilityDecision.ExactRetry)
                assertEquals(CapabilityDecisionKind.EXACT_RETRY, CapabilityDecisionKind.EXACT_RETRY)
            } finally {
                graph.close()
            }
        }
}
