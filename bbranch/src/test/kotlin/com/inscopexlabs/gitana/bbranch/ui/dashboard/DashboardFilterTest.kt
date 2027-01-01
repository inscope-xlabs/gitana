package com.inscopexlabs.gitana.bbranch.ui.dashboard

import com.inscopexlabs.gitana.bbranch.application.BranchSnapshot
import com.inscopexlabs.gitana.bbranch.application.DeliverySnapshot
import com.inscopexlabs.gitana.bbranch.application.OperationSnapshot
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.application.TaskLifecycleSnapshot
import com.inscopexlabs.gitana.bbranch.application.TaskStatusLabel
import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialRecoveryState
import com.inscopexlabs.gitana.bbranch.application.recovery.ParkedTaskReport
import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.state.TaskState
import com.inscopexlabs.gitana.bbranch.ui.HomeTaskItem
import com.inscopexlabs.gitana.bbranch.ui.HomeTaskKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for all nine §10.2 dashboard filters, Q15 A search and sort, counts,
 * and derived attention conditions (Phase 5.1).
 */
class DashboardFilterTest {

    private fun item(
        id: String,
        title: String = "Task $id",
        repository: String = "acme/repo-$id",
        status: TaskStatusLabel = TaskStatusLabel.PROVISIONED,
        kind: HomeTaskKind = HomeTaskKind.PROVISIONED,
        updatedAtMillis: Long = 100L,
        profile: TaskProfile = TaskProfile.SINGLE_BRANCH,
        phase: TaskPhase = TaskPhase.ACTIVE,
        attemptStates: Set<AttemptState> = emptySet(),
        attentionReasons: List<String> = emptyList(),
        archived: Boolean = false,
        canToggleArchive: Boolean = phase.isTerminal,
    ): HomeTaskItem = HomeTaskItem(
        id = id,
        title = title,
        repository = repository,
        statusLabel = status,
        kind = kind,
        updatedAtMillis = updatedAtMillis,
        profile = profile,
        phase = phase,
        attemptStates = attemptStates,
        attentionReasons = attentionReasons,
        archived = archived,
        canToggleArchive = canToggleArchive,
    )

    private val fixture: List<HomeTaskItem> = listOf(
        item("draft", title = "Setup Draft", repository = "acme/alpha", status = TaskStatusLabel.DRAFT, kind = HomeTaskKind.DRAFT, phase = TaskPhase.DRAFT, updatedAtMillis = 100L),
        item("frozen", title = "Frozen Dossier", repository = "acme/beta", profile = TaskProfile.DOSSIER, kind = HomeTaskKind.DOSSIER, phase = TaskPhase.FROZEN, updatedAtMillis = 200L),
        item("active-issued", title = "Issued Worker", repository = "acme/gamma", phase = TaskPhase.ACTIVE, attemptStates = setOf(AttemptState.ISSUED), updatedAtMillis = 300L),
        item("active-inprog", title = "Running Worker", repository = "acme/delta", phase = TaskPhase.ACTIVE, attemptStates = setOf(AttemptState.IN_PROGRESS), updatedAtMillis = 400L),
        item("collecting-sub", title = "Submitted Review", repository = "acme/epsilon", status = TaskStatusLabel.SUBMITTED, phase = TaskPhase.COLLECTING, attemptStates = setOf(AttemptState.SUBMITTED), updatedAtMillis = 500L),
        item("delivering-val", title = "Validated Review", repository = "acme/zeta", status = TaskStatusLabel.SUBMITTED, phase = TaskPhase.DELIVERING, attemptStates = setOf(AttemptState.VALIDATED), attentionReasons = listOf("Delivery paused (stale base)"), updatedAtMillis = 600L),
        item("active-other", title = "Rejected Attempt", repository = "acme/eta", phase = TaskPhase.ACTIVE, attemptStates = setOf(AttemptState.REJECTED, AttemptState.CANCELLED), attentionReasons = listOf("Unresolved operation outcome"), updatedAtMillis = 700L),
        item("complete", title = "Done Task", repository = "acme/theta", status = TaskStatusLabel.COMMITTED, phase = TaskPhase.COMPLETE, attemptStates = setOf(AttemptState.TRANSFERRED), updatedAtMillis = 800L),
        item("aborted", title = "Stopped Task", repository = "acme/iota", status = TaskStatusLabel.ABORTED, phase = TaskPhase.ABORTED, updatedAtMillis = 900L),
        item("archived-complete", title = "Archived Done", repository = "acme/kappa", status = TaskStatusLabel.COMMITTED, phase = TaskPhase.COMPLETE, attemptStates = setOf(AttemptState.ISSUED, AttemptState.SUBMITTED), attentionReasons = listOf("Branch mismatch"), archived = true, updatedAtMillis = 1_000L),
        item("archived-aborted", title = "Archived Aborted", repository = "acme/lambda", status = TaskStatusLabel.ABORTED, phase = TaskPhase.ABORTED, archived = true, updatedAtMillis = 1_100L),
    )

    private fun idsFor(filter: DashboardFilter): Set<String> =
        filterAndSortDashboardItems(fixture, DashboardQueryState(filter = filter)).map { it.id }.toSet()

    @Test
    fun `every section 10_2 filter matches its exact predicate and excludes archived except Archived`() {
        assertEquals(
            setOf("draft", "frozen", "active-issued", "active-inprog", "collecting-sub", "delivering-val", "active-other", "complete", "aborted"),
            idsFor(DashboardFilter.ALL),
        )
        assertEquals(setOf("draft"), idsFor(DashboardFilter.DRAFTS))
        assertEquals(
            setOf("frozen", "active-issued", "active-inprog", "collecting-sub", "delivering-val", "active-other"),
            idsFor(DashboardFilter.ACTIVE),
        )
        assertEquals(setOf("active-issued", "active-inprog"), idsFor(DashboardFilter.AWAITING_WORKER))
        assertEquals(setOf("collecting-sub", "delivering-val"), idsFor(DashboardFilter.AWAITING_REVIEW))
        assertEquals(setOf("delivering-val", "active-other"), idsFor(DashboardFilter.NEEDS_ATTENTION))
        assertEquals(setOf("complete"), idsFor(DashboardFilter.COMPLETED))
        assertEquals(setOf("aborted"), idsFor(DashboardFilter.ABORTED))
        assertEquals(setOf("archived-complete", "archived-aborted"), idsFor(DashboardFilter.ARCHIVED))
    }

    @Test
    fun `dashboard counts match filtered result sizes across all filters`() {
        val counts = computeDashboardCounts(fixture)
        DashboardFilter.entries.forEach { filter ->
            assertEquals(
                "Count mismatch for $filter",
                idsFor(filter).size,
                counts[filter],
            )
        }
    }

    @Test
    fun `search matches title, repository, and task ID case-insensitively and ignores outer whitespace`() {
        val byTitle = filterAndSortDashboardItems(fixture, DashboardQueryState(searchQuery = "  dossier  "))
        assertEquals(listOf("frozen"), byTitle.map { it.id })

        val byRepo = filterAndSortDashboardItems(fixture, DashboardQueryState(searchQuery = "ACME/EPSILON"))
        assertEquals(listOf("collecting-sub"), byRepo.map { it.id })

        val byId = filterAndSortDashboardItems(fixture, DashboardQueryState(searchQuery = "active-inprog"))
        assertEquals(listOf("active-inprog"), byId.map { it.id })

        val archivedSearch = filterAndSortDashboardItems(
            fixture,
            DashboardQueryState(filter = DashboardFilter.ARCHIVED, searchQuery = "kappa"),
        )
        assertEquals(listOf("archived-complete"), archivedSearch.map { it.id })

        assertTrue(matchesDashboardSearch(fixture.first(), "   "))
        assertFalse(matchesDashboardSearch(fixture.first(), "does-not-exist"))
    }

    @Test
    fun `sort supports last activity newest first, title, and repository with blank values last`() {
        val subset = listOf(
            item("c", title = "Charlie", repository = "org/b", updatedAtMillis = 100L),
            item("a", title = "alpha", repository = "org/c", updatedAtMillis = 300L),
            item("blank", title = "", repository = "", updatedAtMillis = 200L),
            item("b", title = "Bravo", repository = "org/a", updatedAtMillis = 250L),
        )

        assertEquals(
            listOf("a", "b", "blank", "c"),
            filterAndSortDashboardItems(subset, DashboardQueryState(sort = DashboardSort.LAST_ACTIVITY)).map { it.id },
        )
        assertEquals(
            listOf("a", "b", "c", "blank"),
            filterAndSortDashboardItems(subset, DashboardQueryState(sort = DashboardSort.TITLE)).map { it.id },
        )
        assertEquals(
            listOf("b", "c", "a", "blank"),
            filterAndSortDashboardItems(subset, DashboardQueryState(sort = DashboardSort.REPOSITORY)).map { it.id },
        )
    }

    @Test
    fun `deriveAttentionReasons surfaces snapshot, provisioned, and parked credential conditions`() {
        val snapshot = TaskLifecycleSnapshot(
            taskId = "t-1",
            profile = TaskProfile.DOSSIER,
            title = "Test",
            repositorySlug = "acme/one",
            baseSha = "a".repeat(40),
            phase = TaskPhase.DELIVERING,
            archived = false,
            recordVersion = 4L,
            createdAtMillis = 100L,
            updatedAtMillis = 200L,
            branch = BranchSnapshot("t-1", "task", "acme/one", "bbranch/t-1", "a".repeat(40), "b".repeat(40), BranchState.MISMATCH),
            latestDelivery = DeliverySnapshot("t-1", "del-1", "pr", "main", "a".repeat(40), null, null, DeliveryLifecycleState.PAUSED_STALE_BASE),
            operations = listOf(
                OperationSnapshot("t-1", "op-1", "commit", OperationState.OUTCOME_UNKNOWN, null, null),
                OperationSnapshot("t-1", "op-2", "branch", OperationState.FAILED, null, null),
            ),
            attempts = emptyList(),
        )
        val provisioned = ProvisionedTaskRecord(
            taskId = "t-1",
            provisioned = ProvisionedTask(
                taskId = "t-1",
                executionId = "exec-1",
                repository = "acme/one",
                branch = "bbranch/t-1",
                title = "Test",
                baseCommitSha = "a".repeat(40),
                templateRevision = "1",
                contractDigest = "c".repeat(64),
                writtenPaths = emptyList(),
                deliverables = emptyList(),
                prompt = "p",
                state = ProvisioningState.FAILED,
                failure = "HTTP 500",
            ),
            taskState = TaskState(
                delivery = DeliveryState.CHECKS_FAILED,
                patchStatus = PatchDeliveryStatus.PATCH_REJECTED,
            ),
        )
        val parked = ParkedTaskReport(
            taskId = "t-1",
            repository = RepositoryRef("acme", "one"),
            state = CredentialRecoveryState.NO_TOKEN,
            parkedOperationIds = listOf("op-1"),
            attentionCode = "awaiting_credential",
            detail = "No token saved",
        )

        val reasons = deriveAttentionReasons(
            snapshot = snapshot,
            provisioned = provisioned,
            parked = parked,
        )
        assertTrue(reasons.contains("Unresolved operation outcome"))
        assertTrue(reasons.contains("Failed operation"))
        assertTrue(reasons.contains("Branch mismatch"))
        assertTrue(reasons.contains("Delivery paused (stale base)"))
        assertTrue(reasons.contains("Provisioning failed"))
        assertTrue(reasons.contains("Delivery checks failed"))
        assertTrue(reasons.contains("Patch rejected"))
        assertTrue(reasons.contains("Awaiting GitHub token"))
    }
}
