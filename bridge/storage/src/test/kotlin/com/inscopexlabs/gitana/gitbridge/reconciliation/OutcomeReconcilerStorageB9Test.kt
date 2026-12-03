package com.inscopexlabs.gitana.gitbridge.reconciliation

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.core.application.GitObjectHash
import com.inscopexlabs.gitana.gitbridge.core.application.OutcomeReconciler as CoreOutcomeReconciler
import com.inscopexlabs.gitana.gitbridge.core.application.ReconciliationResult
import com.inscopexlabs.gitana.gitbridge.core.application.ReconciliationTarget as CoreReconciliationTarget
import com.inscopexlabs.gitana.gitbridge.core.ports.BranchTipState
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.FileState
import com.inscopexlabs.gitana.gitbridge.core.ports.GitHubReadBackPort as CoreGitHubReadBackPort
import com.inscopexlabs.gitana.gitbridge.core.ports.PullRequestState
import com.inscopexlabs.gitana.gitbridge.core.ports.ReadBackObservation
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import com.inscopexlabs.gitana.gitbridge.storage.request.RoomRequestStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OutcomeReconcilerStorageB9Test {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `room-backed outcome reconciliation persists bounded metadata across restart without storing content or bodies`() =
        runBlocking {
            val dbName = "b9_room_reconcile_${System.nanoTime()}.db"
            val clock = object : ClockPort {
                override fun nowMillis(): Long = 50_000L
            }
            val secretContent = "SECRET_FILE_CONTENT_SHOULD_NEVER_BE_IN_SQLITE"
            val expectedBlobSha = GitObjectHash.blobSha1(secretContent)

            val db1 = BridgeDatabase.open(context(), dbName)
            try {
                val store1 = RoomRequestStore(db1)
                store1.insert(
                    RequestRecord(
                        requestId = "req-room-ok",
                        fingerprint = "fp-room-ok",
                        state = RequestState.OUTCOME_UNKNOWN,
                        operation = ToolOperation.WRITE_FILE.wireName,
                        repo = "example-org/sandbox",
                        targetPath = "docs/guide.md",
                        branch = "feature/b9",
                        owner = "ses-1",
                        createdAtMillis = 10_000L,
                        updatedAtMillis = 10_000L,
                    ),
                )
                store1.insert(
                    RequestRecord(
                        requestId = "req-room-restart-write",
                        fingerprint = "fp-room-restart-write",
                        state = RequestState.OUTCOME_UNKNOWN,
                        operation = ToolOperation.WRITE_FILE.wireName,
                        repo = "example-org/sandbox",
                        targetPath = "docs/existing.md",
                        branch = "feature/b9",
                        owner = "ses-1",
                        createdAtMillis = 10_000L,
                        updatedAtMillis = 10_000L,
                    ),
                )
                store1.insert(
                    RequestRecord(
                        requestId = "req-room-restart-del",
                        fingerprint = "fp-room-restart-del",
                        state = RequestState.OUTCOME_UNKNOWN,
                        operation = ToolOperation.DELETE_FILE.wireName,
                        repo = "example-org/sandbox",
                        targetPath = "docs/gone.md",
                        branch = "feature/b9",
                        owner = "ses-1",
                        createdAtMillis = 10_000L,
                        updatedAtMillis = 10_000L,
                    ),
                )
                store1.insert(
                    RequestRecord(
                        requestId = "req-room-restart-branch-missing",
                        fingerprint = "fp-room-restart-branch-missing",
                        state = RequestState.OUTCOME_UNKNOWN,
                        operation = ToolOperation.CREATE_BRANCH.wireName,
                        repo = "example-org/sandbox",
                        branch = "feature/missing-branch",
                        owner = "ses-1",
                        createdAtMillis = 10_000L,
                        updatedAtMillis = 10_000L,
                    ),
                )
                store1.insert(
                    RequestRecord(
                        requestId = "req-room-restart-pr",
                        fingerprint = "fp-room-restart-pr",
                        state = RequestState.OUTCOME_UNKNOWN,
                        operation = ToolOperation.CREATE_PULL_REQUEST.wireName,
                        repo = "example-org/sandbox",
                        branch = "feature/b9",
                        owner = "ses-1",
                        createdAtMillis = 10_000L,
                        updatedAtMillis = 10_000L,
                    ),
                )

                val readBack1 = fakeReadBack(expectedBlobSha)
                val reconciler1 = CoreOutcomeReconciler(store1, readBack1, clock)
                val ok = reconciler1.reconcile(
                    "req-room-ok",
                    CoreReconciliationTarget.WriteFile(
                        repository = "example-org/sandbox",
                        path = "docs/guide.md",
                        branch = "feature/b9",
                        expectedBlobSha = expectedBlobSha,
                    ),
                )
                assertEquals(
                    ReconciliationResult.ResolvedSucceeded(ToolResult.FileWritten("docs/guide.md", "commit-room-1")),
                    ok,
                )
            } finally {
                db1.close()
            }

            // Simulate process restart: new database & new reconciler without in-memory target cache.
            val db2 = BridgeDatabase.open(context(), dbName)
            try {
                val store2 = RoomRequestStore(db2)
                val readBack2 = fakeReadBack(expectedBlobSha)
                val reconciler2 = CoreOutcomeReconciler(store2, readBack2, clock)

                // Already SUCCEEDED returns idempotently.
                assertEquals(ReconciliationResult.AlreadyTerminal(RequestState.SUCCEEDED), reconciler2.reconcile("req-room-ok"))

                // Post-restart write_file where file exists without expected content hash -> MANUAL_REVIEW (never blindly SUCCEEDED).
                val restartWrite = reconciler2.reconcile("req-room-restart-write")
                assertTrue(restartWrite is ReconciliationResult.NeedsManualReview)
                assertEquals(RequestState.MANUAL_REVIEW, store2.find("req-room-restart-write")?.state)

                // Post-restart delete_file verified absent on existing branch -> SUCCEEDED.
                val restartDel = reconciler2.reconcile("req-room-restart-del")
                assertEquals(
                    ReconciliationResult.ResolvedSucceeded(ToolResult.FileDeleted("docs/gone.md", "commit-room-1")),
                    restartDel,
                )
                assertEquals(RequestState.SUCCEEDED, store2.find("req-room-restart-del")?.state)

                // Post-restart create_branch where branch is absent -> FAILED.
                val restartBranchMissing = reconciler2.reconcile("req-room-restart-branch-missing")
                assertTrue(restartBranchMissing is ReconciliationResult.ResolvedFailed)
                assertEquals(RequestState.FAILED, store2.find("req-room-restart-branch-missing")?.state)

                // Post-restart create_pull_request lacks persisted base/title -> MANUAL_REVIEW.
                val restartPr = reconciler2.reconcile("req-room-restart-pr")
                assertTrue(restartPr is ReconciliationResult.NeedsManualReview)
                assertEquals(RequestState.MANUAL_REVIEW, store2.find("req-room-restart-pr")?.state)
            } finally {
                db2.close()
            }

            val dbFile: File = context().getDatabasePath(dbName)
            val rawBytesText = dbFile.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(rawBytesText.contains(secretContent))
            assertFalse(rawBytesText.contains("RESPONSE_BODY_SENTINEL"))
        }

    @Test
    fun `storage OutcomeReconciler maps match absent conflict and unavailable read-back correctly`() = runBlocking<Unit> {
        val db = BridgeDatabase.open(context(), "b9_storage_scaff_${System.nanoTime()}.db")
        try {
            val store = RoomRequestStore(db)
            store.insert(
                RequestRecord(
                    requestId = "req-stor-1",
                    fingerprint = "fp-stor-1",
                    state = RequestState.OUTCOME_UNKNOWN,
                    operation = "write_file",
                    targetPath = "docs/file.md",
                    createdAtMillis = 1_000L,
                    updatedAtMillis = 1_000L,
                ),
            )
            var mode = "match"
            val reconciler = OutcomeReconciler(
                requestStore = store,
                reader = object : GitHubReadBackPort {
                    override fun readBranchTipHash(branchName: String): String? = null
                    override fun readFileBlobHash(filePath: String, ref: String): String? = when (mode) {
                        "match" -> "sha-expected"
                        "missing" -> null
                        "differs" -> "sha-other"
                        "blank" -> "  "
                        else -> throw RuntimeException("upstream unavailable")
                    }
                    override fun readPullRequestState(pullRequestNumber: Int): String? = null
                },
            )

            assertTrue(
                reconciler.reconcile("req-stor-1", ReconciliationTarget.File("docs/file.md", "main"), "sha-expected")
                    is ReconciliationOutcome.Succeeded,
            )

            mode = "missing"
            assertTrue(
                reconciler.reconcile("req-stor-1", ReconciliationTarget.File("docs/file.md", "main"), "sha-expected")
                    is ReconciliationOutcome.Failed,
            )

            mode = "differs"
            assertTrue(
                reconciler.reconcile("req-stor-1", ReconciliationTarget.File("docs/file.md", "main"), "sha-expected")
                    is ReconciliationOutcome.ManualReview,
            )

            mode = "blank"
            assertTrue(
                reconciler.reconcile("req-stor-1", ReconciliationTarget.File("docs/file.md", "main"), "sha-expected")
                    is ReconciliationOutcome.ManualReview,
            )

            mode = "error"
            assertTrue(
                reconciler.reconcile("req-stor-1", ReconciliationTarget.File("docs/file.md", "main"), "sha-expected")
                    is ReconciliationOutcome.ManualReview,
            )
        } finally {
            db.close()
        }

        // Closed database / storage failure fails closed to ManualReview on storage OutcomeReconciler (Stage 3).
        val closedStore = RoomRequestStore(db)
        val failingReconciler = OutcomeReconciler(
            requestStore = closedStore,
            reader = object : GitHubReadBackPort {
                override fun readBranchTipHash(branchName: String): String? = null
                override fun readFileBlobHash(filePath: String, ref: String): String? = null
                override fun readPullRequestState(pullRequestNumber: Int): String? = null
            },
        )
        assertTrue(
            failingReconciler.reconcile("req-stor-1", ReconciliationTarget.File("docs/file.md", "main"), "sha-expected")
                is ReconciliationOutcome.ManualReview,
        )
    }

    private fun fakeReadBack(expectedBlobSha: String): CoreGitHubReadBackPort = object : CoreGitHubReadBackPort {
        override suspend fun readBranchTip(repository: String, branch: String): ReadBackObservation<BranchTipState> =
            if (branch == "feature/missing-branch") {
                ReadBackObservation.Missing
            } else {
                ReadBackObservation.Found(BranchTipState("refs/heads/$branch", "commit-room-1"))
            }

        override suspend fun readCommitSha(repository: String, ref: String): ReadBackObservation<String> =
            ReadBackObservation.Found("commit-room-1")

        override suspend fun readFileState(repository: String, path: String, ref: String): ReadBackObservation<FileState> =
            when (path) {
                "docs/gone.md" -> ReadBackObservation.Missing
                "docs/guide.md" -> ReadBackObservation.Found(FileState(path, expectedBlobSha))
                else -> ReadBackObservation.Found(FileState(path, "some-other-sha"))
            }

        override suspend fun findOpenPullRequests(
            repository: String,
            head: String,
            base: String,
        ): ReadBackObservation<List<PullRequestState>> = ReadBackObservation.Found(emptyList())

        override suspend fun readPullRequest(repository: String, pullRequestNumber: Int): ReadBackObservation<PullRequestState> =
            ReadBackObservation.Missing
    }
}
