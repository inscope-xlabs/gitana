package com.inscopexlabs.gitana.bbranch.domain

/**
 * Pure, declarative transition tables matching `bbranch/docs/pilot/design/transition-tables.md`
 * sections 1–5 (P3.1, PR-3, PR-8, LIF-1..6, ATT-1..5, STA-1..4, T-1..T-3).
 *
 * Every unlisted `(from, to)` pair is rejected by construction.
 */

private val OPERATOR_ONLY: Set<TransitionActor> = setOf(TransitionActor.OPERATOR)
private val SYSTEM_ONLY: Set<TransitionActor> = setOf(TransitionActor.SYSTEM)
private val EITHER_ACTOR: Set<TransitionActor> = setOf(TransitionActor.OPERATOR, TransitionActor.SYSTEM)

/**
 * Evidence supplied when validating a [TaskPhase] transition (P0.2 §1).
 */
data class PhaseTransitionContext(
    val profile: TaskProfile,
    val contractValidated: Boolean = false,
    val contractRevision: Int? = null,
    val contractDigest: String? = null,
    val dossierGateF1Passed: Boolean = false,
    val operatorMatchesCreator: Boolean = false,
    val operatorSubject: String? = null,
    val workspaceVerified: Boolean = false,
    val provisioningOperationIds: List<String> = emptyList(),
    val branchHeadSha: String? = null,
    val submissionId: String? = null,
    val acceptedWorkExists: Boolean = false,
    val dependenciesSatisfied: Boolean = false,
    val deliveryAuthorizationId: String? = null,
    val deliveryConfirmed: Boolean = false,
    val deliveryRecordId: String? = null,
    val hasUnresolvedDeliveryOperation: Boolean = false,
    val unresolvedDeliveryOperationIds: List<String> = emptyList(),
    val reason: String? = null,
)

/**
 * Evidence supplied when validating an [AttemptState] transition (P0.2 §2).
 */
data class AttemptTransitionContext(
    val profile: TaskProfile,
    val taskPhase: TaskPhase? = null,
    val handoffEvidenceId: String? = null,
    val progressReportId: String? = null,
    val submissionId: String? = null,
    val appValidationId: String? = null,
    val isAgentCompletionReportOnly: Boolean = false,
    val operatorSubject: String? = null,
    val boundCommitSha: String? = null,
    val gateTPassed: Boolean = false,
    val reason: String? = null,
)

/**
 * Evidence supplied when validating a [BranchState] transition (P0.2 §3).
 */
data class BranchTransitionContext(
    val readBackVerified: Boolean = false,
    val adoptionVerifiedRcv2: Boolean = false,
    val cleanupAuthorized: Boolean = false,
    val absenceVerified: Boolean = false,
    val reconciliationExplained: Boolean = false,
    val operatorResolved: Boolean = false,
    val observedHead: String? = null,
    val reason: String? = null,
)

/**
 * Evidence supplied when validating a [DeliveryLifecycleState] transition (P0.2 §4).
 */
data class DeliveryTransitionContext(
    val acceptedWorkExists: Boolean = false,
    val dependenciesSatisfied: Boolean = false,
    val intentJournalled: Boolean = false,
    val providerCallReturned: Boolean = false,
    val authoritativelyConfirmed: Boolean = false,
    val targetBranchMoved: Boolean = false,
    val rebuildAuthorized: Boolean = false,
    val reason: String? = null,
)

/**
 * Evidence supplied when validating an [OperationState] transition (P0.2 §5).
 */
data class OperationTransitionContext(
    val intentRecorded: Boolean = false,
    val effectConfirmed: Boolean = false,
    val confirmedFailure: Boolean = false,
    val restartOrUnconfirmable: Boolean = false,
    val reconciledWithProvider: Boolean = false,
    val operatorResolved: Boolean = false,
    val reason: String? = null,
)

/**
 * Transition rules for [TaskPhase] (P0.2 §1).
 */
object TaskPhaseTransitions {

    private data class Rule(
        val from: TaskPhase,
        val to: TaskPhase,
        val actors: Set<TransitionActor>,
        val check: (PhaseTransitionContext) -> TransitionError?,
    )

    private val rules: List<Rule> = listOf(
        Rule(TaskPhase.DRAFT, TaskPhase.FROZEN, OPERATOR_ONLY) { ctx ->
            when {
                !ctx.contractValidated ->
                    precondition("CONTRACT_NOT_VALIDATED", "Contract must validate before freezing (CON-4).")
                ctx.contractRevision == null || ctx.contractRevision < 1 ->
                    precondition("MISSING_CONTRACT_REVISION", "Contract revision must be recorded when freezing.")
                ctx.contractDigest.isNullOrBlank() ->
                    precondition("MISSING_CONTRACT_DIGEST", "Contract digest must be recorded when freezing.")
                ctx.operatorSubject.isNullOrBlank() ->
                    precondition("MISSING_OPERATOR_SUBJECT", "Verified operator subject is required to freeze.")
                ctx.profile == TaskProfile.DOSSIER && !ctx.dossierGateF1Passed ->
                    precondition("GATE_F1_FAILED", "Dossier profile requires gate F1 to pass before freezing.")
                ctx.profile == TaskProfile.DOSSIER && !ctx.operatorMatchesCreator ->
                    precondition("CREATOR_MISMATCH", "Dossier operator must match the contract creator.")
                else -> null
            }
        },
        Rule(TaskPhase.FROZEN, TaskPhase.ACTIVE, SYSTEM_ONLY) { ctx ->
            when {
                !ctx.workspaceVerified ->
                    precondition("WORKSPACE_NOT_VERIFIED", "Workspace must exist with all files read back and matching.")
                ctx.branchHeadSha.isNullOrBlank() ->
                    precondition("MISSING_HEAD_COMMIT", "Branch head commit SHA must be recorded when activating.")
                ctx.provisioningOperationIds.isEmpty() ->
                    precondition("MISSING_PROVISION_OPS", "Provisioning operation ids must be evidenced when activating.")
                else -> null
            }
        },
        Rule(TaskPhase.ACTIVE, TaskPhase.COLLECTING, SYSTEM_ONLY) { ctx ->
            if (ctx.submissionId.isNullOrBlank()) {
                precondition("MISSING_SUBMISSION_ID", "A submission id is required to enter COLLECTING.")
            } else {
                null
            }
        },
        Rule(TaskPhase.COLLECTING, TaskPhase.ACTIVE, EITHER_ACTOR) { ctx ->
            if (ctx.reason.isNullOrBlank()) {
                precondition("MISSING_REASON", "A reason is required to return from COLLECTING to ACTIVE.")
            } else {
                null
            }
        },
        Rule(TaskPhase.COLLECTING, TaskPhase.DELIVERING, OPERATOR_ONLY) { ctx ->
            when {
                !ctx.acceptedWorkExists ->
                    precondition("NO_ACCEPTED_WORK", "Accepted work must exist before entering DELIVERING.")
                !ctx.dependenciesSatisfied ->
                    precondition("DEPENDENCIES_UNSATISFIED", "Dependencies must be satisfied before entering DELIVERING.")
                ctx.deliveryAuthorizationId.isNullOrBlank() ->
                    precondition("MISSING_AUTHORIZATION", "Delivery authorisation record is required.")
                else -> null
            }
        },
        Rule(TaskPhase.DELIVERING, TaskPhase.COMPLETE, SYSTEM_ONLY) { ctx ->
            when {
                !ctx.deliveryConfirmed ->
                    precondition("DELIVERY_NOT_CONFIRMED", "Delivery must be confirmed from the authoritative source.")
                ctx.deliveryRecordId.isNullOrBlank() ->
                    precondition("MISSING_DELIVERY_RECORD", "Delivery record id is required to enter COMPLETE.")
                else -> null
            }
        },
        Rule(TaskPhase.DELIVERING, TaskPhase.COLLECTING, EITHER_ACTOR) { ctx ->
            if (ctx.reason.isNullOrBlank()) {
                precondition("MISSING_REASON", "A reason is required to leave DELIVERING back to COLLECTING.")
            } else {
                null
            }
        },
        Rule(TaskPhase.DRAFT, TaskPhase.ABORTED, OPERATOR_ONLY, ::requireReason),
        Rule(TaskPhase.FROZEN, TaskPhase.ABORTED, OPERATOR_ONLY, ::requireReason),
        Rule(TaskPhase.ACTIVE, TaskPhase.ABORTED, OPERATOR_ONLY, ::requireReason),
        Rule(TaskPhase.COLLECTING, TaskPhase.ABORTED, OPERATOR_ONLY, ::requireReason),
        Rule(TaskPhase.DELIVERING, TaskPhase.ABORTED, OPERATOR_ONLY) { ctx ->
            when {
                ctx.hasUnresolvedDeliveryOperation || ctx.unresolvedDeliveryOperationIds.isNotEmpty() ->
                    TransitionError.OperationInProgress(
                        taskId = "",
                        operationIds = ctx.unresolvedDeliveryOperationIds,
                    )
                ctx.reason.isNullOrBlank() ->
                    precondition("MISSING_REASON", "A reason is required to abort a task.")
                else -> null
            }
        },
    )

    val permittedPairs: Set<Pair<TaskPhase, TaskPhase>> = rules.map { it.from to it.to }.toSet()

    fun validateCreation(actor: TransitionActor): TransitionError? =
        if (actor == TransitionActor.OPERATOR) {
            null
        } else {
            TransitionError.ActorNotPermitted(
                dimension = TransitionDimension.TASK_PHASE,
                from = "(new)",
                to = TaskPhase.DRAFT.wireName,
                actor = actor,
                allowedActors = OPERATOR_ONLY,
            )
        }

    fun validate(
        from: TaskPhase,
        to: TaskPhase,
        actor: TransitionActor,
        context: PhaseTransitionContext,
        taskId: String = "",
    ): TransitionError? {
        if (from.isTerminal) {
            return TransitionError.TerminalStateImmutable(TransitionDimension.TASK_PHASE, from.wireName)
        }
        val rule = rules.firstOrNull { it.from == from && it.to == to }
            ?: return TransitionError.IllegalTransition(TransitionDimension.TASK_PHASE, from.wireName, to.wireName)
        if (actor !in rule.actors) {
            return TransitionError.ActorNotPermitted(
                dimension = TransitionDimension.TASK_PHASE,
                from = from.wireName,
                to = to.wireName,
                actor = actor,
                allowedActors = rule.actors,
            )
        }
        val err = rule.check(context)
        return if (err is TransitionError.OperationInProgress && taskId.isNotEmpty()) {
            err.copy(taskId = taskId)
        } else {
            err
        }
    }

    private fun requireReason(ctx: PhaseTransitionContext): TransitionError? =
        if (ctx.reason.isNullOrBlank()) {
            precondition("MISSING_REASON", "A reason is required to abort a task.")
        } else {
            null
        }

    private fun precondition(code: String, message: String): TransitionError =
        TransitionError.PreconditionFailed(TransitionDimension.TASK_PHASE, code, message)
}

/**
 * Transition rules for [AttemptState] (P0.2 §2, ATT-1..5).
 */
object AttemptStateTransitions {

    private data class Rule(
        val from: AttemptState,
        val to: AttemptState,
        val actors: Set<TransitionActor>,
        val dossierOnly: Boolean = false,
        val check: (AttemptTransitionContext) -> TransitionError?,
    )

    private val forwardRules: List<Rule> = listOf(
        Rule(AttemptState.ISSUED, AttemptState.IN_PROGRESS, SYSTEM_ONLY) { ctx ->
            if (ctx.progressReportId.isNullOrBlank()) {
                precondition("MISSING_PROGRESS_REPORT", "An agent progress report is required to enter IN_PROGRESS.")
            } else {
                null
            }
        },
        Rule(AttemptState.ISSUED, AttemptState.SUBMITTED, SYSTEM_ONLY, check = ::requireSubmission),
        Rule(AttemptState.IN_PROGRESS, AttemptState.SUBMITTED, SYSTEM_ONLY, check = ::requireSubmission),
        Rule(AttemptState.SUBMITTED, AttemptState.VALIDATED, SYSTEM_ONLY) { ctx ->
            when {
                ctx.isAgentCompletionReportOnly ->
                    precondition(
                        "AGENT_REPORT_NOT_VALIDATION",
                        "An agent completion report is evidence only and never yields VALIDATED (ATT-5).",
                    )
                ctx.appValidationId.isNullOrBlank() ->
                    precondition("MISSING_VALIDATION_EVIDENCE", "App validation record id is required to enter VALIDATED.")
                else -> null
            }
        },
        Rule(AttemptState.SUBMITTED, AttemptState.REJECTED, EITHER_ACTOR, check = ::requireReason),
        Rule(AttemptState.VALIDATED, AttemptState.SIGNED_OFF, OPERATOR_ONLY) { ctx ->
            when {
                ctx.operatorSubject.isNullOrBlank() ->
                    precondition("MISSING_OPERATOR_SUBJECT", "Authenticated operator subject is required for sign-off.")
                ctx.boundCommitSha.isNullOrBlank() ->
                    precondition("MISSING_BOUND_SHA", "Sign-off must bind to an exact submitted SHA (gate T1).")
                else -> null
            }
        },
        Rule(AttemptState.SIGNED_OFF, AttemptState.QUEUED, SYSTEM_ONLY, dossierOnly = true) { null },
        Rule(AttemptState.QUEUED, AttemptState.TRANSFERRED, SYSTEM_ONLY, dossierOnly = true) { ctx ->
            if (!ctx.gateTPassed) {
                precondition("GATE_T_FAILED", "Dossier transfer requires gate T to pass.")
            } else {
                null
            }
        },
        Rule(AttemptState.QUEUED, AttemptState.CONFLICT, SYSTEM_ONLY, dossierOnly = true) { null },
    )

    private val endRules: List<Rule> = AttemptState.entries
        .filter { it.isOpen }
        .flatMap { openState ->
            AttemptState.END_STATES_FROM_ANY_OPEN.map { endState ->
                Rule(openState, endState, EITHER_ACTOR, check = ::requireReason)
            }
        }

    private val rules: List<Rule> = forwardRules + endRules

    val permittedPairs: Set<Pair<AttemptState, AttemptState>> = rules.map { it.from to it.to }.toSet()

    /** Validates creating a new attempt in [AttemptState.ISSUED] (P0.2 §2 row 1). */
    fun validateIssue(
        actor: TransitionActor,
        taskPhase: TaskPhase,
        handoffEvidenceId: String?,
    ): TransitionError? {
        if (actor != TransitionActor.SYSTEM) {
            return TransitionError.ActorNotPermitted(
                dimension = TransitionDimension.ATTEMPT,
                from = "(new)",
                to = AttemptState.ISSUED.wireName,
                actor = actor,
                allowedActors = SYSTEM_ONLY,
            )
        }
        if (taskPhase != TaskPhase.ACTIVE) {
            return precondition(
                "TASK_NOT_ACTIVE",
                "Attempts may only be issued when the task is ACTIVE (was ${taskPhase.wireName}).",
            )
        }
        if (handoffEvidenceId.isNullOrBlank()) {
            return precondition(
                "MISSING_HANDOFF_EVIDENCE",
                "An attempt requires an evidenced handoff record (spec §14.2).",
            )
        }
        return null
    }

    fun validate(
        from: AttemptState,
        to: AttemptState,
        actor: TransitionActor,
        context: AttemptTransitionContext,
    ): TransitionError? {
        if (from.isTerminal) {
            return TransitionError.TerminalStateImmutable(TransitionDimension.ATTEMPT, from.wireName)
        }
        val rule = rules.firstOrNull { it.from == from && it.to == to }
            ?: return TransitionError.IllegalTransition(TransitionDimension.ATTEMPT, from.wireName, to.wireName)
        if (rule.dossierOnly && context.profile != TaskProfile.DOSSIER) {
            return TransitionError.ProfileNotPermitted(
                dimension = TransitionDimension.ATTEMPT,
                profile = context.profile,
                targetState = to.wireName,
                message = "Attempt state '${to.wireName}' is only valid for the dossier profile (ATT-3).",
            )
        }
        if (actor !in rule.actors) {
            return TransitionError.ActorNotPermitted(
                dimension = TransitionDimension.ATTEMPT,
                from = from.wireName,
                to = to.wireName,
                actor = actor,
                allowedActors = rule.actors,
            )
        }
        return rule.check(context)
    }

    private fun requireSubmission(ctx: AttemptTransitionContext): TransitionError? =
        if (ctx.submissionId.isNullOrBlank()) {
            precondition("MISSING_SUBMISSION_ID", "A submission id is required to enter SUBMITTED.")
        } else {
            null
        }

    private fun requireReason(ctx: AttemptTransitionContext): TransitionError? =
        if (ctx.reason.isNullOrBlank()) {
            precondition("MISSING_REASON", "A reason is required for this attempt transition.")
        } else {
            null
        }

    private fun precondition(code: String, message: String): TransitionError =
        TransitionError.PreconditionFailed(TransitionDimension.ATTEMPT, code, message)
}

/**
 * Transition rules for [BranchState] (P0.2 §3, LIF-3, RCV-2, T-2).
 */
object BranchStateTransitions {

    private data class Rule(
        val from: BranchState,
        val to: BranchState,
        val actors: Set<TransitionActor>,
        val check: (BranchTransitionContext) -> TransitionError?,
    )

    private val rules: List<Rule> = buildList {
        add(
            Rule(BranchState.ABSENT, BranchState.PRESENT, SYSTEM_ONLY) { ctx ->
                when {
                    !ctx.readBackVerified ->
                        precondition("READ_BACK_REQUIRED", "Branch must be read back from the provider before PRESENT.")
                    !ctx.adoptionVerifiedRcv2 ->
                        precondition("RCV2_REQUIRED", "Created or adopted branch must satisfy RCV-2 verification.")
                    else -> null
                }
            },
        )
        add(
            Rule(BranchState.PRESENT, BranchState.DELETED, OPERATOR_ONLY) { ctx ->
                when {
                    !ctx.cleanupAuthorized ->
                        precondition("CLEANUP_NOT_AUTHORIZED", "Operator cleanup authorisation is required (LIF-3).")
                    !ctx.absenceVerified ->
                        precondition("ABSENCE_NOT_VERIFIED", "Branch absence must be verified on the provider (LIF-3).")
                    else -> null
                }
            },
        )
        // T-2 default: MISMATCH may be entered from any other repository state.
        listOf(BranchState.ABSENT, BranchState.PRESENT, BranchState.DELETED, BranchState.UNKNOWN).forEach { from ->
            add(Rule(from, BranchState.MISMATCH, SYSTEM_ONLY) { null })
        }
        // T-2 default: UNKNOWN may be entered from any other repository state.
        BranchState.entries.filter { it != BranchState.UNKNOWN }.forEach { from ->
            add(Rule(from, BranchState.UNKNOWN, SYSTEM_ONLY) { null })
        }
        listOf(BranchState.MISMATCH, BranchState.UNKNOWN).forEach { from ->
            listOf(BranchState.PRESENT, BranchState.ABSENT, BranchState.DELETED).forEach { to ->
                add(
                    Rule(from, to, SYSTEM_ONLY) { ctx ->
                        if (!ctx.reconciliationExplained && !ctx.operatorResolved) {
                            precondition(
                                "RECONCILIATION_REQUIRED",
                                "Reconciliation with the provider or operator resolution is required.",
                            )
                        } else {
                            null
                        }
                    },
                )
            }
        }
    }

    val permittedPairs: Set<Pair<BranchState, BranchState>> = rules.map { it.from to it.to }.toSet()

    fun validate(
        from: BranchState,
        to: BranchState,
        actor: TransitionActor,
        context: BranchTransitionContext,
    ): TransitionError? {
        val rule = rules.firstOrNull { it.from == from && it.to == to }
            ?: return TransitionError.IllegalTransition(TransitionDimension.BRANCH, from.wireName, to.wireName)
        if (actor !in rule.actors) {
            return TransitionError.ActorNotPermitted(
                dimension = TransitionDimension.BRANCH,
                from = from.wireName,
                to = to.wireName,
                actor = actor,
                allowedActors = rule.actors,
            )
        }
        return rule.check(context)
    }

    private fun precondition(code: String, message: String): TransitionError =
        TransitionError.PreconditionFailed(TransitionDimension.BRANCH, code, message)
}

/**
 * Transition rules for [DeliveryLifecycleState] (P0.2 §4, PR-6, STA-4).
 */
object DeliveryStateTransitions {

    private data class Rule(
        val from: DeliveryLifecycleState,
        val to: DeliveryLifecycleState,
        val actors: Set<TransitionActor>,
        val check: (DeliveryTransitionContext) -> TransitionError?,
    )

    private val rules: List<Rule> = listOf(
        Rule(DeliveryLifecycleState.NOT_STARTED, DeliveryLifecycleState.AUTHORIZED, OPERATOR_ONLY) { ctx ->
            when {
                !ctx.acceptedWorkExists ->
                    precondition("NO_ACCEPTED_WORK", "Accepted work must exist before authorising delivery.")
                !ctx.dependenciesSatisfied ->
                    precondition("DEPENDENCIES_UNSATISFIED", "Dependencies must be satisfied before authorising delivery.")
                else -> null
            }
        },
        Rule(DeliveryLifecycleState.AUTHORIZED, DeliveryLifecycleState.PUBLISHING, SYSTEM_ONLY) { ctx ->
            if (!ctx.intentJournalled) {
                precondition("INTENT_NOT_JOURNALLED", "Operation intent must be journalled before publishing (PR-6).")
            } else {
                null
            }
        },
        Rule(DeliveryLifecycleState.PUBLISHING, DeliveryLifecycleState.PUBLISHED_UNVERIFIED, SYSTEM_ONLY) { ctx ->
            if (!ctx.providerCallReturned) {
                precondition("CALL_NOT_RETURNED", "Provider call must return before PUBLISHED_UNVERIFIED.")
            } else {
                null
            }
        },
        Rule(DeliveryLifecycleState.PUBLISHED_UNVERIFIED, DeliveryLifecycleState.DELIVERED, SYSTEM_ONLY) { ctx ->
            if (!ctx.authoritativelyConfirmed) {
                precondition("NOT_CONFIRMED", "Result must be confirmed from the authoritative source before DELIVERED.")
            } else {
                null
            }
        },
        Rule(DeliveryLifecycleState.PUBLISHING, DeliveryLifecycleState.FAILED, SYSTEM_ONLY, check = ::requireReason),
        Rule(DeliveryLifecycleState.PUBLISHED_UNVERIFIED, DeliveryLifecycleState.FAILED, SYSTEM_ONLY, check = ::requireReason),
        Rule(DeliveryLifecycleState.AUTHORIZED, DeliveryLifecycleState.PAUSED_STALE_BASE, SYSTEM_ONLY) { ctx ->
            if (!ctx.targetBranchMoved) {
                precondition("BASE_NOT_STALE", "PAUSED_STALE_BASE requires evidence that the target branch moved (STA-4).")
            } else {
                null
            }
        },
        Rule(DeliveryLifecycleState.PUBLISHING, DeliveryLifecycleState.PAUSED_STALE_BASE, SYSTEM_ONLY) { ctx ->
            if (!ctx.targetBranchMoved) {
                precondition("BASE_NOT_STALE", "PAUSED_STALE_BASE requires evidence that the target branch moved (STA-4).")
            } else {
                null
            }
        },
        Rule(DeliveryLifecycleState.PAUSED_STALE_BASE, DeliveryLifecycleState.AUTHORIZED, OPERATOR_ONLY) { ctx ->
            if (!ctx.rebuildAuthorized) {
                precondition("REBUILD_NOT_AUTHORIZED", "Operator must explicitly authorise rebuild after stale base (STA-4).")
            } else {
                null
            }
        },
        Rule(DeliveryLifecycleState.FAILED, DeliveryLifecycleState.AUTHORIZED, OPERATOR_ONLY) { ctx ->
            if (!ctx.acceptedWorkExists) {
                precondition("NO_ACCEPTED_WORK", "Accepted work must exist to authorise a new delivery.")
            } else {
                null
            }
        },
    )

    val permittedPairs: Set<Pair<DeliveryLifecycleState, DeliveryLifecycleState>> =
        rules.map { it.from to it.to }.toSet()

    fun validate(
        from: DeliveryLifecycleState,
        to: DeliveryLifecycleState,
        actor: TransitionActor,
        context: DeliveryTransitionContext,
    ): TransitionError? {
        val rule = rules.firstOrNull { it.from == from && it.to == to }
            ?: return TransitionError.IllegalTransition(TransitionDimension.DELIVERY, from.wireName, to.wireName)
        if (actor !in rule.actors) {
            return TransitionError.ActorNotPermitted(
                dimension = TransitionDimension.DELIVERY,
                from = from.wireName,
                to = to.wireName,
                actor = actor,
                allowedActors = rule.actors,
            )
        }
        return rule.check(context)
    }

    private fun requireReason(ctx: DeliveryTransitionContext): TransitionError? =
        if (ctx.reason.isNullOrBlank()) {
            precondition("MISSING_REASON", "A reason is required for a failed delivery.")
        } else {
            null
        }

    private fun precondition(code: String, message: String): TransitionError =
        TransitionError.PreconditionFailed(TransitionDimension.DELIVERY, code, message)
}

/**
 * Transition rules for [OperationState] (P0.2 §5, PR-6, PR-7, STA-1, STA-2).
 */
object OperationStateTransitions {

    private data class Rule(
        val from: OperationState,
        val to: OperationState,
        val actors: Set<TransitionActor>,
        val check: (OperationTransitionContext) -> TransitionError?,
    )

    private val rules: List<Rule> = listOf(
        Rule(OperationState.PLANNED, OperationState.STARTED, SYSTEM_ONLY) { ctx ->
            if (!ctx.intentRecorded) {
                precondition("INTENT_NOT_RECORDED", "Durable intent must be recorded before STARTED (PR-6).")
            } else {
                null
            }
        },
        Rule(OperationState.STARTED, OperationState.SUCCEEDED, SYSTEM_ONLY) { ctx ->
            if (!ctx.effectConfirmed) {
                precondition("EFFECT_NOT_CONFIRMED", "External effect must be confirmed before SUCCEEDED.")
            } else {
                null
            }
        },
        Rule(OperationState.STARTED, OperationState.FAILED, SYSTEM_ONLY) { ctx ->
            if (!ctx.confirmedFailure) {
                precondition("FAILURE_NOT_CONFIRMED", "Failure must be confirmed before FAILED.")
            } else {
                null
            }
        },
        Rule(OperationState.STARTED, OperationState.OUTCOME_UNKNOWN, SYSTEM_ONLY) { ctx ->
            if (!ctx.restartOrUnconfirmable) {
                precondition("UNCERTAINTY_NOT_EVIDENCED", "OUTCOME_UNKNOWN requires restart or unconfirmable result (PR-7).")
            } else {
                null
            }
        },
        Rule(OperationState.OUTCOME_UNKNOWN, OperationState.SUCCEEDED, EITHER_ACTOR) { ctx ->
            if (!ctx.reconciledWithProvider && !ctx.operatorResolved) {
                precondition("RESOLUTION_REQUIRED", "Reconciliation or operator resolution is required (STA-2).")
            } else {
                null
            }
        },
        Rule(OperationState.OUTCOME_UNKNOWN, OperationState.FAILED, EITHER_ACTOR) { ctx ->
            if (!ctx.reconciledWithProvider && !ctx.operatorResolved) {
                precondition("RESOLUTION_REQUIRED", "Reconciliation or operator resolution is required (STA-2).")
            } else {
                null
            }
        },
        Rule(OperationState.OUTCOME_UNKNOWN, OperationState.ABANDONED, EITHER_ACTOR) { ctx ->
            when {
                !ctx.reconciledWithProvider && !ctx.operatorResolved ->
                    precondition("RESOLUTION_REQUIRED", "Reconciliation or operator resolution is required (STA-2).")
                ctx.reason.isNullOrBlank() ->
                    precondition("MISSING_REASON", "A reason is required to abandon an operation.")
                else -> null
            }
        },
        Rule(OperationState.PLANNED, OperationState.ABANDONED, OPERATOR_ONLY, check = ::requireReason),
        Rule(OperationState.STARTED, OperationState.ABANDONED, OPERATOR_ONLY, check = ::requireReason),
    )

    val permittedPairs: Set<Pair<OperationState, OperationState>> =
        rules.map { it.from to it.to }.toSet()

    fun validateInitial(target: OperationState, actor: TransitionActor, intentRecorded: Boolean): TransitionError? {
        if (actor != TransitionActor.SYSTEM) {
            return TransitionError.ActorNotPermitted(
                dimension = TransitionDimension.OPERATION,
                from = "(new)",
                to = target.wireName,
                actor = actor,
                allowedActors = SYSTEM_ONLY,
            )
        }
        return when (target) {
            OperationState.PLANNED -> null
            OperationState.STARTED -> if (intentRecorded) {
                null
            } else {
                precondition("INTENT_NOT_RECORDED", "Durable intent must be recorded before STARTED (PR-6).")
            }
            else -> TransitionError.IllegalTransition(
                dimension = TransitionDimension.OPERATION,
                from = "(new)",
                to = target.wireName,
            )
        }
    }

    fun validate(
        from: OperationState,
        to: OperationState,
        actor: TransitionActor,
        context: OperationTransitionContext,
    ): TransitionError? {
        if (from.isTerminal) {
            return TransitionError.TerminalStateImmutable(TransitionDimension.OPERATION, from.wireName)
        }
        val rule = rules.firstOrNull { it.from == from && it.to == to }
            ?: return TransitionError.IllegalTransition(TransitionDimension.OPERATION, from.wireName, to.wireName)
        if (actor !in rule.actors) {
            return TransitionError.ActorNotPermitted(
                dimension = TransitionDimension.OPERATION,
                from = from.wireName,
                to = to.wireName,
                actor = actor,
                allowedActors = rule.actors,
            )
        }
        return rule.check(context)
    }

    private fun requireReason(ctx: OperationTransitionContext): TransitionError? =
        if (ctx.reason.isNullOrBlank()) {
            precondition("MISSING_REASON", "A reason is required to abandon an operation.")
        } else {
            null
        }

    private fun precondition(code: String, message: String): TransitionError =
        TransitionError.PreconditionFailed(TransitionDimension.OPERATION, code, message)
}
