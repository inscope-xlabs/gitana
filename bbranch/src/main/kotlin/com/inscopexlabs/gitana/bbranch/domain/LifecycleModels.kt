package com.inscopexlabs.gitana.bbranch.domain

/**
 * Canonical domain lifecycle enums and error types for Build Branch (P3.1, spec §7, P0.2).
 *
 * Pure Kotlin: zero Android, Room, Compose, or GitHub dependencies.
 * Matches `bbranch/docs/pilot/design/transition-tables.md` sections 1–5.
 */

enum class TaskProfile(val wireName: String) {
    SINGLE_BRANCH("single_branch"),
    DOSSIER("dossier"),
    ;

    companion object {
        fun fromWire(value: String?): TaskProfile? =
            entries.firstOrNull { it.wireName == value || it.name.equals(value, ignoreCase = true) }
    }
}

enum class TransitionActor(val wireName: String) {
    OPERATOR("operator"),
    SYSTEM("system"),
    ;

    companion object {
        fun fromWire(value: String?): TransitionActor? =
            entries.firstOrNull { it.wireName == value || it.name.equals(value, ignoreCase = true) }
    }
}

/**
 * Seven canonical task phases common to both profiles (spec §7.1, P0.2 §1).
 * [COMPLETE] and [ABORTED] are terminal (LIF-1). Archive is a flag, not a phase (LIF-2).
 */
enum class TaskPhase(val wireName: String) {
    DRAFT("DRAFT"),
    FROZEN("FROZEN"),
    ACTIVE("ACTIVE"),
    COLLECTING("COLLECTING"),
    DELIVERING("DELIVERING"),
    COMPLETE("COMPLETE"),
    ABORTED("ABORTED"),
    ;

    val isTerminal: Boolean
        get() = this == COMPLETE || this == ABORTED

    companion object {
        fun fromWire(value: String?): TaskPhase? =
            entries.firstOrNull { it.wireName == value || it.name == value }
    }
}

/**
 * Canonical execution attempt states (spec §7.2, P0.2 §2).
 * Ended attempts are immutable; a retry is always a new attempt (ATT-2).
 */
enum class AttemptState(val wireName: String) {
    ISSUED("ISSUED"),
    IN_PROGRESS("IN_PROGRESS"),
    SUBMITTED("SUBMITTED"),
    VALIDATED("VALIDATED"),
    REJECTED("REJECTED"),
    SIGNED_OFF("SIGNED_OFF"),
    QUEUED("QUEUED"),
    TRANSFERRED("TRANSFERRED"),
    CONFLICT("CONFLICT"),
    EXPIRED("EXPIRED"),
    REVOKED("REVOKED"),
    CANCELLED("CANCELLED"),
    FAILED("FAILED"),
    SUPERSEDED("SUPERSEDED"),
    ;

    val isTerminal: Boolean
        get() = this in TERMINAL_STATES

    val isOpen: Boolean
        get() = !isTerminal

    companion object {
        val TERMINAL_STATES: Set<AttemptState> = setOf(
            REJECTED,
            CONFLICT,
            EXPIRED,
            REVOKED,
            CANCELLED,
            FAILED,
            SUPERSEDED,
            TRANSFERRED,
        )

        val END_STATES_FROM_ANY_OPEN: Set<AttemptState> = setOf(
            EXPIRED,
            REVOKED,
            CANCELLED,
            FAILED,
            SUPERSEDED,
        )

        fun fromWire(value: String?): AttemptState? =
            entries.firstOrNull { it.wireName == value || it.name == value }
    }
}

/**
 * Canonical repository branch states mirrored from the provider (spec §7.3, P0.2 §3).
 */
enum class BranchState(val wireName: String) {
    ABSENT("ABSENT"),
    PRESENT("PRESENT"),
    DELETED("DELETED"),
    MISMATCH("MISMATCH"),
    UNKNOWN("UNKNOWN"),
    ;

    companion object {
        fun fromWire(value: String?): BranchState? =
            entries.firstOrNull { it.wireName == value || it.name == value }
    }
}

/**
 * Canonical delivery states (spec §7.4, P0.2 §4).
 */
enum class DeliveryLifecycleState(val wireName: String) {
    NOT_STARTED("NOT_STARTED"),
    AUTHORIZED("AUTHORIZED"),
    PUBLISHING("PUBLISHING"),
    PUBLISHED_UNVERIFIED("PUBLISHED_UNVERIFIED"),
    DELIVERED("DELIVERED"),
    FAILED("FAILED"),
    PAUSED_STALE_BASE("PAUSED_STALE_BASE"),
    ;

    companion object {
        fun fromWire(value: String?): DeliveryLifecycleState? =
            entries.firstOrNull { it.wireName == value || it.name == value }
    }
}

/**
 * Canonical operation states (spec §7.5, P0.2 §5).
 * Resolution dispositions (`observed`, `adopted`, `operator_resolved`, `restart`) are stored
 * beside this state, never inside it (STA-1).
 */
enum class OperationState(val wireName: String) {
    PLANNED("PLANNED"),
    STARTED("STARTED"),
    SUCCEEDED("SUCCEEDED"),
    FAILED("FAILED"),
    OUTCOME_UNKNOWN("OUTCOME_UNKNOWN"),
    ABANDONED("ABANDONED"),
    ;

    val isTerminal: Boolean
        get() = this == SUCCEEDED || this == FAILED || this == ABANDONED

    companion object {
        fun fromWire(value: String?): OperationState? =
            entries.firstOrNull { it.wireName == value || it.name == value }
    }
}

/**
 * Dimension names carried in structured [TransitionError] values and audit payloads.
 */
enum class TransitionDimension(val wireName: String) {
    TASK_PHASE("task_phase"),
    ATTEMPT("attempt"),
    BRANCH("branch"),
    DELIVERY("delivery"),
    OPERATION("operation"),
    ARCHIVE("archive"),
}

/**
 * Typed outcome of any call through the transition boundary or pure rule validation.
 */
sealed interface TransitionResult<out T> {
    data class Applied<T>(val value: T) : TransitionResult<T>
    data class Rejected(val error: TransitionError) : TransitionResult<Nothing>
}

/**
 * Exhaustive, structured errors returned when a transition or command is refused (S2).
 */
sealed class TransitionError {
    abstract val message: String

    data class TaskNotFound(val taskId: String) : TransitionError() {
        override val message: String = "Task '$taskId' was not found."
    }

    data class EntityNotFound(
        val dimension: TransitionDimension,
        val taskId: String,
        val entityId: String,
    ) : TransitionError() {
        override val message: String =
            "${dimension.wireName} '$entityId' for task '$taskId' was not found."
    }

    data class VersionConflict(
        val taskId: String,
        val expectedVersion: Long,
        val actualVersion: Long?,
    ) : TransitionError() {
        override val message: String =
            "Record version conflict for task '$taskId': expected $expectedVersion, actual ${actualVersion ?: "missing"}."
    }

    data class PhaseMismatch(
        val taskId: String,
        val expectedPhase: TaskPhase,
        val actualPhase: TaskPhase?,
        val rawPhase: String,
    ) : TransitionError() {
        override val message: String =
            "Phase mismatch for task '$taskId': expected ${expectedPhase.wireName}, actual ${actualPhase?.wireName ?: rawPhase}."
    }

    data class StateMismatch(
        val dimension: TransitionDimension,
        val taskId: String,
        val entityId: String,
        val expectedState: String,
        val actualState: String,
    ) : TransitionError() {
        override val message: String =
            "State mismatch for ${dimension.wireName} '$entityId' in task '$taskId': expected $expectedState, actual $actualState."
    }

    data class TerminalStateImmutable(
        val dimension: TransitionDimension,
        val currentState: String,
    ) : TransitionError() {
        override val message: String =
            "${dimension.wireName} is in terminal state '$currentState' and cannot be modified."
    }

    data class IllegalTransition(
        val dimension: TransitionDimension,
        val from: String,
        val to: String,
        override val message: String =
            "Transition ${dimension.wireName} from '$from' to '$to' is not permitted.",
    ) : TransitionError()

    data class ActorNotPermitted(
        val dimension: TransitionDimension,
        val from: String,
        val to: String,
        val actor: TransitionActor,
        val allowedActors: Set<TransitionActor>,
    ) : TransitionError() {
        override val message: String =
            "Actor '${actor.wireName}' cannot transition ${dimension.wireName} from '$from' to '$to'; allowed: ${
                allowedActors.joinToString { it.wireName }
            }."
    }

    data class PreconditionFailed(
        val dimension: TransitionDimension,
        val code: String,
        override val message: String,
    ) : TransitionError()

    data class ProfileNotPermitted(
        val dimension: TransitionDimension,
        val profile: TaskProfile,
        val targetState: String,
        override val message: String =
            "State '$targetState' on ${dimension.wireName} is not permitted for profile '${profile.wireName}'.",
    ) : TransitionError()

    data class OperationInProgress(
        val taskId: String,
        val operationIds: List<String>,
    ) : TransitionError() {
        override val message: String =
            "Task '$taskId' cannot abort while delivery operation(s) are STARTED or OUTCOME_UNKNOWN: ${
                operationIds.joinToString()
            }."
    }

    data class InvalidInput(
        override val message: String,
    ) : TransitionError()
}
