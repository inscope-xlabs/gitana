@file:OptIn(ExperimentalCoroutinesApi::class)

package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S2 acceptance: a changed plan or task revision cannot use an earlier approval. Covers approval
 * binding, revision invalidation, stale and repeated approval, interference while the repository
 * is being read, and failing collaborators.
 */
class SessionPlanApprovalS2Test {

    private val fixture = S2Fixture()
    private val service = fixture.service

    private fun approval() = fixture.plans.find(S2Fixture.TASK)?.approval

    @Test
    fun `a draft authorizes nothing until it is approved`() = runTest {
        fixture.submit()
        fixture.draft()

        assertTrue(service.approved(S2Fixture.TASK) is SessionPlanResult.NotApproved)
    }

    @Test
    fun `approval is bound to the digest shown`() = runTest {
        fixture.submit()
        val plan = fixture.draft()

        assertTrue(service.approve(S2Fixture.TASK, "0".repeat(64)) is SessionPlanResult.Changed)
        assertNull(approval())

        val approved = service.approve(S2Fixture.TASK, plan.digest) as SessionPlanResult.Approved
        assertEquals(plan.digest, approved.approval.planDigest)
        assertEquals(fixture.clock.nowMillis(), approved.approval.approvedAtMillis)
    }

    @Test
    fun `approving again keeps the first approval`() = runTest {
        fixture.submit()
        val plan = fixture.approvedPlan()
        val first = approval()
        fixture.clock.advance(5_000)

        service.approve(S2Fixture.TASK, plan.digest)

        assertEquals(first, approval())
    }

    @Test
    fun `a changed plan cannot use an earlier approval, even when changed back`() = runTest {
        fixture.submit()
        val original = fixture.approvedPlan()

        val changed = fixture.draft(PlanOptions(baseBranch = "develop"))

        assertTrue(service.approve(S2Fixture.TASK, original.digest) is SessionPlanResult.Changed)
        assertTrue(service.approved(S2Fixture.TASK) is SessionPlanResult.NotApproved)
        assertEquals(changed, fixture.plans.find(S2Fixture.TASK)?.plan)

        assertEquals(original, fixture.draft())
        assertTrue(service.approved(S2Fixture.TASK) is SessionPlanResult.NotApproved)
    }

    @Test
    fun `an identical redraft keeps the approval`() = runTest {
        fixture.submit()
        fixture.approvedPlan()

        fixture.draft()

        assertTrue(service.approved(S2Fixture.TASK) is SessionPlanResult.Approved)
    }

    @Test
    fun `a new task revision voids the approval`() = runTest {
        fixture.submit()
        val plan = fixture.approvedPlan()

        fixture.submit(fixture.core(revision = 2))

        assertTrue(service.approved(S2Fixture.TASK) is SessionPlanResult.Changed)
        assertNull(approval())
        assertTrue(service.approve(S2Fixture.TASK, plan.digest) is SessionPlanResult.Changed)
        assertNull(approval())
    }

    @Test
    fun `a discarded plan takes its approval with it`() = runTest {
        fixture.submit()
        val plan = fixture.approvedPlan()

        service.discard(S2Fixture.TASK)

        assertTrue(service.approved(S2Fixture.TASK) is SessionPlanResult.NotFound)
        assertTrue(service.approve(S2Fixture.TASK, plan.digest) is SessionPlanResult.NotFound)
        fixture.draft()
        assertTrue(service.approved(S2Fixture.TASK) is SessionPlanResult.NotApproved)
    }

    @Test
    fun `policy and repository are checked again at approval and at use`() = runTest {
        fixture.submit()
        val plan = fixture.draft()
        val allowed = fixture.policy

        fixture.info = fixture.info.copy(isPrivate = false)
        assertTrue(service.approve(S2Fixture.TASK, plan.digest) is SessionPlanResult.Rejected)
        assertNull(approval())

        fixture.info = fixture.info.copy(isPrivate = true)
        service.approve(S2Fixture.TASK, plan.digest)
        fixture.policy = allowed.withChanges(repositoryAllowList = RepositoryAllowList(emptyList()))
        assertTrue(service.approved(S2Fixture.TASK) is SessionPlanResult.Rejected)
    }

    @Test
    fun `nothing is read for an unapproved repository`() = runTest {
        fixture.submit()
        fixture.policy = fixture.policy.withChanges(repositoryAllowList = RepositoryAllowList(emptyList()))

        assertTrue(service.draft(S2Fixture.TASK) is SessionPlanResult.Rejected)
        assertTrue(fixture.reads.isEmpty())
    }

    @Test
    fun `an unknown task and an unreadable repository produce no plan`() = runTest {
        assertTrue(service.draft(S2Fixture.TASK) is SessionPlanResult.TaskUnavailable)

        fixture.submit()
        fixture.onRead = { RepositoryInfoResult.Failed("unreachable", retryable = true) }
        val result = service.draft(S2Fixture.TASK)

        assertTrue("$result", result is SessionPlanResult.RepositoryUnavailable && result.retryable)
        assertNull(fixture.plans.find(S2Fixture.TASK))
    }

    @Test
    fun `a failure reports only its type`() = runTest {
        fixture.submit()
        fixture.onRead = { error("secret task content") }

        val result = service.draft(S2Fixture.TASK) as SessionPlanResult.Unavailable

        assertTrue("IllegalStateException" in result.reason)
        assertTrue("secret" !in result.reason)
    }

    @Test
    fun `a failing plan store approves nothing`() = runTest {
        fixture.submit()
        val plan = fixture.draft()
        val broken = fixture.service(object : SessionPlanRepository by fixture.plans {
            override fun recordApproval(taskId: String, approval: PlanApproval): PlanRecord =
                error("store down")
        })

        assertTrue(broken.approve(S2Fixture.TASK, plan.digest) is SessionPlanResult.Unavailable)
        assertNull(approval())
    }

    @Test
    fun `two tasks cannot share a branch and directory`() = runTest {
        fixture.submit()
        fixture.draft()
        fixture.submit(fixture.core(taskId = "Task.S2"))

        val result = service.draft("Task.S2")

        assertEquals(SessionPlanResult.Collision(S2Fixture.TASK), result)
        service.discard(S2Fixture.TASK)
        assertTrue(service.draft("Task.S2") is SessionPlanResult.Drafted)
    }

    @Test
    fun `the store keeps a plan for a later revision`() = runTest {
        val first = fixture.submit()
        val old = fixture.draft()
        fixture.submit(fixture.core(revision = 2))
        fixture.draft()

        assertEquals(DraftSaveResult.Stale(2), fixture.plans.saveDraft(old))
        assertEquals(1, first.revision)
    }

    @Test
    fun `a plan replaced while it is being approved is not approved`() = runTest(UnconfinedTestDispatcher()) {
        fixture.submit()
        val plan = fixture.draft()
        val gate = holdNextRead()

        val approving = async { service.approve(S2Fixture.TASK, plan.digest) }
        fixture.draft(PlanOptions(baseBranch = "develop"))
        gate.complete(Unit)

        assertTrue(approving.await() is SessionPlanResult.Changed)
        assertNull(approval())
    }

    @Test
    fun `a plan discarded while it is being approved is not approved`() = runTest(UnconfinedTestDispatcher()) {
        fixture.submit()
        val plan = fixture.draft()
        val gate = holdNextRead()

        val approving = async { service.approve(S2Fixture.TASK, plan.digest) }
        service.discard(S2Fixture.TASK)
        gate.complete(Unit)

        assertTrue(approving.await() is SessionPlanResult.Changed)
        assertNull(fixture.plans.find(S2Fixture.TASK))
    }

    @Test
    fun `a revision submitted during approval voids it`() = runTest(UnconfinedTestDispatcher()) {
        fixture.submit()
        val plan = fixture.draft()
        val gate = holdNextRead()

        val approving = async { service.approve(S2Fixture.TASK, plan.digest) }
        fixture.submit(fixture.core(revision = 2))
        gate.complete(Unit)

        assertTrue(approving.await() is SessionPlanResult.Changed)
        assertNull(approval())
    }

    @Test
    fun `an approval cancelled during the repository read records nothing`() = runTest(UnconfinedTestDispatcher()) {
        fixture.submit()
        val plan = fixture.draft()
        cancelDuringRead()

        val job = launch(Job()) { service.approve(S2Fixture.TASK, plan.digest) }
        job.join()

        assertTrue(job.isCancelled)
        assertNull(approval())
    }

    @Test
    fun `a draft cancelled during the repository read saves nothing`() = runTest(UnconfinedTestDispatcher()) {
        fixture.submit()
        cancelDuringRead()

        val job = launch(Job()) { service.draft(S2Fixture.TASK) }
        job.join()

        assertTrue(job.isCancelled)
        assertNull(fixture.plans.find(S2Fixture.TASK))
    }

    /** Holds the next repository read until the returned gate is completed. */
    private fun holdNextRead(): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        var held = false
        fixture.onRead = {
            if (!held) {
                held = true
                gate.await()
            }
            RepositoryInfoResult.Found(fixture.info)
        }
        return gate
    }

    /** A repository adapter that returns normally although its caller was cancelled. */
    private fun cancelDuringRead() {
        fixture.onRead = {
            currentCoroutineContext().cancel()
            RepositoryInfoResult.Found(fixture.info)
        }
    }
}
