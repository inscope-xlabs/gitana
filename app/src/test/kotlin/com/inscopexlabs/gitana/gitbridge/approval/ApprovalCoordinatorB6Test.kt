package com.inscopexlabs.gitana.gitbridge.approval

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.application.BridgeService
import com.inscopexlabs.gitana.gitbridge.core.application.GuardDecision
import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryWriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalDeadlines
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.ui.approvals.ApprovalsViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class ApprovalCoordinatorB6Test {

    /**
     * A clock that reads the test scheduler's virtual time.
     *
     * Standard 2 – Stage 5: The deadline arithmetic and the coroutine timeout
     *                       read the same clock, so a test states the time it
     *                       means instead of racing the wall clock.
     */
    private class VirtualClock(private val scheduler: TestCoroutineScheduler) : ClockPort {
        override fun nowMillis(): Long = scheduler.currentTime
    }

    private class FakeNotifier(
        private val nextResult: () -> NotificationPostResult = { NotificationPostResult.Posted },
    ) : ApprovalNotifier {
        val shown = CopyOnWriteArrayList<ApprovalSummary>()
        val cancelled = CopyOnWriteArrayList<String>()

        override fun showApprovalNotification(summary: ApprovalSummary): NotificationPostResult {
            shown += summary
            return nextResult()
        }

        override fun cancelNotification(requestId: String) {
            cancelled += requestId
        }
    }

    private fun writeRequest(
        clock: ClockPort,
        id: String = "req-b6-1",
        transport: TransportKind = TransportKind.LOCALHOST,
        expiresAtMillis: Long = clock.nowMillis() + 60_000L,
        secretContent: String = "SUPER_SECRET_FILE_BODY_NOT_FOR_NOTIFICATION",
    ) = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = id,
        issuedAtMillis = clock.nowMillis(),
        expiresAtMillis = expiresAtMillis,
        principal = Principal("local-client:test", transport),
        operation = ToolOperation.WRITE_FILE,
        arguments = WriteFileArgs(
            repo = "acme/widgets",
            path = "docs/hello.md",
            content = secretContent,
            branch = "feature/test",
            message = "Update docs",
        ),
    )

    private fun wiredService(
        coordinator: ApprovalCoordinator,
        githubCalls: AtomicInteger,
        clock: ClockPort,
    ): BridgeService {
        val pipeline = RequestPipeline(
            policyEngine = object : PolicyEngine {
                override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?): PolicyDecision =
                    PolicyDecision(allowed = true, requiresApproval = true, reason = "Confirmation required")
            },
            approvalGate = coordinator,
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                    githubCalls.incrementAndGet()
                    return ToolResult.FileWritten("docs/hello.md", "deadbeef")
                }
            },
            auditSink = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = clock,
        )
        return BridgeService(pipeline, clock = clock).also { service ->
            coordinator.setEligibilityCheck(service::isAwaitingApproval)
        }
    }

    @Test
    fun `approve before timeout executes GitHub dispatch and cleans up pending notification`() = runTest(UnconfinedTestDispatcher()) {
        val clock = VirtualClock(testScheduler)
        val notifier = FakeNotifier()
        val coordinator = ApprovalCoordinator(notifier = notifier, clock = clock)
        val githubCalls = AtomicInteger(0)
        val service = wiredService(coordinator, githubCalls, clock)
        val receiver = ApprovalNotificationReceiver(coordinator)

        val req = writeRequest(clock, id = "req-approve-ok")
        val job = async { service.submit(req) }
        while (!coordinator.isPending("req-approve-ok")) {
            delay(5L)
        }

        assertEquals(1, notifier.shown.size)
        val summary = notifier.shown.single()
        // Credential & file-content isolation check.
        assertFalse(summary.reason.contains("SUPER_SECRET"))
        assertFalse(summary.toString().contains("SUPER_SECRET"))

        val approved = receiver.onNotificationIntentAction(
            action = ApprovalNotificationReceiver.ACTION_APPROVE,
            requestId = summary.requestId,
            approvalToken = summary.approvalToken,
        )
        assertTrue(approved)

        val response = job.await()
        assertEquals(RequestState.SUCCEEDED, response.state)
        assertEquals(1, githubCalls.get())
        assertFalse(coordinator.isPending("req-approve-ok"))
        assertTrue(notifier.cancelled.contains("req-approve-ok"))
    }

    @Test
    fun `decline before timeout transitions to REJECTED and never calls GitHub`() = runTest(UnconfinedTestDispatcher()) {
        val clock = VirtualClock(testScheduler)
        val notifier = FakeNotifier()
        val coordinator = ApprovalCoordinator(notifier = notifier, clock = clock)
        val githubCalls = AtomicInteger(0)
        val service = wiredService(coordinator, githubCalls, clock)
        val receiver = ApprovalNotificationReceiver(coordinator)

        val job = async { service.submit(writeRequest(clock, id = "req-decline")) }
        while (!coordinator.isPending("req-decline")) {
            delay(5L)
        }
        val token = notifier.shown.single().approvalToken

        assertTrue(
            receiver.onNotificationIntentAction(
                action = ApprovalNotificationReceiver.ACTION_DECLINE,
                requestId = "req-decline",
                approvalToken = token,
            ),
        )
        val response = job.await()
        assertEquals(RequestState.REJECTED, response.state)
        assertEquals(ErrorCode.APPROVAL_DECLINED, response.error?.code)
        assertEquals(0, githubCalls.get())
        assertFalse(coordinator.isPending("req-decline"))
        assertTrue(notifier.cancelled.contains("req-decline"))
    }

    @Test
    fun `timeout with no decision enforces bounded approval window and never calls GitHub`() = runTest(UnconfinedTestDispatcher()) {
        val clock = VirtualClock(testScheduler)
        val notifier = FakeNotifier()
        val coordinator = ApprovalCoordinator(
            notifier = notifier,
            clock = clock,
            relayWindowMillis = 60L,
            localWindowMillis = 120L,
        )
        val githubCalls = AtomicInteger(0)
        val service = wiredService(coordinator, githubCalls, clock)

        val now = clock.nowMillis()
        val req = writeRequest(clock,
            id = "req-timeout",
            transport = TransportKind.RELAY,
            expiresAtMillis = now + 10_000L,
        )
        val response = withTimeoutOrNull(1_000L) { service.submit(req) }
        assertNotNull("Timeout must complete cleanly", response)
        assertEquals(RequestState.REJECTED, response!!.state)
        assertEquals(ErrorCode.TIMEOUT, response.error?.code)
        assertEquals(0, githubCalls.get())
        assertFalse(coordinator.isPending("req-timeout"))
        assertTrue(notifier.cancelled.contains("req-timeout"))
    }

    @Test
    fun `request expiry while waiting transitions to EXPIRED and cancels notification without GitHub call`() = runTest(UnconfinedTestDispatcher()) {
        val clock = VirtualClock(testScheduler)
        val notifier = FakeNotifier()
        val coordinator = ApprovalCoordinator(notifier = notifier, clock = clock)
        val githubCalls = AtomicInteger(0)
        val service = wiredService(coordinator, githubCalls, clock)

        val now = clock.nowMillis()
        val req = writeRequest(clock, id = "req-expiry", expiresAtMillis = now + 60L)
        val response = withTimeoutOrNull(1_000L) { service.submit(req) }
        assertNotNull(response)
        assertEquals(RequestState.EXPIRED, response!!.state)
        assertEquals(ErrorCode.EXPIRED, response.error?.code)
        assertEquals(0, githubCalls.get())
        assertFalse(coordinator.isPending("req-expiry"))
        assertTrue(notifier.cancelled.contains("req-expiry"))
    }

    @Test
    fun `cancellation while waiting cleans up pending waiter and notification with zero GitHub calls`() = runTest(UnconfinedTestDispatcher()) {
        val clock = VirtualClock(testScheduler)
        val notifier = FakeNotifier()
        val coordinator = ApprovalCoordinator(notifier = notifier, clock = clock)
        val githubCalls = AtomicInteger(0)
        val service = wiredService(coordinator, githubCalls, clock)
        val cancellationObserved = AtomicBoolean(false)

        val job = launch {
            try {
                service.submit(writeRequest(clock, id = "req-cancel-wait"))
            } catch (_: CancellationException) {
                cancellationObserved.set(true)
            }
        }
        while (!coordinator.isPending("req-cancel-wait")) {
            delay(5L)
        }
        job.cancel()
        job.join()

        assertTrue(cancellationObserved.get())
        assertEquals(RequestState.CANCELLED, service.getStatus("req-cancel-wait"))
        assertFalse(coordinator.isPending("req-cancel-wait"))
        assertEquals(0, githubCalls.get())
        assertTrue(notifier.cancelled.contains("req-cancel-wait"))
    }

    @Test
    fun `duplicate pending requestId does not overwrite live waiter`() = runTest(UnconfinedTestDispatcher()) {
        val clock = VirtualClock(testScheduler)
        val notifier = FakeNotifier()
        val coordinator = ApprovalCoordinator(notifier = notifier, clock = clock)
        val first = async {
            coordinator.requestApproval(writeRequest(clock, id = "dup-1"), "First request")
        }
        while (!coordinator.isPending("dup-1")) {
            delay(5L)
        }

        val secondResult = withTimeoutOrNull(300L) {
            coordinator.requestApproval(writeRequest(clock, id = "dup-1"), "Duplicate request")
        }
        assertEquals(ApprovalResult.DUPLICATE_CONFLICT, secondResult)
        assertTrue(coordinator.isPending("dup-1"))
        assertEquals(1, notifier.shown.size)

        // Approving the live request ID completes ONLY the first waiter cleanly.
        assertTrue(coordinator.approve("dup-1"))
        assertEquals(ApprovalResult.APPROVED, first.await())
    }

    @Test
    fun `simultaneous approve and decline produces exactly one atomic winner`() = runTest(UnconfinedTestDispatcher()) {
        val clock = VirtualClock(testScheduler)
        val coordinator = ApprovalCoordinator(notifier = FakeNotifier(), clock = clock)
        val waiter = async {
            coordinator.requestApproval(writeRequest(clock, id = "race-1"), "Race test")
        }
        while (!coordinator.isPending("race-1")) {
            delay(5L)
        }

        val gate = CountDownLatch(1)
        val approveWon = AtomicBoolean(false)
        val declineWon = AtomicBoolean(false)

        val t1 = Thread {
            gate.await()
            approveWon.set(coordinator.approve("race-1"))
        }
        val t2 = Thread {
            gate.await()
            declineWon.set(coordinator.deny("race-1"))
        }
        t1.start()
        t2.start()
        gate.countDown()
        t1.join()
        t2.join()

        val result = waiter.await()
        assertTrue("Strictly one thread must win", approveWon.get() xor declineWon.get())
        if (approveWon.get()) {
            assertEquals(ApprovalResult.APPROVED, result)
        } else {
            assertEquals(ApprovalResult.DENIED, result)
        }
    }

    @Test
    fun `late approval after timeout cancellation or terminal state is rejected and never calls GitHub`() = runTest(UnconfinedTestDispatcher()) {
        val clock = VirtualClock(testScheduler)
        val notifier = FakeNotifier()
        val coordinator = ApprovalCoordinator(
            notifier = notifier,
            clock = clock,
            relayWindowMillis = 40L,
            localWindowMillis = 40L,
        )
        val githubCalls = AtomicInteger(0)
        val service = wiredService(coordinator, githubCalls, clock)

        // 1. After timeout
        val timedOut = service.submit(writeRequest(clock, id = "late-timeout"))
        assertEquals(RequestState.REJECTED, timedOut.state)
        assertFalse(coordinator.approve("late-timeout"))

        // 2. After BridgeService cancel (simulating action arriving while service is cancelled)
        val coordinator2 = ApprovalCoordinator(notifier = notifier, clock = clock)
        val service2 = wiredService(coordinator2, githubCalls, clock)
        val job = async { service2.submit(writeRequest(clock, id = "late-cancel")) }
        while (!coordinator2.isPending("late-cancel")) {
            delay(5L)
        }
        assertEquals(BridgeService.CancelResult.Ok(RequestState.CANCELLED), service2.cancel("late-cancel"))
        assertFalse(coordinator2.approve("late-cancel"))
        assertEquals(RequestState.CANCELLED, job.await().state)
        assertEquals(0, githubCalls.get())
    }

    @Test
    fun `stale or mismatched notification token and unknown request actions fail closed`() = runTest(UnconfinedTestDispatcher()) {
        val clock = VirtualClock(testScheduler)
        val notifier = FakeNotifier()
        val coordinator = ApprovalCoordinator(notifier = notifier, clock = clock)
        val receiver = ApprovalNotificationReceiver(coordinator)

        val firstWaiter = async {
            coordinator.requestApproval(writeRequest(clock, id = "req-token"), "First")
        }
        while (!coordinator.isPending("req-token")) {
            delay(5L)
        }
        val staleToken = notifier.shown.first().approvalToken

        // Unknown / blank / invalid action checks
        assertFalse(receiver.onNotificationIntentAction(ApprovalNotificationReceiver.ACTION_APPROVE, "unknown-id", staleToken))
        assertFalse(receiver.onNotificationIntentAction("com.example.BOGUS_ACTION", "req-token", staleToken))
        assertFalse(receiver.onNotificationIntentAction(ApprovalNotificationReceiver.ACTION_APPROVE, "req-token", null))
        assertFalse(receiver.onNotificationIntentAction(ApprovalNotificationReceiver.ACTION_APPROVE, "req-token", "wrong-token"))
        assertTrue(coordinator.isPending("req-token"))

        // Decline first waiter and start a new waiter with the same requestId: stale token from #1 MUST NOT approve #2!
        assertTrue(receiver.onNotificationIntentAction(ApprovalNotificationReceiver.ACTION_DECLINE, "req-token", staleToken))
        assertEquals(ApprovalResult.DENIED, firstWaiter.await())

        val secondWaiter = async {
            coordinator.requestApproval(writeRequest(clock, id = "req-token"), "Second")
        }
        while (!coordinator.isPending("req-token")) {
            delay(5L)
        }
        val freshToken = notifier.shown.last().approvalToken

        assertFalse("Stale token from earlier request must not approve live waiter", receiver.onApprove("req-token", staleToken))
        assertTrue(coordinator.isPending("req-token"))
        assertTrue(receiver.onApprove("req-token", freshToken))
        assertEquals(ApprovalResult.APPROVED, secondWaiter.await())
    }

    @Test
    fun `notification permission unavailable or delivery failure keeps pending request available in UI`() = runTest(UnconfinedTestDispatcher()) {
        val clock = VirtualClock(testScheduler)
        val permissionDeniedNotifier = FakeNotifier { NotificationPostResult.PermissionUnavailable }
        val coordinator1 = ApprovalCoordinator(notifier = permissionDeniedNotifier, clock = clock)
        val viewModel1 = ApprovalsViewModel(coordinator1)

        val job1 = async {
            coordinator1.requestApproval(writeRequest(clock, id = "req-no-perm"), "Approve write")
        }
        while (!coordinator1.isPending("req-no-perm")) {
            delay(5L)
        }
        val snap1 = viewModel1.pendingApprovals.value.single()
        assertEquals(NotificationDeliveryState.PERMISSION_UNAVAILABLE, snap1.notificationState)
        assertTrue(viewModel1.approve("req-no-perm"))
        assertEquals(ApprovalResult.APPROVED, job1.await())

        val throwingNotifier = object : ApprovalNotifier {
            override fun showApprovalNotification(summary: ApprovalSummary): NotificationPostResult {
                throw SecurityException("Notifications blocked by OS")
            }
            override fun cancelNotification(requestId: String) = Unit
        }
        val coordinator2 = ApprovalCoordinator(notifier = throwingNotifier, clock = clock)
        val viewModel2 = ApprovalsViewModel(coordinator2)

        val job2 = async {
            coordinator2.requestApproval(writeRequest(clock, id = "req-notify-fail"), "Approve write")
        }
        while (!coordinator2.isPending("req-notify-fail")) {
            delay(5L)
        }
        val snap2 = viewModel2.pendingApprovals.value.single()
        assertEquals(NotificationDeliveryState.FAILED, snap2.notificationState)
        assertTrue(viewModel2.decline("req-notify-fail"))
        assertEquals(ApprovalResult.DENIED, job2.await())
        assertTrue(viewModel2.pendingApprovals.value.isEmpty())
    }

    @Test
    fun `relay and local window defaults match RTB-D17 and RTB-D21`() {
        assertEquals(300_000L, ApprovalDeadlines.RELAY_APPROVAL_WINDOW_MILLIS)
        assertEquals(600_000L, ApprovalDeadlines.LOCAL_APPROVAL_WINDOW_MILLIS)
    }

    @Test
    fun `write approval computes real line diff against branch baseline and sanitizes repo content`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = VirtualClock(testScheduler)
            val notifier = FakeNotifier()
            val coordinator = ApprovalCoordinator(
                notifier = notifier,
                clock = clock,
                baselineReader = BranchFileBaselineReader { _, _, _ ->
                    BranchFileBaseline.Found(
                        content = "line1\nold\u202Eline\nline3",
                        sha = "abc123def",
                    )
                },
            )
            val viewModel = ApprovalsViewModel(coordinator)

            val job = async {
                coordinator.requestApproval(
                    writeRequest(
                        clock = clock,
                        id = "req-diff-1",
                        secretContent = "line1\nnew line\nline3\nline4",
                    ),
                    reason = "Confirm update",
                )
            }
            while (!coordinator.isPending("req-diff-1")) {
                delay(5L)
            }

            val preview = viewModel.pendingApprovals.value.single().changePreview
            assertNotNull(preview)
            assertEquals(2, preview!!.addedLines)
            assertEquals(1, preview.removedLines)
            val body = preview.inlineUntrustedContent!!
            assertTrue(body.contains("--- a/docs/hello.md"))
            assertTrue(body.contains("+++ b/docs/hello.md"))
            assertTrue(body.contains("- old\\u202eline"))
            assertTrue(body.contains("+ new line"))
            assertTrue(body.contains("+ line4"))
            assertFalse(body.contains('\u202E'))

            assertTrue(coordinator.approve("req-diff-1"))
            assertEquals(ApprovalResult.APPROVED, job.await())
        }

    @Test
    fun `baseline lookup failure degrades preview without blocking approval while cancellation propagates`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = VirtualClock(testScheduler)
            val failingCoordinator = ApprovalCoordinator(
                notifier = FakeNotifier(),
                clock = clock,
                baselineReader = BranchFileBaselineReader { _, _, _ ->
                    throw IllegalStateException("GitHub offline")
                },
            )
            val failingVm = ApprovalsViewModel(failingCoordinator)
            val approveJob = async {
                failingCoordinator.requestApproval(
                    writeRequest(clock, id = "req-baseline-err", secretContent = "a\nb"),
                    "Confirm",
                )
            }
            while (!failingCoordinator.isPending("req-baseline-err")) {
                delay(5L)
            }
            val degradedPreview = failingVm.pendingApprovals.value.single().changePreview!!
            assertTrue(degradedPreview.overwriteNote.contains("Line diff unavailable", ignoreCase = true))
            assertTrue(degradedPreview.overwriteNote.contains("GitHub offline"))
            assertTrue(failingCoordinator.approve("req-baseline-err"))
            assertEquals(ApprovalResult.APPROVED, approveJob.await())

            val cancellingCoordinator = ApprovalCoordinator(
                notifier = FakeNotifier(),
                clock = clock,
                baselineReader = BranchFileBaselineReader { _, _, _ ->
                    delay(10_000L)
                    BranchFileBaseline.Missing
                },
            )
            val cancelled = AtomicBoolean(false)
            val cancelledJob = launch {
                try {
                    cancellingCoordinator.requestApproval(writeRequest(clock, id = "req-baseline-cancel"), "Confirm")
                } catch (_: CancellationException) {
                    cancelled.set(true)
                }
            }
            delay(5L)
            cancelledJob.cancel()
            cancelledJob.join()
            assertTrue(cancelled.get())
            assertFalse(cancellingCoordinator.isPending("req-baseline-cancel"))
        }
}

/** A guard that narrows nothing, so these tests exercise approval and not the session grant. */
private val openGuard = object : RequestGuard {
    override val owner: String = "test"
    override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision = GuardDecision.Permit()
    override fun admit(request: RequestEnvelope): GuardDecision = GuardDecision.Permit()
    override fun filter(result: ToolResult): ToolResult = result
}

private suspend fun BridgeService.submit(request: RequestEnvelope) = submit(request, openGuard)
