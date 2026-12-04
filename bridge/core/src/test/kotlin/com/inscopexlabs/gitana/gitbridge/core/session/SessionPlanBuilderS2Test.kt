package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchProtectionLevel
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchRule
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchRules
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectedPathRule
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectedPaths
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectionMode
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** S2: how a plan is derived from a task, what is refused, and what its digest covers. */
class SessionPlanBuilderS2Test {

    private val fixture = S2Fixture()
    private val builder = SessionPlanBuilder()

    private fun build(
        options: PlanOptions = PlanOptions(),
        task: ValidatedTask = fixture.submit(),
    ) = builder.build(task, fixture.info, options, fixture.policy, fixture.clock.nowMillis())

    private fun plan(options: PlanOptions = PlanOptions(), task: ValidatedTask = fixture.submit()): SessionPlan {
        val result = build(options, task)
        assertTrue("$result", result is PlanBuildResult.Built)
        return (result as PlanBuildResult.Built).plan
    }

    private fun assertRefused(code: PlanIssueCode, result: PlanBuildResult) {
        assertTrue("$result", result is PlanBuildResult.Rejected)
        val codes = (result as PlanBuildResult.Rejected).issues.map { it.code }
        assertTrue("$code not in $codes", code in codes)
    }

    @Test
    fun `a valid task is all that is needed`() {
        val plan = plan()

        assertEquals("main", plan.baseBranch)
        assertEquals("agent/task-s2", plan.taskBranch)
        assertEquals("tasks/task-s2", plan.taskDirectory)
        assertEquals(listOf("tasks/task-s2"), plan.readablePaths)
        assertEquals(PlanChannel.LOCAL, plan.channel)
        assertEquals(PlanLimits(), plan.limits)
        assertEquals(PlanLimits.MAX_LIFETIME_SECONDS, plan.lifetimeSeconds)
        assertEquals(plan.operations, plan.steps.map { it.operation }.toSet())
    }

    @Test
    fun `the slug is derived from the task ID`() {
        val plan = plan(task = fixture.submit(fixture.core(taskId = "..Fix:Uber_Bug./7--")))

        assertEquals("fix-uber-bug-7", plan.slug)
    }

    @Test
    fun `a task ID with no usable slug is refused`() {
        listOf("._-", "x".repeat(65)).forEach {
            assertRefused(PlanIssueCode.INVALID_SLUG, build(task = fixture.submit(fixture.core(taskId = it))))
        }
    }

    @Test
    fun `an agent is never granted create_branch or delete_file`() {
        val plan = plan()

        assertTrue(ToolOperation.CREATE_BRANCH !in plan.operations)
        assertTrue(ToolOperation.DELETE_FILE !in plan.operations)
        listOf(ToolOperation.CREATE_BRANCH, ToolOperation.DELETE_FILE).forEach {
            assertRefused(PlanIssueCode.OPERATION_NOT_ALLOWED, build(PlanOptions(operations = setOf(it))))
        }
    }

    @Test
    fun `an operation outside the task's authority is refused and forbidden wins`() {
        val task = fixture.submit(fixture.core(forbidden = setOf(ToolOperation.CREATE_PULL_REQUEST)))

        assertTrue(ToolOperation.CREATE_PULL_REQUEST !in plan(task = task).operations)
        assertRefused(
            PlanIssueCode.OPERATION_NOT_ALLOWED,
            build(PlanOptions(operations = setOf(ToolOperation.CREATE_PULL_REQUEST)), task),
        )
    }

    @Test
    fun `a task that forbids a bootstrap write is refused`() {
        listOf(ToolOperation.WRITE_FILE, ToolOperation.CREATE_BRANCH).forEachIndexed { index, operation ->
            val task = fixture.submit(fixture.core(taskId = "forbid-$index", forbidden = setOf(operation)))
            assertRefused(PlanIssueCode.FORBIDDEN_REQUIRED_OPERATION, build(task = task))
        }
    }

    @Test
    fun `a plan with no operation is refused`() {
        assertRefused(PlanIssueCode.NO_OPERATIONS, build(PlanOptions(operations = emptySet())))
    }

    @Test
    fun `steps may only use the plan's operations`() {
        val readOnly = setOf(ToolOperation.READ_FILE)

        assertRefused(
            PlanIssueCode.INVALID_STEP,
            build(PlanOptions(operations = readOnly, steps = listOf(PlanStep(ToolOperation.WRITE_FILE)))),
        )
        assertRefused(PlanIssueCode.INVALID_STEP, build(PlanOptions(operations = readOnly, steps = emptyList())))
    }

    @Test
    fun `the task directory may be removed from the readable paths`() {
        assertEquals(emptyList<String>(), plan(PlanOptions(readablePaths = emptyList())).readablePaths)
    }

    @Test
    fun `malformed and protected readable paths are refused`() {
        assertRefused(PlanIssueCode.INVALID_PATH, build(PlanOptions(readablePaths = listOf("/etc/passwd"))))
        assertRefused(PlanIssueCode.INVALID_PATH, build(PlanOptions(readablePaths = listOf("docs/\uD800"))))
        listOf(".github/workflows", ".github/workflows/build.yml", "CODEOWNERS").forEach {
            assertRefused(PlanIssueCode.PROTECTED_PATH, build(PlanOptions(readablePaths = listOf(it))))
        }
    }

    @Test
    fun `an unapproved, public or renamed repository is refused`() {
        val task = fixture.submit()
        fixture.info = fixture.info.copy(isPrivate = false)
        val public = build(task = task)
        assertRefused(PlanIssueCode.REPOSITORY_NOT_PRIVATE, public)
        assertEquals(ErrorCode.REPO_NOT_PRIVATE, (public as PlanBuildResult.Rejected).issues.single().errorCode)

        fixture.info = fixture.info.copy(isPrivate = true, fullName = "example-org/renamed")
        assertRefused(PlanIssueCode.REPOSITORY_MISMATCH, build(task = task))

        fixture.policy = fixture.policy.withChanges(repositoryAllowList = RepositoryAllowList(emptyList()))
        assertRefused(PlanIssueCode.REPOSITORY_NOT_APPROVED, build(task = task))
    }

    @Test
    fun `a protected task branch is refused`() {
        fixture.policy = fixture.policy.withChanges(
            branchRules = BranchRules(listOf(BranchRule("agent/*", BranchProtectionLevel.REQUIRES_APPROVAL, "held"))),
        )

        assertRefused(PlanIssueCode.PROTECTED_TASK_BRANCH, build())
    }

    @Test
    fun `a protected task directory is refused`() {
        fixture.policy = fixture.policy.withChanges(
            protectedPaths = ProtectedPaths(
                listOf(ProtectedPathRule("tasks/**", "held", ProtectionMode.REQUIRES_APPROVAL)),
            ),
        )

        assertRefused(PlanIssueCode.PROTECTED_TASK_DIRECTORY, build())
    }

    @Test
    fun `an invalid base branch is refused`() {
        listOf("", "refs/heads/main", "a..b", "agent/task-s2", "base\uD800").forEach {
            assertRefused(PlanIssueCode.INVALID_BASE_BRANCH, build(PlanOptions(baseBranch = it)))
        }
    }

    @Test
    fun `limits may be lowered but not raised`() {
        listOf(
            PlanOptions(limits = PlanLimits(maxMutations = PlanLimits.MAX_MUTATIONS + 1)),
            PlanOptions(limits = PlanLimits(maxMutations = -1)),
            PlanOptions(limits = PlanLimits(maxCommands = 0)),
            PlanOptions(limits = PlanLimits(maxDraftBytes = PlanLimits.MAX_DRAFT_BYTES + 1)),
            PlanOptions(lifetimeSeconds = 0),
            PlanOptions(lifetimeSeconds = PlanLimits.MAX_LIFETIME_SECONDS + 1),
        ).forEach { assertRefused(PlanIssueCode.LIMIT_OUT_OF_RANGE, build(it)) }
        assertEquals(0, plan(PlanOptions(limits = PlanLimits(maxMutations = 0))).limits.maxMutations)
    }

    @Test
    fun `expired authority is refused`() {
        val task = fixture.submit(fixture.core(expiresAtMillis = fixture.clock.nowMillis() + 1))
        fixture.clock.advance(1)

        assertRefused(PlanIssueCode.TASK_EXPIRED, build(task = task))
    }

    @Test
    fun `the digest does not depend on the order choices were made in`() {
        val task = fixture.submit()
        val first = plan(
            PlanOptions(
                operations = linkedSetOf(ToolOperation.READ_FILE, ToolOperation.WRITE_FILE),
                steps = listOf(PlanStep(ToolOperation.READ_FILE)),
                readablePaths = listOf("docs", "src"),
            ),
            task,
        )
        val second = plan(
            PlanOptions(
                operations = linkedSetOf(ToolOperation.WRITE_FILE, ToolOperation.READ_FILE),
                steps = listOf(PlanStep(ToolOperation.READ_FILE)),
                readablePaths = listOf("src", "docs", "src"),
            ),
            task,
        )

        assertEquals(first.digest, second.digest)
        assertTrue(Regex("[0-9a-f]{64}").matches(first.digest))
    }

    @Test
    fun `changing any field of a plan changes its digest`() {
        val task = fixture.submit()
        val operations = setOf(ToolOperation.READ_FILE, ToolOperation.WRITE_FILE)
        val steps = listOf(PlanStep(ToolOperation.READ_FILE), PlanStep(ToolOperation.WRITE_FILE))
        val base = PlanOptions(operations = operations, steps = steps)
        val variants = listOf(
            base,
            base.copy(baseBranch = "develop"),
            base.copy(operations = operations + ToolOperation.LIST_BRANCHES),
            base.copy(readablePaths = emptyList()),
            base.copy(readablePaths = listOf("docs")),
            base.copy(steps = steps.reversed()),
            base.copy(limits = PlanLimits(maxMutations = 1)),
            base.copy(limits = PlanLimits(maxCommands = 1)),
            base.copy(limits = PlanLimits(maxDraftBytes = 1)),
            base.copy(lifetimeSeconds = 60),
            base.copy(channel = PlanChannel.RELAY),
        )
        val digests = variants.map { plan(it, task).digest }.toMutableList()
        digests += plan(base, fixture.submit(fixture.core(revision = 2))).digest
        digests += plan(base, fixture.submit(fixture.core(taskId = "task-other"))).digest

        assertEquals(digests.size, digests.toSet().size)
        assertNotEquals("", digests.first())
    }

    @Test
    fun `a plan cannot be changed after it is built`() {
        val operations = mutableSetOf(ToolOperation.READ_FILE)
        val paths = mutableListOf("docs")
        val steps = mutableListOf(PlanStep(ToolOperation.READ_FILE))
        val plan = plan(PlanOptions(operations = operations, readablePaths = paths, steps = steps))
        val digest = plan.digest

        operations += ToolOperation.WRITE_FILE
        paths += "src"
        steps.clear()

        assertEquals(setOf(ToolOperation.READ_FILE), plan.operations)
        assertEquals(listOf("docs"), plan.readablePaths)
        assertEquals(1, plan.steps.size)
        assertEquals(digest, plan.digest)
        assertThrows(UnsupportedOperationException::class.java) {
            (plan.readablePaths as MutableList<String>).add("src")
        }
        assertThrows(UnsupportedOperationException::class.java) {
            (plan.operations as MutableSet<ToolOperation>).add(ToolOperation.WRITE_FILE)
        }
    }
}
