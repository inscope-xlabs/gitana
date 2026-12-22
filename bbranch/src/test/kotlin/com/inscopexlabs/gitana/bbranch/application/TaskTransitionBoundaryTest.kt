package com.inscopexlabs.gitana.bbranch.application

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.AttemptTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.BranchTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.OperationTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionError
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.ledger.RoomAuditLedger
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Integration tests for [RoomTaskTransitionBoundary] (P3.1, LIF-1..6, ATT-1..5, STA-1..4, Q14 A).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskTransitionBoundaryTest {

    private lateinit var context: Context
    private lateinit var db: BuildBranchDatabase
    private lateinit var boundary: RoomTaskTransitionBoundary
    private lateinit var ledger: RoomAuditLedger
    private var now = 1_000L
    private var activeToken = "ghp_live_session_token_9876543210ABCDEFGH"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = BuildBranchDatabase.buildInMemory(context)
        boundary = RoomTaskTransitionBoundary(
            database = db,
            clock = { now++ },
            extraSecretsProvider = { listOf(activeToken) },
        )
        ledger = RoomAuditLedger(db.auditLedgerDao(), db.taskEventDao(), clock = { now++ })
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun <T> expectApplied(result: TransitionResult<T>): T {
        assertTrue("Expected Applied but got $result", result is TransitionResult.Applied)
        return (result as TransitionResult.Applied).value
    }

    private fun expectRejected(result: TransitionResult<*>): TransitionError {
        assertTrue("Expected Rejected but got $result", result is TransitionResult.Rejected)
        return (result as TransitionResult.Rejected).error
    }

    @Test
    fun fullSingleBranchLifecycle_writesAtomicStateEventAndIntactLedgerChain() = runBlocking {
        val created = expectApplied(
            boundary.createTask(
                CreateTaskCommand(
                    taskId = "t-single",
                    profile = TaskProfile.SINGLE_BRANCH,
                    title = "Build report",
                    repositorySlug = "acme/repo",
                    baseSha = "0".repeat(40),
                    creatorSubject = "github:1:alice",
                ),
            ),
        )
        assertEquals(TaskPhase.DRAFT, created.value.phase)
        assertEquals(1L, created.recordVersion)

        // Cannot archive while non-terminal (LIF-2)
        assertTrue(
            expectRejected(
                boundary.setArchived(SetTaskArchivedCommand("t-single", created.recordVersion, true)),
            ) is TransitionError.PreconditionFailed,
        )

        val frozen = expectApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = "t-single",
                    expectedPhase = TaskPhase.DRAFT,
                    expectedRecordVersion = created.recordVersion,
                    targetPhase = TaskPhase.FROZEN,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        contractValidated = true,
                        contractRevision = 1,
                        contractDigest = "1".repeat(64),
                        operatorSubject = "github:1:alice",
                    ),
                ),
            ),
        )
        val active = expectApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = "t-single",
                    expectedPhase = TaskPhase.FROZEN,
                    expectedRecordVersion = frozen.recordVersion,
                    targetPhase = TaskPhase.ACTIVE,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(
                        workspaceVerified = true,
                        provisioningOperationIds = listOf("op-1"),
                        branchHeadSha = "a".repeat(40),
                    ),
                ),
            ),
        )
        val attempt = expectApplied(
            boundary.issueAttempt(
                IssueAttemptCommand(
                    taskId = "t-single",
                    expectedRecordVersion = active.recordVersion,
                    attemptId = "att-1",
                    contractRevision = 1,
                    contractDigest = "1".repeat(64),
                    issueBaseSha = "a".repeat(40),
                    assuranceLevel = "W3",
                    handoffEvidenceId = "handoff-1",
                ),
            ),
        )
        // ATT-4: resubmission leaves attempt state unchanged
        val resub = expectApplied(
            boundary.recordResubmission(
                RecordResubmissionCommand(
                    taskId = "t-single",
                    expectedRecordVersion = attempt.recordVersion,
                    attemptId = "att-1",
                    submissionId = "sub-1",
                ),
            ),
        )
        assertEquals(AttemptState.ISSUED, resub.value.state)

        val collecting = expectApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = "t-single",
                    expectedPhase = TaskPhase.ACTIVE,
                    expectedRecordVersion = resub.recordVersion,
                    targetPhase = TaskPhase.COLLECTING,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(submissionId = "sub-1"),
                ),
            ),
        )
        // T-1: DELIVERING is recorded even for single_branch / outputs_only
        val delivering = expectApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = "t-single",
                    expectedPhase = TaskPhase.COLLECTING,
                    expectedRecordVersion = collecting.recordVersion,
                    targetPhase = TaskPhase.DELIVERING,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        acceptedWorkExists = true,
                        dependenciesSatisfied = true,
                        deliveryAuthorizationId = "auth-1",
                    ),
                ),
            ),
        )
        val complete = expectApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = "t-single",
                    expectedPhase = TaskPhase.DELIVERING,
                    expectedRecordVersion = delivering.recordVersion,
                    targetPhase = TaskPhase.COMPLETE,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(
                        deliveryConfirmed = true,
                        deliveryRecordId = "del-1",
                    ),
                ),
            ),
        )
        assertEquals(TaskPhase.COMPLETE, complete.value.phase)

        // Terminal task cannot transition again (LIF-1)
        assertTrue(
            expectRejected(
                boundary.transitionPhase(
                    TransitionPhaseCommand(
                        taskId = "t-single",
                        expectedPhase = TaskPhase.COMPLETE,
                        expectedRecordVersion = complete.recordVersion,
                        targetPhase = TaskPhase.ACTIVE,
                        actor = TransitionActor.OPERATOR,
                    ),
                ),
            ) is TransitionError.TerminalStateImmutable,
        )

        // Terminal task may be archived (LIF-2)
        val archived = expectApplied(
            boundary.setArchived(SetTaskArchivedCommand("t-single", complete.recordVersion, true, reason = "done")),
        )
        assertTrue(archived.value.archived)

        val check = ledger.verify("t-single")
        assertTrue("Expected intact hash chain, got $check", check.intact)
        assertEquals(9, check.checked)
        assertEquals(9, db.taskEventDao().listByTask("t-single").size)
    }

    @Test
    fun versionConflictAndRejectedTransitionWriteNothing() = runBlocking {
        val created = expectApplied(
            boundary.createTask(
                CreateTaskCommand(
                    taskId = "t-ver",
                    profile = TaskProfile.SINGLE_BRANCH,
                    title = "Version test",
                    repositorySlug = "acme/repo",
                    baseSha = "0".repeat(40),
                    creatorSubject = "github:1:alice",
                ),
            ),
        )
        val eventCountBefore = db.taskEventDao().listByTask("t-ver").size
        val ledgerCountBefore = db.auditLedgerDao().listBySubject("t-ver").size

        // Wrong record version
        val conflict = expectRejected(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = "t-ver",
                    expectedPhase = TaskPhase.DRAFT,
                    expectedRecordVersion = 99L,
                    targetPhase = TaskPhase.FROZEN,
                    actor = TransitionActor.OPERATOR,
                ),
            ),
        )
        assertTrue(conflict is TransitionError.VersionConflict)

        // Illegal jump DRAFT -> COMPLETE
        val illegal = expectRejected(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = "t-ver",
                    expectedPhase = TaskPhase.DRAFT,
                    expectedRecordVersion = created.recordVersion,
                    targetPhase = TaskPhase.COMPLETE,
                    actor = TransitionActor.SYSTEM,
                ),
            ),
        )
        assertTrue(illegal is TransitionError.IllegalTransition)

        assertEquals(TaskPhase.DRAFT.wireName, db.taskDao().getById("t-ver")!!.phase)
        assertEquals(1L, db.taskDao().getById("t-ver")!!.recordVersion)
        assertEquals(eventCountBefore, db.taskEventDao().listByTask("t-ver").size)
        assertEquals(ledgerCountBefore, db.auditLedgerDao().listBySubject("t-ver").size)
    }

    @Test
    fun ledgerFailureRollsBackStateAndEventAtomically() = runBlocking {
        val created = expectApplied(
            boundary.createTask(
                CreateTaskCommand(
                    taskId = "t-rollback",
                    profile = TaskProfile.SINGLE_BRANCH,
                    title = "Rollback test",
                    repositorySlug = "acme/repo",
                    baseSha = "0".repeat(40),
                    creatorSubject = "github:1:alice",
                ),
            ),
        )
        // Force audit_ledger insertion to fail on the next write.
        db.openHelper.writableDatabase.execSQL(
            """
            CREATE TRIGGER fail_ledger_insert BEFORE INSERT ON audit_ledger
            BEGIN SELECT RAISE(ABORT, 'simulated ledger failure'); END
            """.trimIndent(),
        )

        assertThrows(SQLiteException::class.java) {
            runBlocking {
                boundary.transitionPhase(
                    TransitionPhaseCommand(
                        taskId = "t-rollback",
                        expectedPhase = TaskPhase.DRAFT,
                        expectedRecordVersion = created.recordVersion,
                        targetPhase = TaskPhase.FROZEN,
                        actor = TransitionActor.OPERATOR,
                        context = PhaseTransitionEvidence(
                            contractValidated = true,
                            contractRevision = 1,
                            contractDigest = "2".repeat(64),
                            operatorSubject = "github:1:alice",
                        ),
                    ),
                )
            }
        }

        // State and task_events must both remain at version 1 / DRAFT.
        val task = db.taskDao().getById("t-rollback")!!
        assertEquals(TaskPhase.DRAFT.wireName, task.phase)
        assertEquals(1L, task.recordVersion)
        assertEquals(1, db.taskEventDao().listByTask("t-rollback").size)
        assertEquals(1, db.auditLedgerDao().listBySubject("t-rollback").size)
    }

    @Test
    fun redactsTokensInLedgerEventsAndOperationDetails() = runBlocking {
        val secretPat = "github_pat_11XYZ_0123456789abcdefghijklmnopqrstuvwxyz"
        val created = expectApplied(
            boundary.createTask(
                CreateTaskCommand(
                    taskId = "t-secret",
                    profile = TaskProfile.SINGLE_BRANCH,
                    title = "Secret redaction",
                    repositorySlug = "acme/repo",
                    baseSha = "0".repeat(40),
                    creatorSubject = "github:1:alice",
                ),
            ),
        )
        val afterAttention = expectApplied(
            boundary.recordAttention(
                RecordAttentionCommand(
                    taskId = "t-secret",
                    expectedRecordVersion = created.recordVersion,
                    code = "HTTP_401",
                    message = "Authorization: Bearer $activeToken failed with $secretPat",
                ),
            ),
        )
        // LIF-4: attention does not change phase
        assertEquals(TaskPhase.DRAFT, afterAttention.value.phase)

        expectApplied(
            boundary.recordOperation(
                RecordOperationCommand(
                    taskId = "t-secret",
                    expectedRecordVersion = afterAttention.recordVersion,
                    operationId = "op-secret",
                    operationType = "create_branch",
                    initialState = OperationState.STARTED,
                    intentRecorded = true,
                    detail = "error=https://x-access-token:$activeToken@github.com/acme/repo",
                ),
            ),
        )

        val allLedger = db.auditLedgerDao().listBySubject("t-secret").joinToString(" ") { "${it.summary} ${it.detail}" }
        val allEvents = db.taskEventDao().listByTask("t-secret").joinToString(" ") { it.payloadJson }
        val opDetail = db.taskOperationDao().getByOperationId("op-secret")!!.detail.orEmpty()

        listOf(allLedger, allEvents, opDetail).forEach { dump ->
            assertFalse("Leaked activeToken in: $dump", dump.contains(activeToken))
            assertFalse("Leaked secretPat in: $dump", dump.contains(secretPat))
        }
        assertTrue(allLedger.contains("<redacted>"))
        assertTrue(ledger.verify("t-secret").intact)
    }

    @Test
    fun dossierFlow_operationsDeliveriesBranchesAndAbortGuard() = runBlocking {
        val created = expectApplied(
            boundary.createTask(
                CreateTaskCommand(
                    taskId = "t-dossier",
                    profile = TaskProfile.DOSSIER,
                    title = "Dossier task",
                    repositorySlug = "acme/repo",
                    baseSha = "0".repeat(40),
                    creatorSubject = "github:1:alice",
                ),
            ),
        )
        val frozen = expectApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = "t-dossier",
                    expectedPhase = TaskPhase.DRAFT,
                    expectedRecordVersion = created.recordVersion,
                    targetPhase = TaskPhase.FROZEN,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        contractValidated = true,
                        contractRevision = 1,
                        contractDigest = "3".repeat(64),
                        dossierGateF1Passed = true,
                        operatorMatchesCreator = true,
                        operatorSubject = "github:1:alice",
                    ),
                ),
            ),
        )
        val active = expectApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = "t-dossier",
                    expectedPhase = TaskPhase.FROZEN,
                    expectedRecordVersion = frozen.recordVersion,
                    targetPhase = TaskPhase.ACTIVE,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(
                        workspaceVerified = true,
                        provisioningOperationIds = listOf("op-b1"),
                        branchHeadSha = "a".repeat(40),
                    ),
                ),
            ),
        )
        val branch = expectApplied(
            boundary.transitionBranch(
                TransitionBranchCommand(
                    taskId = "t-dossier",
                    expectedRecordVersion = active.recordVersion,
                    role = "task",
                    repositorySlug = "acme/repo",
                    fullName = "bbranch/t-dossier",
                    baseSha = "a".repeat(40),
                    expectedState = BranchState.ABSENT,
                    targetState = BranchState.PRESENT,
                    actor = TransitionActor.SYSTEM,
                    evidence = BranchTransitionContext(
                        readBackVerified = true,
                        adoptionVerifiedRcv2 = true,
                        observedHead = "a".repeat(40),
                    ),
                ),
            ),
        )
        assertEquals(BranchState.PRESENT, branch.value.state)

        val attempt = expectApplied(
            boundary.issueAttempt(
                IssueAttemptCommand(
                    taskId = "t-dossier",
                    expectedRecordVersion = branch.recordVersion,
                    attemptId = "att-1",
                    contractRevision = 1,
                    contractDigest = "3".repeat(64),
                    issueBaseSha = "a".repeat(40),
                    handoffEvidenceId = "handoff-1",
                ),
            ),
        )
        val submitted = expectApplied(
            boundary.transitionAttempt(
                TransitionAttemptCommand(
                    taskId = "t-dossier",
                    expectedRecordVersion = attempt.recordVersion,
                    attemptId = "att-1",
                    expectedState = AttemptState.ISSUED,
                    targetState = AttemptState.SUBMITTED,
                    actor = TransitionActor.SYSTEM,
                    evidence = AttemptTransitionContext(profile = TaskProfile.DOSSIER, submissionId = "sub-1"),
                ),
            ),
        )
        val validated = expectApplied(
            boundary.transitionAttempt(
                TransitionAttemptCommand(
                    taskId = "t-dossier",
                    expectedRecordVersion = submitted.recordVersion,
                    attemptId = "att-1",
                    expectedState = AttemptState.SUBMITTED,
                    targetState = AttemptState.VALIDATED,
                    actor = TransitionActor.SYSTEM,
                    evidence = AttemptTransitionContext(profile = TaskProfile.DOSSIER, appValidationId = "val-1"),
                ),
            ),
        )
        val signedOff = expectApplied(
            boundary.transitionAttempt(
                TransitionAttemptCommand(
                    taskId = "t-dossier",
                    expectedRecordVersion = validated.recordVersion,
                    attemptId = "att-1",
                    expectedState = AttemptState.VALIDATED,
                    targetState = AttemptState.SIGNED_OFF,
                    actor = TransitionActor.OPERATOR,
                    evidence = AttemptTransitionContext(
                        profile = TaskProfile.DOSSIER,
                        operatorSubject = "github:1:alice",
                        boundCommitSha = "b".repeat(40),
                    ),
                ),
            ),
        )
        val queued = expectApplied(
            boundary.transitionAttempt(
                TransitionAttemptCommand(
                    taskId = "t-dossier",
                    expectedRecordVersion = signedOff.recordVersion,
                    attemptId = "att-1",
                    expectedState = AttemptState.SIGNED_OFF,
                    targetState = AttemptState.QUEUED,
                    actor = TransitionActor.SYSTEM,
                    evidence = AttemptTransitionContext(profile = TaskProfile.DOSSIER),
                ),
            ),
        )
        val transferred = expectApplied(
            boundary.transitionAttempt(
                TransitionAttemptCommand(
                    taskId = "t-dossier",
                    expectedRecordVersion = queued.recordVersion,
                    attemptId = "att-1",
                    expectedState = AttemptState.QUEUED,
                    targetState = AttemptState.TRANSFERRED,
                    actor = TransitionActor.SYSTEM,
                    evidence = AttemptTransitionContext(profile = TaskProfile.DOSSIER, gateTPassed = true),
                ),
            ),
        )
        assertEquals(AttemptState.TRANSFERRED, transferred.value.state)

        val collecting = expectApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = "t-dossier",
                    expectedPhase = TaskPhase.ACTIVE,
                    expectedRecordVersion = transferred.recordVersion,
                    targetPhase = TaskPhase.COLLECTING,
                    actor = TransitionActor.SYSTEM,
                    context = PhaseTransitionEvidence(submissionId = "sub-1"),
                ),
            ),
        )
        val delivering = expectApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = "t-dossier",
                    expectedPhase = TaskPhase.COLLECTING,
                    expectedRecordVersion = collecting.recordVersion,
                    targetPhase = TaskPhase.DELIVERING,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(
                        acceptedWorkExists = true,
                        dependenciesSatisfied = true,
                        deliveryAuthorizationId = "auth-1",
                    ),
                ),
            ),
        )
        val delivery = expectApplied(
            boundary.createDelivery(
                CreateDeliveryCommand(
                    taskId = "t-dossier",
                    expectedRecordVersion = delivering.recordVersion,
                    deliveryId = "del-1",
                    mode = "pull_request",
                    target = "main",
                    deliveryBaseSha = "0".repeat(40),
                ),
            ),
        )
        val authDelivery = expectApplied(
            boundary.transitionDelivery(
                TransitionDeliveryCommand(
                    taskId = "t-dossier",
                    expectedRecordVersion = delivery.recordVersion,
                    deliveryId = "del-1",
                    expectedState = DeliveryLifecycleState.NOT_STARTED,
                    targetState = DeliveryLifecycleState.AUTHORIZED,
                    actor = TransitionActor.OPERATOR,
                    evidence = DeliveryTransitionContext(acceptedWorkExists = true, dependenciesSatisfied = true),
                ),
            ),
        )
        val paused = expectApplied(
            boundary.transitionDelivery(
                TransitionDeliveryCommand(
                    taskId = "t-dossier",
                    expectedRecordVersion = authDelivery.recordVersion,
                    deliveryId = "del-1",
                    expectedState = DeliveryLifecycleState.AUTHORIZED,
                    targetState = DeliveryLifecycleState.PAUSED_STALE_BASE,
                    actor = TransitionActor.SYSTEM,
                    evidence = DeliveryTransitionContext(targetBranchMoved = true),
                ),
            ),
        )
        assertEquals(DeliveryLifecycleState.PAUSED_STALE_BASE, paused.value.state)

        // Start a delivery operation; ABORTING while STARTED must be refused.
        val opStarted = expectApplied(
            boundary.recordOperation(
                RecordOperationCommand(
                    taskId = "t-dossier",
                    expectedRecordVersion = paused.recordVersion,
                    operationId = "op-del-1",
                    operationType = "commit",
                    initialState = OperationState.STARTED,
                    intentRecorded = true,
                ),
            ),
        )
        assertTrue(
            expectRejected(
                boundary.transitionPhase(
                    TransitionPhaseCommand(
                        taskId = "t-dossier",
                        expectedPhase = TaskPhase.DELIVERING,
                        expectedRecordVersion = opStarted.recordVersion,
                        targetPhase = TaskPhase.ABORTED,
                        actor = TransitionActor.OPERATOR,
                        context = PhaseTransitionEvidence(reason = "cancel"),
                    ),
                ),
            ) is TransitionError.OperationInProgress,
        )

        val opUnknown = expectApplied(
            boundary.transitionOperation(
                TransitionOperationCommand(
                    taskId = "t-dossier",
                    expectedRecordVersion = opStarted.recordVersion,
                    operationId = "op-del-1",
                    expectedState = OperationState.STARTED,
                    targetState = OperationState.OUTCOME_UNKNOWN,
                    actor = TransitionActor.SYSTEM,
                    evidence = OperationTransitionContext(restartOrUnconfirmable = true),
                    disposition = OperationDisposition.RESTART,
                ),
            ),
        )
        // Still blocked while OUTCOME_UNKNOWN
        assertTrue(
            expectRejected(
                boundary.transitionPhase(
                    TransitionPhaseCommand(
                        taskId = "t-dossier",
                        expectedPhase = TaskPhase.DELIVERING,
                        expectedRecordVersion = opUnknown.recordVersion,
                        targetPhase = TaskPhase.ABORTED,
                        actor = TransitionActor.OPERATOR,
                        context = PhaseTransitionEvidence(reason = "cancel"),
                    ),
                ),
            ) is TransitionError.OperationInProgress,
        )

        val opAbandoned = expectApplied(
            boundary.transitionOperation(
                TransitionOperationCommand(
                    taskId = "t-dossier",
                    expectedRecordVersion = opUnknown.recordVersion,
                    operationId = "op-del-1",
                    expectedState = OperationState.OUTCOME_UNKNOWN,
                    targetState = OperationState.ABANDONED,
                    actor = TransitionActor.OPERATOR,
                    evidence = OperationTransitionContext(operatorResolved = true, reason = "verified absent"),
                    disposition = OperationDisposition.OPERATOR_RESOLVED,
                ),
            ),
        )
        val aborted = expectApplied(
            boundary.transitionPhase(
                TransitionPhaseCommand(
                    taskId = "t-dossier",
                    expectedPhase = TaskPhase.DELIVERING,
                    expectedRecordVersion = opAbandoned.recordVersion,
                    targetPhase = TaskPhase.ABORTED,
                    actor = TransitionActor.OPERATOR,
                    context = PhaseTransitionEvidence(reason = "operator cancelled"),
                ),
            ),
        )
        assertEquals(TaskPhase.ABORTED, aborted.value.phase)
        assertTrue(ledger.verify("t-dossier").intact)
    }

    @Test
    fun persistsAcrossDatabaseReopen() = runBlocking {
        val dbName = "p31-boundary-reopen.db"
        context.deleteDatabase(dbName)
        val disk1 = Room.databaseBuilder(context, BuildBranchDatabase::class.java, dbName)
            .addMigrations(BuildBranchDatabase.MIGRATION_1_2, BuildBranchDatabase.MIGRATION_2_3)
            .addCallback(BuildBranchDatabase.LEDGER_TRIGGERS_CALLBACK)
            .allowMainThreadQueries()
            .build()
        try {
            val b1 = RoomTaskTransitionBoundary(disk1, clock = { now++ })
            val created = expectApplied(
                b1.createTask(
                    CreateTaskCommand(
                        taskId = "t-reopen",
                        profile = TaskProfile.SINGLE_BRANCH,
                        title = "Survives reopen",
                        repositorySlug = "acme/repo",
                        baseSha = "0".repeat(40),
                        creatorSubject = "github:1:alice",
                    ),
                ),
            )
            expectApplied(
                b1.transitionPhase(
                    TransitionPhaseCommand(
                        taskId = "t-reopen",
                        expectedPhase = TaskPhase.DRAFT,
                        expectedRecordVersion = created.recordVersion,
                        targetPhase = TaskPhase.FROZEN,
                        actor = TransitionActor.OPERATOR,
                        context = PhaseTransitionEvidence(
                            contractValidated = true,
                            contractRevision = 1,
                            contractDigest = "4".repeat(64),
                            operatorSubject = "github:1:alice",
                        ),
                    ),
                ),
            )
        } finally {
            disk1.close()
        }

        val disk2 = Room.databaseBuilder(context, BuildBranchDatabase::class.java, dbName)
            .addMigrations(BuildBranchDatabase.MIGRATION_1_2, BuildBranchDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()
        try {
            val task = disk2.taskDao().getById("t-reopen")!!
            assertEquals("FROZEN", task.phase)
            assertEquals(2L, task.recordVersion)
            assertTrue(RoomAuditLedger(disk2.auditLedgerDao(), disk2.taskEventDao()).verify("t-reopen").intact)
        } finally {
            disk2.close()
            context.deleteDatabase(dbName)
        }
    }
}
