package com.inscopexlabs.gitana.bbranch.ui.dashboard

import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.application.TaskLifecycleSnapshot
import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialRecoveryState
import com.inscopexlabs.gitana.bbranch.application.recovery.ParkedTaskReport
import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.ui.HomeTaskItem

/**
 * Dashboard filters derived strictly from real task state (spec v2 §10.2).
 */
enum class DashboardFilter(val wireName: String) {
    /** Not archived. */
    ALL("all"),

    /** Phase is `DRAFT` (not archived). */
    DRAFTS("drafts"),

    /** Phase is `FROZEN`, `ACTIVE`, `COLLECTING`, or `DELIVERING` (not archived). */
    ACTIVE("active"),

    /** Has an attempt in `ISSUED` or `IN_PROGRESS` (not archived). */
    AWAITING_WORKER("awaiting_worker"),

    /** Has an attempt in `SUBMITTED` or `VALIDATED` (not archived). */
    AWAITING_REVIEW("awaiting_review"),

    /** Has at least one derived attention condition (not archived). */
    NEEDS_ATTENTION("needs_attention"),

    /** Phase is `COMPLETE` (not archived). */
    COMPLETED("completed"),

    /** Phase is `ABORTED` (not archived). */
    ABORTED("aborted"),

    /** Archived flag is true. */
    ARCHIVED("archived"),
}

/**
 * Dashboard sort modes approved in D-13 / Q15 A.
 */
enum class DashboardSort(val wireName: String) {
    LAST_ACTIVITY("last_activity"),
    TITLE("title"),
    REPOSITORY("repository"),
}

/**
 * Current query state applied to the dashboard task list.
 */
data class DashboardQueryState(
    val filter: DashboardFilter = DashboardFilter.ALL,
    val searchQuery: String = "",
    val sort: DashboardSort = DashboardSort.LAST_ACTIVITY,
) {
    val isDefault: Boolean
        get() = filter == DashboardFilter.ALL && searchQuery.isBlank() && sort == DashboardSort.LAST_ACTIVITY
}

/**
 * Live item counts per [DashboardFilter], computed across the full unfiltered task list.
 */
data class DashboardCounts(
    val counts: Map<DashboardFilter, Int>,
) {
    operator fun get(filter: DashboardFilter): Int = counts[filter] ?: 0
}

private val ACTIVE_PHASES: Set<TaskPhase> = setOf(
    TaskPhase.FROZEN,
    TaskPhase.ACTIVE,
    TaskPhase.COLLECTING,
    TaskPhase.DELIVERING,
)

private val AWAITING_WORKER_STATES: Set<AttemptState> = setOf(
    AttemptState.ISSUED,
    AttemptState.IN_PROGRESS,
)

private val AWAITING_REVIEW_STATES: Set<AttemptState> = setOf(
    AttemptState.SUBMITTED,
    AttemptState.VALIDATED,
)

/**
 * Evaluates a single [DashboardFilter] predicate against real task state (spec v2 §10.2).
 */
fun matchesDashboardFilter(item: HomeTaskItem, filter: DashboardFilter): Boolean = when (filter) {
    DashboardFilter.ALL -> !item.archived
    DashboardFilter.DRAFTS -> !item.archived && item.phase == TaskPhase.DRAFT
    DashboardFilter.ACTIVE -> !item.archived && item.phase in ACTIVE_PHASES
    DashboardFilter.AWAITING_WORKER ->
        !item.archived && item.attemptStates.any { it in AWAITING_WORKER_STATES }
    DashboardFilter.AWAITING_REVIEW ->
        !item.archived && item.attemptStates.any { it in AWAITING_REVIEW_STATES }
    DashboardFilter.NEEDS_ATTENTION ->
        !item.archived && item.attentionReasons.isNotEmpty()
    DashboardFilter.COMPLETED -> !item.archived && item.phase == TaskPhase.COMPLETE
    DashboardFilter.ABORTED -> !item.archived && item.phase == TaskPhase.ABORTED
    DashboardFilter.ARCHIVED -> item.archived
}

/**
 * Case-insensitive search across title, repository, and task ID (D-13 / Q15 A).
 */
fun matchesDashboardSearch(item: HomeTaskItem, rawQuery: String): Boolean {
    val needle = rawQuery.trim()
    if (needle.isEmpty()) return true
    return item.title.contains(needle, ignoreCase = true) ||
        item.repository.contains(needle, ignoreCase = true) ||
        item.id.contains(needle, ignoreCase = true)
}

/**
 * Computes item counts for every [DashboardFilter] over the full list of tasks.
 */
fun computeDashboardCounts(items: List<HomeTaskItem>): DashboardCounts =
    DashboardCounts(
        DashboardFilter.entries.associateWith { filter ->
            items.count { item -> matchesDashboardFilter(item, filter) }
        },
    )

/**
 * Filters, searches, and sorts dashboard items deterministically according to [query].
 */
fun filterAndSortDashboardItems(
    items: List<HomeTaskItem>,
    query: DashboardQueryState,
): List<HomeTaskItem> {
    val filtered = items.filter { item ->
        matchesDashboardFilter(item, query.filter) && matchesDashboardSearch(item, query.searchQuery)
    }
    val comparator = when (query.sort) {
        DashboardSort.LAST_ACTIVITY -> compareBy<HomeTaskItem>(
            { -it.updatedAtMillis },
            { it.title.isBlank() },
            { it.title.lowercase() },
            { it.id },
        )
        DashboardSort.TITLE -> compareBy<HomeTaskItem>(
            { it.title.isBlank() },
            { it.title.lowercase() },
            { -it.updatedAtMillis },
            { it.id },
        )
        DashboardSort.REPOSITORY -> compareBy<HomeTaskItem>(
            { it.repository.isBlank() },
            { it.repository.lowercase() },
            { it.title.isBlank() },
            { it.title.lowercase() },
            { -it.updatedAtMillis },
            { it.id },
        )
    }
    return filtered.sortedWith(comparator)
}

/**
 * Derives live attention reasons purely from authoritative state across lifecycle snapshot,
 * provisioned record, legacy task, and credential-aware recovery reports (spec v2 §10.2, UI-7).
 */
fun deriveAttentionReasons(
    snapshot: TaskLifecycleSnapshot? = null,
    provisioned: ProvisionedTaskRecord? = null,
    legacyTask: BuildBranchTask? = null,
    parked: ParkedTaskReport? = null,
): List<String> {
    val reasons = LinkedHashSet<String>()
    if (snapshot != null) {
        if (snapshot.operations.any { it.state == OperationState.OUTCOME_UNKNOWN }) {
            reasons += "Unresolved operation outcome"
        }
        if (snapshot.operations.any { it.state == OperationState.FAILED }) {
            reasons += "Failed operation"
        }
        when (snapshot.branch?.state) {
            BranchState.MISMATCH -> reasons += "Branch mismatch"
            BranchState.UNKNOWN -> reasons += "Branch state unknown"
            else -> Unit
        }
        when (snapshot.latestDelivery?.state) {
            DeliveryLifecycleState.PAUSED_STALE_BASE -> reasons += "Delivery paused (stale base)"
            DeliveryLifecycleState.FAILED -> reasons += "Delivery failed"
            else -> Unit
        }
        if (snapshot.attempts.any { it.state == AttemptState.CONFLICT }) {
            reasons += "Attempt conflict"
        }
        if (snapshot.attempts.any { it.state == AttemptState.FAILED }) {
            reasons += "Attempt failed"
        }
    }
    if (provisioned != null) {
        if (provisioned.provisioned.state == ProvisioningState.FAILED ||
            !provisioned.provisioned.failure.isNullOrBlank()
        ) {
            reasons += "Provisioning failed"
        }
        when (provisioned.taskState.delivery) {
            DeliveryState.CHECKS_FAILED -> reasons += "Delivery checks failed"
            DeliveryState.REJECTED -> reasons += "Delivery rejected"
            else -> Unit
        }
        if (provisioned.taskState.patchStatus == PatchDeliveryStatus.PATCH_REJECTED) {
            reasons += "Patch rejected"
        }
    }
    if (legacyTask != null && legacyTask.lifecycle == BuildBranchLifecycle.FAILED) {
        reasons += "Task failed"
    }
    if (parked != null) {
        reasons += when (parked.state) {
            CredentialRecoveryState.NO_TOKEN -> "Awaiting GitHub token"
            CredentialRecoveryState.TOKEN_UNREADABLE -> "Saved token unreadable"
            CredentialRecoveryState.TOKEN_REJECTED -> "GitHub token rejected"
            CredentialRecoveryState.MISSING_REPOSITORY_ACCESS -> "Missing repository access"
            CredentialRecoveryState.OFFLINE -> "Offline — recovery pending"
            CredentialRecoveryState.READY -> parked.detail.ifBlank { "Recovery pending" }
        }
    }
    return reasons.toList()
}

/**
 * Formats a concise profile label suitable for dashboard metadata chips.
 */
fun TaskProfile.dashboardLabel(): String = when (this) {
    TaskProfile.SINGLE_BRANCH -> "Single branch"
    TaskProfile.DOSSIER -> "Dossier"
}
