package com.inscopexlabs.gitana.bbranch.state

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Standard 2, Stage 5: the transition table of the three dimensions is covered, because
 * it is a deliverable of the addendum.
 */
class TaskStatesTest {

    @Test
    fun `the execution walks from pending to completed`() {
        val walk = listOf(
            ExecutionState.PENDING,
            ExecutionState.PROVISIONING,
            ExecutionState.READY,
            ExecutionState.SUBMITTED,
            ExecutionState.ACCEPTED,
            ExecutionState.RUNNING,
            ExecutionState.COMPLETION_REPORTED,
            ExecutionState.VALIDATING,
            ExecutionState.COMPLETED,
        )
        walk.zipWithNext().forEach { (from, to) ->
            assertTrue(from.name + " to " + to.name, TaskStateTransitions.allows(from, to))
        }
    }

    @Test
    fun `the execution may not jump from pending to completed`() {
        assertFalse(TaskStateTransitions.allows(ExecutionState.PENDING, ExecutionState.COMPLETED))
    }

    @Test
    fun `the delivery may not go from pending to delivered`() {
        assertFalse(TaskStateTransitions.allows(DeliveryState.PENDING, DeliveryState.DELIVERED))
        assertTrue(TaskStateTransitions.allows(DeliveryState.CHECKS_PASSED, DeliveryState.DELIVERED))
    }

    @Test
    fun `the repository may only be deleted after it was updated`() {
        assertFalse(TaskStateTransitions.allows(RepositoryState.ABSENT, RepositoryState.BRANCH_DELETED))
        assertTrue(TaskStateTransitions.allows(RepositoryState.BRANCH_UPDATED, RepositoryState.BRANCH_DELETED))
    }

    @Test
    fun `the three dimensions are kept apart`() {
        val state = TaskState(
            execution = ExecutionState.RUNNING,
            delivery = DeliveryState.PENDING,
            repository = RepositoryState.BRANCH_CREATED,
        )

        assertTrue(state.execution == ExecutionState.RUNNING)
        assertTrue(state.delivery == DeliveryState.PENDING)
        assertTrue(state.repository == RepositoryState.BRANCH_CREATED)
    }
}
