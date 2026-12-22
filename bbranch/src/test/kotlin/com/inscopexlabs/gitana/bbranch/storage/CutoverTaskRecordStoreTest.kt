package com.inscopexlabs.gitana.bbranch.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.inscopexlabs.gitana.bbranch.application.RoomTaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.migration.LegacyStorageMigrator
import com.inscopexlabs.gitana.bbranch.delivery.VerifiedArchive
import com.inscopexlabs.gitana.bbranch.github.RepositoryRef
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.RepositoryState
import com.inscopexlabs.gitana.bbranch.setup.FileTaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft
import com.inscopexlabs.gitana.bbranch.workflow.OriginalFlowTransitionAdapter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** P3.5 upgrade from a populated old install (MIG-5, MIG-6). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CutoverTaskRecordStoreTest {

    private lateinit var db: BuildBranchDatabase
    private lateinit var rootDir: File

    @Before
    fun setUp() {
        db = BuildBranchDatabase.buildInMemory(ApplicationProvider.getApplicationContext<Context>())
        rootDir = kotlin.io.path.createTempDirectory("bbranch-p35-cutover").toFile()
    }

    @After
    fun tearDown() {
        db.close()
        rootDir.deleteRecursively()
    }

    @Test
    fun upgradeKeepsTheTaskAndStopsWritingLegacyFiles() = runBlocking {
        val old = BuildBranchTask(
            taskId = "poc-1",
            executionId = "exec-1",
            repository = RepositoryRef("octo", "repo"),
            branch = "bbranch/poc-1",
            title = "Old Task",
            objective = "Keep me",
            outputFileName = "out.md",
            baseCommitSha = "1".repeat(40),
            lifecycle = BuildBranchLifecycle.COLLECTED,
            repositoryState = RepositoryState.BRANCH_CREATED,
            deliveryState = DeliveryState.DELIVERED,
            contractDigest = "a".repeat(64),
            createdAtMillis = 10_000L,
        )
        val files = FileTaskRecordStore(rootDir)
        files.saveTask(old)
        val bytes = "# Delivered\n".toByteArray(Charsets.UTF_8)
        val artifact = FileArtifactStore(rootDir, clock = { 12_000L }).save("poc-1", "exec-1", "out.md", bytes)
        files.saveArtifact(artifact)
        VerifiedArchive(rootDir).archive(
            taskId = "poc-1",
            attemptId = "exec-1",
            executionId = "exec-1",
            files = mapOf("out.md" to bytes),
            mediaTypes = mapOf("out.md" to "text/markdown"),
            validation = mapOf("out.md" to "passed"),
        )
        File(rootDir, "operations").apply { mkdirs() }.let {
            File(it, "create-task-poc-1.done").writeText("COMMITTED: created branch bbranch/poc-1")
        }
        FileTaskSetupDraftStore(rootDir).save(
            TaskSetupDraft(id = "draft-1", repository = "octo/repo", title = "Draft", updatedAtMillis = 20_000L),
        )
        val before = legacyBytes()

        val boundary = RoomTaskTransitionBoundary(database = db)
        fun store() = CutoverTaskRecordStore(files, db, boundary) { LegacyStorageMigrator(rootDir, db).migrate() }

        val upgraded = store().loadTask()!!
        assertEquals("Keep me", upgraded.objective)
        assertEquals(BuildBranchLifecycle.COLLECTED, upgraded.lifecycle)
        assertEquals(1, store().listArtifacts("poc-1").size)
        assertNull(db.taskDao().getById("draft-1"))

        OriginalFlowTransitionAdapter(boundary).onBranchDeleted(upgraded, "correlation")
        store().saveTask(upgraded.copy(title = "Never written"))

        val reopened = store().loadTask()!!
        assertEquals(BuildBranchLifecycle.COMPLETE, reopened.lifecycle)
        assertEquals(RepositoryState.BRANCH_DELETED, reopened.repositoryState)
        assertEquals("Old Task", reopened.title)
        assertEquals(before, legacyBytes())
    }

    private fun legacyBytes(): Map<String, List<Byte>> = rootDir.walkTopDown()
        .filter { it.isFile && !it.relativeTo(rootDir).path.startsWith("migration") }
        .associate { it.relativeTo(rootDir).path to it.readBytes().toList() }
}
