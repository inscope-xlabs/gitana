package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfo
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoPort
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoResult
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import com.inscopexlabs.gitana.task.contract.AcceptanceCriterion
import com.inscopexlabs.gitana.task.contract.GeneralTaskContract
import com.inscopexlabs.gitana.task.contract.TaskAuthority
import com.inscopexlabs.gitana.task.contract.TaskBoundary
import com.inscopexlabs.gitana.task.contract.TaskCore
import com.inscopexlabs.gitana.task.contract.TaskDeliverable
import com.inscopexlabs.gitana.task.contract.Verification
import org.junit.Assert.assertTrue

/** The real task intake, plan service, builder and stores over a faked repository read. */
internal class S2Fixture {

    val clock = TestClock(1_000_000L)

    var policy: PolicyConfig = PolicyConfig.default().withChanges(
        repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry(REPOSITORY))),
    )

    var info = RepositoryInfo(REPOSITORY, isPrivate = true, defaultBranch = "main")

    /** Replace to fail, delay or interfere with the repository read. */
    var onRead: suspend (String) -> RepositoryInfoResult = { RepositoryInfoResult.Found(info) }

    val reads = mutableListOf<String>()

    val intake = TaskIntake(InMemoryTaskRepository())

    val plans = InMemorySessionPlanRepository()

    val service = service(plans)

    fun service(store: SessionPlanRepository) = SessionPlanService(
        intake = intake,
        plans = store,
        repositories = object : RepositoryInfoPort {
            override suspend fun read(repository: String): RepositoryInfoResult {
                reads += repository
                return onRead(repository)
            }
        },
        policy = { policy },
        clock = clock,
    )

    fun core(
        taskId: String = TASK,
        revision: Int = 1,
        repository: String = REPOSITORY,
        allowed: Set<ToolOperation> = ToolOperation.entries.toSet(),
        forbidden: Set<ToolOperation> = emptySet(),
        expiresAtMillis: Long? = null,
    ) = TaskCore(
        taskId = taskId,
        revision = revision,
        boundary = TaskBoundary.Repository(repository),
        createdBy = "operator",
        createdAtMillis = 1L,
        title = "Plan test",
        objective = "Exercise the Session Plan",
        deliverables = listOf(TaskDeliverable("d1", "A note", "markdown")),
        acceptance = listOf(AcceptanceCriterion("a1", "Reviewed", Verification.HumanReview("owner"))),
        authority = TaskAuthority(
            allowedOperations = allowed.map { it.wireName }.toSet(),
            forbiddenOperations = forbidden.map { it.wireName }.toSet(),
            expiresAtMillis = expiresAtMillis,
        ),
    )

    fun submit(core: TaskCore = core()): ValidatedTask {
        val result = intake.submit(GeneralTaskContract(core))
        assertTrue("$result", result is TaskIntakeResult.Accepted)
        return (result as TaskIntakeResult.Accepted).task
    }

    suspend fun draft(options: PlanOptions = PlanOptions(), taskId: String = TASK): SessionPlan {
        val result = service.draft(taskId, options)
        assertTrue("$result", result is SessionPlanResult.Drafted)
        return (result as SessionPlanResult.Drafted).plan
    }

    suspend fun approvedPlan(options: PlanOptions = PlanOptions()): SessionPlan {
        val plan = draft(options)
        val result = service.approve(plan.taskId, plan.digest)
        assertTrue("$result", result is SessionPlanResult.Approved)
        return plan
    }

    companion object {
        const val REPOSITORY = "example-org/sandbox"
        const val TASK = "task-s2"
    }
}
