package com.inscopexlabs.gitana.bbranch.application.recovery

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.inscopexlabs.gitana.bbranch.application.CreateTaskCommand
import com.inscopexlabs.gitana.bbranch.application.RecordOperationCommand
import com.inscopexlabs.gitana.bbranch.application.RoomTaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TransitionBranchCommand
import com.inscopexlabs.gitana.bbranch.application.TransitionOutcome
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.BranchTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubProviderException
import com.inscopexlabs.gitana.bbranch.github.PersistentGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.RepositoryAccess
import com.inscopexlabs.gitana.bbranch.github.SecureTokenStore
import com.inscopexlabs.gitana.bbranch.github.TokenDeleteResult
import com.inscopexlabs.gitana.bbranch.github.TokenReadResult
import com.inscopexlabs.gitana.bbranch.github.TokenUnreadableReason
import com.inscopexlabs.gitana.bbranch.github.TokenWriteResult
import com.inscopexlabs.gitana.bbranch.ledger.RoomAuditLedger
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * End-to-end Room-backed restart tests for [CredentialAwareRecoveryCoordinator] paired with
 * [PersistentGitHubTokenSource] and [RoomAuditLedger] (P4.2, CRD-1..3, PIR-010, ADD-004).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CredentialAwareRecoveryRoomTest {

    private lateinit var context: Context
    private val dbName = "credential-aware-recovery-room-test.db"
    private val dbExecutors = mutableMapOf<BuildBranchDatabase, Pair<ExecutorService, ExecutorService>>()
    private val repoA = RepositoryRef("acme", "alpha")
    private val repoB = RepositoryRef("acme", "beta")
    private val baseSha = "a".repeat(40)
    private val secretToken = "ghp_room_test_secret_98765"
    private var clockMillis = 1_700_000_000_000L

    private class FakeSecureTokenStore(var readResult: TokenReadResult = TokenReadResult.Absent) : SecureTokenStore {
        override suspend fun read(): TokenReadResult = readResult
        override suspend fun write(token: String): TokenWriteResult {
            readResult = TokenReadResult.Present(token)
            return TokenWriteResult.Saved
        }
        override suspend fun delete(): TokenDeleteResult {
            readResult = TokenReadResult.Absent
            return TokenDeleteResult.Deleted
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
        clockMillis = 1_700_000_000_000L
    }

    @After
    fun tearDown() {
        dbExecutors.keys.toList().forEach { closeDb(it) }
        context.deleteDatabase(dbName)
    }

    private fun openDb(): BuildBranchDatabase {
        val tx = Executors.newSingleThreadExecutor()
        val query = Executors.newSingleThreadExecutor()
        return Room.databaseBuilder(context, BuildBranchDatabase::class.java, dbName)
            .addMigrations(BuildBranchDatabase.MIGRATION_1_2, BuildBranchDatabase.MIGRATION_2_3)
            .setTransactionExecutor(tx)
            .setQueryExecutor(query)
            .allowMainThreadQueries()
            .build()
            .also { dbExecutors[it] = tx to query }
    }

    private fun closeDb(db: BuildBranchDatabase) {
        val pair = dbExecutors.remove(db)
        if (pair != null) {
            pair.first.shutdown()
            pair.second.shutdown()
            pair.first.awaitTermination(5, TimeUnit.SECONDS)
            pair.second.awaitTermination(5, TimeUnit.SECONDS)
        }
        db.close()
    }

    private fun appliedVersion(result: TransitionResult<TransitionOutcome<*>>): Long = when (result) {
        is TransitionResult.Applied -> result.value.recordVersion
        is TransitionResult.Rejected -> throw AssertionError("Expected Applied but got Rejected: ${result.error}")
    }

    private fun buildBoundary(db: BuildBranchDatabase, tokenSource: PersistentGitHubTokenSource) =
        RoomTaskTransitionBoundary(
            database = db,
            clock = { clockMillis++ },
            extraSecretsProvider = { listOfNotNull(tokenSource.currentToken()) },
        )

    private fun buildLedger(db: BuildBranchDatabase) =
        RoomAuditLedger(db.auditLedgerDao(), db.taskEventDao(), clock = { clockMillis++ }, database = db)

    private fun buildCoordinator(
        boundary: RoomTaskTransitionBoundary,
        gitHub: BBranchGitHubPort,
        tokenSource: PersistentGitHubTokenSource,
    ) = CredentialAwareRecoveryCoordinator(
        boundary = boundary,
        gitHub = gitHub,
        tokenSource = tokenSource,
        credentialPersistence = tokenSource,
        recoveryCoordinator = TaskRecoveryCoordinator(boundary, OperationReconciler(gitHub)),
    )

    @Test
    fun `restart without token parks in Room suppresses duplicate notice then resumes on saved token via snapshot resolver`() =
        runBlocking {
            val fakeGitHub = FakeGitHubPort(isolateRepositories = true).apply {
                seedBranch(repoA, "bbranch/task-room", baseSha)
            }
            val store = FakeSecureTokenStore(TokenReadResult.Absent)

            // Session 1: create task with branch metadata + PLANNED + STARTED ops, then simulate death.
            val db1 = openDb()
            val ts1 = PersistentGitHubTokenSource(store)
            val b1 = buildBoundary(db1, ts1)
            var v = appliedVersion(
                b1.createTask(CreateTaskCommand("task-room", TaskProfile.SINGLE_BRANCH, "Room", repoA.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
            )
            v = appliedVersion(
                b1.transitionBranch(
                    TransitionBranchCommand(
                        taskId = "task-room",
                        expectedRecordVersion = v,
                        role = "task",
                        repositorySlug = repoA.fullName,
                        fullName = "bbranch/task-room",
                        baseSha = baseSha,
                        expectedState = BranchState.ABSENT,
                        targetState = BranchState.UNKNOWN,
                        actor = TransitionActor.SYSTEM,
                        evidence = BranchTransitionContext(reason = "create_branch pending"),
                    ),
                ),
            )
            v = appliedVersion(
                b1.recordOperation(RecordOperationCommand("task-room", v, "op-plan", "write_file", OperationState.PLANNED, intentRecorded = false)),
            )
            appliedVersion(
                b1.recordOperation(RecordOperationCommand("task-room", v, "op-branch", "create_branch", OperationState.STARTED, intentRecorded = true)),
            )
            closeDb(db1)

            // Session 2: restart with no saved token -> parked with AWAITING_CREDENTIAL, deduplicated across repeated calls.
            val db2 = openDb()
            val ts2 = PersistentGitHubTokenSource(store)
            val b2 = buildBoundary(db2, ts2)
            val coord = buildCoordinator(b2, fakeGitHub, ts2)

            val parked1 = coord.resumePendingWork()
            val parked2 = coord.resumePendingWork()
            assertEquals(CredentialRecoveryState.NO_TOKEN, parked1.credentialState)
            assertEquals(CredentialRecoveryState.NO_TOKEN, parked2.credentialState)
            assertEquals(parked2, coord.resumeState.value)

            val awaitingEvents = db2.taskEventDao().listByTask("task-room")
                .filter { it.payloadJson.contains(CredentialAwareRecoveryCoordinator.ATTENTION_AWAITING_CREDENTIAL) }
            assertEquals("Duplicate consecutive attention notice should be suppressed", 1, awaitingEvents.size)

            val snapParked = b2.getSnapshot("task-room")!!
            assertEquals(OperationState.PLANNED, snapParked.operations.single { it.operationId == "op-plan" }.state)
            assertEquals(OperationState.OUTCOME_UNKNOWN, snapParked.operations.single { it.operationId == "op-branch" }.state)
            assertEquals(OperationDisposition.RESTART, snapParked.operations.single { it.operationId == "op-branch" }.disposition)

            // Operator saves valid token -> default snapshot target resolver adopts matching branch.
            ts2.setToken(secretToken)
            assertEquals(TokenWriteResult.Saved, ts2.saveCurrent())
            val resumed = coord.resumePendingWork()
            assertEquals(CredentialRecoveryState.READY, resumed.credentialState)
            assertEquals(listOf("task-room"), resumed.resumedTaskIds)
            assertEquals(resumed, coord.resumeState.value)

            val snapAfter = b2.getSnapshot("task-room")!!
            assertEquals(OperationState.SUCCEEDED, snapAfter.operations.single { it.operationId == "op-branch" }.state)
            assertEquals(OperationDisposition.ADOPTED, snapAfter.operations.single { it.operationId == "op-branch" }.disposition)
            assertEquals(BranchState.PRESENT, snapAfter.branch?.state)
            assertEquals(OperationState.PLANNED, snapAfter.operations.single { it.operationId == "op-plan" }.state)
            assertNull(buildLedger(db2).verify("task-room").brokenAtSequence)
        }

    @Test
    fun `unreadable store and http 401 persist attention without leaking token and keep chain intact`() = runBlocking {
        val db = openDb()
        val unreadableStore = FakeSecureTokenStore(
            TokenReadResult.Unreadable(TokenUnreadableReason.KEY_INVALIDATED, "Key invalidated"),
        )
        val tsUnreadable = PersistentGitHubTokenSource(unreadableStore)
        val bUnreadable = buildBoundary(db, tsUnreadable)
        val v = appliedVersion(
            bUnreadable.createTask(CreateTaskCommand("task-sec", TaskProfile.SINGLE_BRANCH, "Sec", repoA.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        appliedVersion(
            bUnreadable.recordOperation(RecordOperationCommand("task-sec", v, "op-sec", "create_branch", OperationState.STARTED, intentRecorded = true)),
        )

        val fake = FakeGitHubPort(isolateRepositories = true)
        val unreadableReport = buildCoordinator(bUnreadable, fake, tsUnreadable).resumePendingWork()
        assertEquals(CredentialRecoveryState.TOKEN_UNREADABLE, unreadableReport.credentialState)
        assertEquals(CredentialStatus.UNREADABLE, tsUnreadable.status.value)

        // Now simulate a saved token that GitHub rejects with HTTP 401 embedding the secret in the error message.
        val presentStore = FakeSecureTokenStore(TokenReadResult.Present(secretToken))
        val tsRejected = PersistentGitHubTokenSource(presentStore)
        val bRejected = buildBoundary(db, tsRejected)
        val rejectedPort = object : BBranchGitHubPort by fake {
            override suspend fun checkAccess(repository: RepositoryRef): RepositoryAccess {
                throw GitHubProviderException(statusCode = 401, message = "Unauthorized token=$secretToken")
            }
        }
        val rejectedReport = buildCoordinator(bRejected, rejectedPort, tsRejected).resumePendingWork()
        assertEquals(CredentialRecoveryState.TOKEN_REJECTED, rejectedReport.credentialState)
        assertEquals(CredentialStatus.REJECTED_BY_GITHUB, tsRejected.status.value)

        val eventsText = db.taskEventDao().listByTask("task-sec").joinToString("\n") { it.payloadJson }
        val ledgerText = buildLedger(db).entries("task-sec").joinToString("\n") { "${it.summary} ${it.detail}" }
        assertFalse("Secret leaked into task_events", eventsText.contains(secretToken))
        assertFalse("Secret leaked into audit_ledger", ledgerText.contains(secretToken))
        assertNull(buildLedger(db).verify("task-sec").brokenAtSequence)
    }

    @Test
    fun `persisted wrong repository token isolates repoB while resuming repoA`() = runBlocking {
        val db = openDb()
        val store = FakeSecureTokenStore(TokenReadResult.Present(secretToken))
        val ts = PersistentGitHubTokenSource(store)
        val b = buildBoundary(db, ts)
        val fake = FakeGitHubPort(isolateRepositories = true).apply {
            seedBranch(repoA, "bbranch/task-a", baseSha)
            seedBranch(repoB, "bbranch/task-b", baseSha)
        }
        val scopedPort = object : BBranchGitHubPort by fake {
            override suspend fun checkAccess(repository: RepositoryRef): RepositoryAccess =
                if (repository == repoA) {
                    RepositoryAccess(repoA, exists = true, isPrivate = true, canRead = true, canWrite = true, defaultBranch = "main", headSha = baseSha, message = "ok")
                } else {
                    RepositoryAccess(repoB, exists = false, isPrivate = false, canRead = false, canWrite = false, defaultBranch = "", headSha = "", message = "Not found")
                }
        }

        var va = appliedVersion(
            b.createTask(CreateTaskCommand("task-a", TaskProfile.SINGLE_BRANCH, "A", repoA.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        va = appliedVersion(
            b.transitionBranch(
                TransitionBranchCommand(
                    taskId = "task-a",
                    expectedRecordVersion = va,
                    role = "task",
                    repositorySlug = repoA.fullName,
                    fullName = "bbranch/task-a",
                    baseSha = baseSha,
                    expectedState = BranchState.ABSENT,
                    targetState = BranchState.UNKNOWN,
                    actor = TransitionActor.SYSTEM,
                    evidence = BranchTransitionContext(reason = "pending"),
                ),
            ),
        )
        appliedVersion(b.recordOperation(RecordOperationCommand("task-a", va, "op-a", "create_branch", OperationState.STARTED, intentRecorded = true)))

        var vb = appliedVersion(
            b.createTask(CreateTaskCommand("task-b", TaskProfile.SINGLE_BRANCH, "B", repoB.fullName, baseSha = baseSha, creatorSubject = "github:1:op")),
        )
        vb = appliedVersion(
            b.transitionBranch(
                TransitionBranchCommand(
                    taskId = "task-b",
                    expectedRecordVersion = vb,
                    role = "task",
                    repositorySlug = repoB.fullName,
                    fullName = "bbranch/task-b",
                    baseSha = baseSha,
                    expectedState = BranchState.ABSENT,
                    targetState = BranchState.UNKNOWN,
                    actor = TransitionActor.SYSTEM,
                    evidence = BranchTransitionContext(reason = "pending"),
                ),
            ),
        )
        appliedVersion(b.recordOperation(RecordOperationCommand("task-b", vb, "op-b", "create_branch", OperationState.STARTED, intentRecorded = true)))

        val report = buildCoordinator(b, scopedPort, ts).resumePendingWork()
        assertEquals(listOf("task-a"), report.resumedTaskIds)
        assertEquals(listOf("task-b"), report.parkedTasks.map { it.taskId })
        assertEquals(CredentialRecoveryState.MISSING_REPOSITORY_ACCESS, report.parkedTasks.single().state)
        assertEquals(BranchState.PRESENT, b.getSnapshot("task-a")!!.branch?.state)
        assertEquals(OperationState.OUTCOME_UNKNOWN, b.getSnapshot("task-b")!!.operations.single().state)
        assertTrue(db.taskEventDao().listByTask("task-b").any { it.payloadJson.contains(CredentialAwareRecoveryCoordinator.ATTENTION_AWAITING_CREDENTIAL) })
        assertNull(buildLedger(db).verify("task-a").brokenAtSequence)
        assertNull(buildLedger(db).verify("task-b").brokenAtSequence)
    }
}
