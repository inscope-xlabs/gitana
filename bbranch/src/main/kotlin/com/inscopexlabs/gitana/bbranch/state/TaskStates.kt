package com.inscopexlabs.gitana.bbranch.state

/**
 * Where the execution of a task stands.
 *
 * The three dimensions of the state of a task are kept apart, because the specification
 * forbids collapsing the whole workflow into one status field (spec v3, section 7.1).
 */
enum class ExecutionState {

    /** The contract is published, but nothing has been handed to the agent yet. */
    PENDING,

    /** The branch is being created and the task files are being written. */
    PROVISIONING,

    /** The branch is ready and the instructions can be handed over. */
    READY,

    /** The instructions were handed over and the agent has not answered yet. */
    SUBMITTED,

    /** The agent confirmed that it took the task. */
    ACCEPTED,

    /** The agent is working on the task. */
    RUNNING,

    /** The agent reported that it is done. The report is not a verification. */
    COMPLETION_REPORTED,

    /** The delivery is being checked. */
    VALIDATING,

    /** The delivery was checked, the archive was verified and the operator confirmed. */
    COMPLETED,

    /** The task failed. */
    FAILED,

    /** The operator asked for the task to be stopped. */
    CANCEL_REQUESTED,

    /** The task was stopped. */
    CANCELLED,

    /** The time limit of the task passed. The limit is reported, not enforced. */
    TIMED_OUT,

    /** Something happened that the operator has to look at. */
    RECOVERY_REQUIRED,
}

/**
 * Where the delivery of a task stands.
 */
enum class DeliveryState {

    /** Nothing was handed in yet. */
    PENDING,

    /** The answer of the agent is being prepared. */
    PREPARING,

    /** The answer was handed in. */
    SUBMITTED,

    /** The answer passed every check. */
    CHECKS_PASSED,

    /** The answer was committed to the branch. */
    DELIVERED,

    /** The answer did not pass the check. */
    CHECKS_FAILED,

    /** The answer was refused. */
    REJECTED,
}

/**
 * Where the repository of a task stands.
 */
enum class RepositoryState {

    /** The branch does not exist. */
    ABSENT,

    /** The branch was created. */
    BRANCH_CREATED,

    /** The branch was updated by the commit of a delivery. */
    BRANCH_UPDATED,

    /** The branch was deleted and its absence was verified. */
    BRANCH_DELETED,

    /** The provider refused or failed a repository operation. */
    REPOSITORY_ERROR,
}

/**
 * Fine-grained delivery sub-states for `unified_diff_v1` patch intake (POC v2 addendum section 9).
 *
 * These are delivery sub-states and never replace the independent execution, delivery, or
 * repository state machines.
 */
enum class PatchDeliveryStatus(val wireName: String) {
    NOT_RECEIVED("not_received"),
    PATCH_RECEIVED("patch_received"),
    PATCH_ADMISSION("patch_admission"),
    PATCH_REJECTED("patch_rejected"),
    PATCH_READY_FOR_REVIEW("patch_ready_for_review"),
    PATCH_AUTHORIZED("patch_authorized"),
    PATCH_APPLYING("patch_applying"),
    PATCH_COMMITTED("patch_committed"),
    ARTIFACTS_VERIFIED("artifacts_verified"),
}

/**
 * The state of a task in the three dimensions.
 *
 * @property execution where the execution stands.
 * @property delivery where the delivery stands.
 * @property repository where the repository stands.
 * @property patchStatus fine-grained patch delivery sub-state when patch transport is used.
 */
data class TaskState(
    val execution: ExecutionState = ExecutionState.PENDING,
    val delivery: DeliveryState = DeliveryState.PENDING,
    val repository: RepositoryState = RepositoryState.ABSENT,
    val patchStatus: PatchDeliveryStatus = PatchDeliveryStatus.NOT_RECEIVED,
)

/**
 * The transitions of the three dimensions of the state of a task.
 *
 * The table is the formal deliverable of the addendum (stage 5). It is data, so that the
 * screen and the tests read the same rules.
 */
object TaskStateTransitions {

    /**
     * The transitions of the execution, as "from to".
     */
    val EXECUTION: List<Pair<ExecutionState, ExecutionState>> = listOf(
        ExecutionState.PENDING to ExecutionState.PROVISIONING,
        ExecutionState.PROVISIONING to ExecutionState.READY,
        ExecutionState.READY to ExecutionState.SUBMITTED,
        ExecutionState.SUBMITTED to ExecutionState.ACCEPTED,
        ExecutionState.ACCEPTED to ExecutionState.RUNNING,
        ExecutionState.RUNNING to ExecutionState.COMPLETION_REPORTED,
        ExecutionState.COMPLETION_REPORTED to ExecutionState.VALIDATING,
        ExecutionState.VALIDATING to ExecutionState.COMPLETED,
        ExecutionState.VALIDATING to ExecutionState.FAILED,
        ExecutionState.PROVISIONING to ExecutionState.FAILED,
        ExecutionState.READY to ExecutionState.CANCEL_REQUESTED,
        ExecutionState.SUBMITTED to ExecutionState.CANCEL_REQUESTED,
        ExecutionState.ACCEPTED to ExecutionState.CANCEL_REQUESTED,
        ExecutionState.RUNNING to ExecutionState.CANCEL_REQUESTED,
        ExecutionState.CANCEL_REQUESTED to ExecutionState.CANCELLED,
        ExecutionState.RUNNING to ExecutionState.TIMED_OUT,
        ExecutionState.SUBMITTED to ExecutionState.RECOVERY_REQUIRED,
        ExecutionState.RUNNING to ExecutionState.RECOVERY_REQUIRED,
    )

    /**
     * The transitions of the delivery, as "from to".
     */
    val DELIVERY: List<Pair<DeliveryState, DeliveryState>> = listOf(
        DeliveryState.PENDING to DeliveryState.PREPARING,
        DeliveryState.PREPARING to DeliveryState.SUBMITTED,
        DeliveryState.SUBMITTED to DeliveryState.CHECKS_PASSED,
        DeliveryState.SUBMITTED to DeliveryState.CHECKS_FAILED,
        DeliveryState.SUBMITTED to DeliveryState.REJECTED,
        DeliveryState.CHECKS_PASSED to DeliveryState.DELIVERED,
    )

    /**
     * The transitions of the repository, as "from to".
     */
    val REPOSITORY: List<Pair<RepositoryState, RepositoryState>> = listOf(
        RepositoryState.ABSENT to RepositoryState.BRANCH_CREATED,
        RepositoryState.BRANCH_CREATED to RepositoryState.BRANCH_UPDATED,
        RepositoryState.BRANCH_UPDATED to RepositoryState.BRANCH_DELETED,
        RepositoryState.BRANCH_CREATED to RepositoryState.REPOSITORY_ERROR,
        RepositoryState.BRANCH_UPDATED to RepositoryState.REPOSITORY_ERROR,
    )

    /**
     * Reports whether the execution may move from [from] to [to].
     */
    fun allows(execution: ExecutionState, to: ExecutionState): Boolean =
        EXECUTION.contains(execution to to)

    /**
     * Reports whether the delivery may move from [from] to [to].
     */
    fun allows(delivery: DeliveryState, to: DeliveryState): Boolean =
        DELIVERY.contains(delivery to to)

    /**
     * Reports whether the repository may move from [from] to [to].
     */
    fun allows(repository: RepositoryState, to: RepositoryState): Boolean =
        REPOSITORY.contains(repository to to)
}
