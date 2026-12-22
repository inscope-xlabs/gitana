package com.inscopexlabs.gitana.bbranch.domain

import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.provision.OperationOutcomeState
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.state.RepositoryState
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exhaustive unit tests for P3.1 domain transition tables (P0.2 §1–§6).
 *
 * Tests every `(from, to)` pair in the Cartesian product of each dimension:
 * - listed pairs succeed with valid actor and preconditions
 * - unlisted pairs are rejected
 */
class TransitionRulesTest {

    @Test
    fun taskPhase_allPermittedAndUnlistedPairs() {
        val validContext = PhaseTransitionContext(
            profile = TaskProfile.SINGLE_BRANCH,
            contractValidated = true,
            contractRevision = 1,
            contractDigest = "a".repeat(64),
            dossierGateF1Passed = true,
            operatorMatchesCreator = true,
            operatorSubject = "github:1:op",
            workspaceVerified = true,
            provisioningOperationIds = listOf("op-create-branch"),
            branchHeadSha = "b".repeat(40),
            submissionId = "sub-1",
            acceptedWorkExists = true,
            dependenciesSatisfied = true,
            deliveryAuthorizationId = "auth-1",
            deliveryConfirmed = true,
            deliveryRecordId = "del-1",
            reason = "test reason",
        )
        val actorFor: (TaskPhase, TaskPhase) -> TransitionActor = { from, to ->
            when (from to to) {
                TaskPhase.DRAFT to TaskPhase.FROZEN,
                TaskPhase.COLLECTING to TaskPhase.DELIVERING,
                -> TransitionActor.OPERATOR
                else -> if (to == TaskPhase.ABORTED) TransitionActor.OPERATOR else TransitionActor.SYSTEM
            }
        }

        for (from in TaskPhase.entries) {
            for (to in TaskPhase.entries) {
                val err = TaskPhaseTransitions.validate(
                    from = from,
                    to = to,
                    actor = actorFor(from, to),
                    context = validContext,
                )
                if ((from to to) in TaskPhaseTransitions.permittedPairs) {
                    assertNull("Expected $from -> $to to be permitted, got $err", err)
                } else {
                    assertNotNull("Expected unlisted $from -> $to to be rejected", err)
                    if (from.isTerminal) {
                        assertTrue(
                            "Expected TerminalStateImmutable for $from -> $to, got $err",
                            err is TransitionError.TerminalStateImmutable,
                        )
                    } else {
                        assertTrue(
                            "Expected IllegalTransition for $from -> $to, got $err",
                            err is TransitionError.IllegalTransition,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun taskPhase_actorAndPreconditionGuards() {
        val fullCtx = PhaseTransitionContext(
            profile = TaskProfile.DOSSIER,
            contractValidated = true,
            contractRevision = 1,
            contractDigest = "a".repeat(64),
            dossierGateF1Passed = true,
            operatorMatchesCreator = true,
            operatorSubject = "github:1:op",
            reason = "aborting",
        )

        // System cannot freeze
        assertTrue(
            TaskPhaseTransitions.validate(TaskPhase.DRAFT, TaskPhase.FROZEN, TransitionActor.SYSTEM, fullCtx)
                is TransitionError.ActorNotPermitted,
        )
        // Dossier freeze requires F1 and creator match
        assertTrue(
            TaskPhaseTransitions.validate(
                TaskPhase.DRAFT,
                TaskPhase.FROZEN,
                TransitionActor.OPERATOR,
                fullCtx.copy(dossierGateF1Passed = false),
            ) is TransitionError.PreconditionFailed,
        )
        assertTrue(
            TaskPhaseTransitions.validate(
                TaskPhase.DRAFT,
                TaskPhase.FROZEN,
                TransitionActor.OPERATOR,
                fullCtx.copy(operatorMatchesCreator = false),
            ) is TransitionError.PreconditionFailed,
        )
        // DELIVERING -> ABORTED blocked when unresolved delivery op exists
        assertTrue(
            TaskPhaseTransitions.validate(
                TaskPhase.DELIVERING,
                TaskPhase.ABORTED,
                TransitionActor.OPERATOR,
                fullCtx.copy(
                    hasUnresolvedDeliveryOperation = true,
                    unresolvedDeliveryOperationIds = listOf("op-del-1"),
                ),
                taskId = "task-1",
            ) is TransitionError.OperationInProgress,
        )
    }

    @Test
    fun attemptState_allPermittedAndUnlistedPairs() {
        val validContext = AttemptTransitionContext(
            profile = TaskProfile.DOSSIER,
            taskPhase = TaskPhase.ACTIVE,
            handoffEvidenceId = "handoff-1",
            progressReportId = "prog-1",
            submissionId = "sub-1",
            appValidationId = "val-1",
            operatorSubject = "github:1:op",
            boundCommitSha = "c".repeat(40),
            gateTPassed = true,
            reason = "end reason",
        )
        val actorFor: (AttemptState, AttemptState) -> TransitionActor = { from, to ->
            if (from == AttemptState.VALIDATED && to == AttemptState.SIGNED_OFF) {
                TransitionActor.OPERATOR
            } else {
                TransitionActor.SYSTEM
            }
        }

        for (from in AttemptState.entries) {
            for (to in AttemptState.entries) {
                val err = AttemptStateTransitions.validate(
                    from = from,
                    to = to,
                    actor = actorFor(from, to),
                    context = validContext,
                )
                if ((from to to) in AttemptStateTransitions.permittedPairs) {
                    assertNull("Expected $from -> $to to be permitted, got $err", err)
                } else {
                    assertNotNull("Expected unlisted $from -> $to to be rejected", err)
                    if (from.isTerminal) {
                        assertTrue(err is TransitionError.TerminalStateImmutable)
                    } else {
                        assertTrue(err is TransitionError.IllegalTransition)
                    }
                }
            }
        }
    }

    @Test
    fun attemptState_profileAndEvidenceGuards() {
        // ATT-3: single_branch cannot enter QUEUED, TRANSFERRED, or CONFLICT
        val singleCtx = AttemptTransitionContext(
            profile = TaskProfile.SINGLE_BRANCH,
            gateTPassed = true,
        )
        assertTrue(
            AttemptStateTransitions.validate(AttemptState.SIGNED_OFF, AttemptState.QUEUED, TransitionActor.SYSTEM, singleCtx)
                is TransitionError.ProfileNotPermitted,
        )
        assertTrue(
            AttemptStateTransitions.validate(AttemptState.QUEUED, AttemptState.TRANSFERRED, TransitionActor.SYSTEM, singleCtx)
                is TransitionError.ProfileNotPermitted,
        )
        assertTrue(
            AttemptStateTransitions.validate(AttemptState.QUEUED, AttemptState.CONFLICT, TransitionActor.SYSTEM, singleCtx)
                is TransitionError.ProfileNotPermitted,
        )

        // ATT-5: agent completion report alone never yields VALIDATED
        assertTrue(
            AttemptStateTransitions.validate(
                AttemptState.SUBMITTED,
                AttemptState.VALIDATED,
                TransitionActor.SYSTEM,
                singleCtx.copy(appValidationId = "val-1", isAgentCompletionReportOnly = true),
            ) is TransitionError.PreconditionFailed,
        )

        // Issue requires ACTIVE task and handoff evidence
        assertTrue(
            AttemptStateTransitions.validateIssue(TransitionActor.SYSTEM, TaskPhase.FROZEN, "handoff-1")
                is TransitionError.PreconditionFailed,
        )
        assertTrue(
            AttemptStateTransitions.validateIssue(TransitionActor.SYSTEM, TaskPhase.ACTIVE, null)
                is TransitionError.PreconditionFailed,
        )
        assertNull(
            AttemptStateTransitions.validateIssue(TransitionActor.SYSTEM, TaskPhase.ACTIVE, "handoff-1"),
        )
    }

    @Test
    fun branchState_allPermittedAndUnlistedPairs() {
        val validCtx = BranchTransitionContext(
            readBackVerified = true,
            adoptionVerifiedRcv2 = true,
            cleanupAuthorized = true,
            absenceVerified = true,
            reconciliationExplained = true,
            observedHead = "d".repeat(40),
        )
        val actorFor: (BranchState, BranchState) -> TransitionActor = { from, to ->
            if (from == BranchState.PRESENT && to == BranchState.DELETED) {
                TransitionActor.OPERATOR
            } else {
                TransitionActor.SYSTEM
            }
        }
        for (from in BranchState.entries) {
            for (to in BranchState.entries) {
                val err = BranchStateTransitions.validate(from, to, actorFor(from, to), validCtx)
                if ((from to to) in BranchStateTransitions.permittedPairs) {
                    assertNull("Expected $from -> $to to be permitted, got $err", err)
                } else {
                    assertTrue("Expected unlisted $from -> $to to be rejected", err is TransitionError.IllegalTransition)
                }
            }
        }
    }

    @Test
    fun deliveryState_allPermittedAndUnlistedPairs() {
        val validCtx = DeliveryTransitionContext(
            acceptedWorkExists = true,
            dependenciesSatisfied = true,
            intentJournalled = true,
            providerCallReturned = true,
            authoritativelyConfirmed = true,
            targetBranchMoved = true,
            rebuildAuthorized = true,
            reason = "failure reason",
        )
        val actorFor: (DeliveryLifecycleState, DeliveryLifecycleState) -> TransitionActor = { from, to ->
            if (to == DeliveryLifecycleState.AUTHORIZED) TransitionActor.OPERATOR else TransitionActor.SYSTEM
        }
        for (from in DeliveryLifecycleState.entries) {
            for (to in DeliveryLifecycleState.entries) {
                val err = DeliveryStateTransitions.validate(from, to, actorFor(from, to), validCtx)
                if ((from to to) in DeliveryStateTransitions.permittedPairs) {
                    assertNull("Expected $from -> $to to be permitted, got $err", err)
                } else {
                    assertTrue("Expected unlisted $from -> $to to be rejected", err is TransitionError.IllegalTransition)
                }
            }
        }
    }

    @Test
    fun operationState_allPermittedAndUnlistedPairs() {
        val validCtx = OperationTransitionContext(
            intentRecorded = true,
            effectConfirmed = true,
            confirmedFailure = true,
            restartOrUnconfirmable = true,
            reconciledWithProvider = true,
            reason = "abandoned reason",
        )
        val actorFor: (OperationState, OperationState) -> TransitionActor = { _, to ->
            if (to == OperationState.ABANDONED) TransitionActor.OPERATOR else TransitionActor.SYSTEM
        }
        for (from in OperationState.entries) {
            for (to in OperationState.entries) {
                val err = OperationStateTransitions.validate(from, to, actorFor(from, to), validCtx)
                if ((from to to) in OperationStateTransitions.permittedPairs) {
                    assertNull("Expected $from -> $to to be permitted, got $err", err)
                } else {
                    assertNotNull("Expected unlisted $from -> $to to be rejected", err)
                    if (from.isTerminal) {
                        assertTrue(err is TransitionError.TerminalStateImmutable)
                    } else {
                        assertTrue(err is TransitionError.IllegalTransition)
                    }
                }
            }
        }
        // PR-6: initial STARTED without intent refused
        assertTrue(
            OperationStateTransitions.validateInitial(OperationState.STARTED, TransitionActor.SYSTEM, intentRecorded = false)
                is TransitionError.PreconditionFailed,
        )
    }

    @Test
    fun legacyStateMapping_matchesP02Section6() {
        assertEquals(TaskPhase.ACTIVE, LegacyStateMapping.fromBuildBranchLifecycle(BuildBranchLifecycle.WAITING_FOR_AGENT).phase)
        assertNull(LegacyStateMapping.fromBuildBranchLifecycle(BuildBranchLifecycle.WAITING_FOR_AGENT).attempt)
        assertEquals(AttemptState.SUBMITTED, LegacyStateMapping.fromBuildBranchLifecycle(BuildBranchLifecycle.COMPLETE).attempt)
        assertEquals(
            TaskPhase.COLLECTING,
            LegacyStateMapping.fromBuildBranchLifecycle(BuildBranchLifecycle.FAILED, currentPhase = TaskPhase.COLLECTING).phase,
        )
        assertEquals(
            AttemptState.SUBMITTED,
            LegacyStateMapping.fromExecutionState(ExecutionState.COMPLETED, hasConfirmationEvidence = false).attempt,
        )
        assertEquals(
            AttemptState.SIGNED_OFF,
            LegacyStateMapping.fromExecutionState(ExecutionState.COMPLETED, hasConfirmationEvidence = true).attempt,
        )
        assertEquals(BranchState.UNKNOWN, LegacyStateMapping.fromLegacyRepositoryState(RepositoryState.BRANCH_CREATED, verified = false))
        assertEquals(BranchState.PRESENT, LegacyStateMapping.fromLegacyRepositoryState(RepositoryState.BRANCH_CREATED, verified = true))
        assertEquals(AttemptState.VALIDATED, LegacyStateMapping.fromLegacyDeliveryState(DeliveryState.CHECKS_PASSED).attempt)
        assertEquals(
            DeliveryLifecycleState.PUBLISHED_UNVERIFIED,
            LegacyStateMapping.fromPatchDeliveryStatus(PatchDeliveryStatus.PATCH_COMMITTED).delivery,
        )
        assertEquals(AttemptState.TRANSFERRED, LegacyStateMapping.fromResponseState(ResponseState.TRANSFERRED))
        assertNull(LegacyStateMapping.fromResponseState(ResponseState.ARCHIVED))
        assertEquals(OperationState.OUTCOME_UNKNOWN, LegacyStateMapping.fromOperationOutcomeState(OperationOutcomeState.OUTCOME_UNKNOWN))
    }
}
