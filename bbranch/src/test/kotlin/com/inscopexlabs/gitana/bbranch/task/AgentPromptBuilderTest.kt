package com.inscopexlabs.gitana.bbranch.task

import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.model.RepositoryState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Standard 2, Stage 5: the handoff prompt and the task contract are covered, because the
 * prompt is the only instruction that the external agent receives (POC plan, section 10).
 */
class AgentPromptBuilderTest {

    private val builder = AgentPromptBuilder()

    private val task = BuildBranchTask(
        taskId = "task-abc123",
        executionId = "exec-def456",
        repository = RepositoryRef("acme", "widgets"),
        branch = "bbranch/task-abc123",
        title = "Describe the project",
        objective = "Create a concise Markdown report and save it as result.md.",
        outputFileName = "result.md",
        baseCommitSha = "1111111111111111111111111111111111111111",
        lifecycle = BuildBranchLifecycle.READY_FOR_AGENT,
        repositoryState = RepositoryState.BRANCH_CREATED,
        deliveryState = DeliveryState.PENDING,
        contractDigest = "",
        createdAtMillis = 0L,
    )

    @Test
    fun `the prompt names the repository, the branch and the output path`() {
        val prompt = builder.build(task)

        assertTrue(prompt.contains("acme/widgets"))
        assertTrue(prompt.contains("bbranch/task-abc123"))
        assertTrue(prompt.contains(".bbranch/tasks/task-abc123/outputs/result.md"))
        assertTrue(prompt.contains(task.objective))
    }

    @Test
    fun `the prompt forbids the actions that the agent must not do`() {
        val prompt = builder.build(task)

        assertTrue(prompt.contains("Do not merge"))
        assertTrue(prompt.contains("do not delete the branch"))
        assertTrue(prompt.contains("Use your own GitHub credentials"))
    }

    @Test
    fun `the prompt carries no credential`() {
        val prompt = builder.build(task)

        assertFalse(prompt.contains("ghp_"))
        assertFalse(prompt.contains("github_pat_"))
        assertFalse(prompt.contains("Bearer "))
    }

    @Test
    fun `the contract carries the identifiers, the policy and the delivery mode`() {
        val contract = builder.buildTaskContract(task)

        assertTrue(contract.contains("\"task_id\": \"task-abc123\""))
        assertTrue(contract.contains("\"branch\": \"bbranch/task-abc123\""))
        assertTrue(contract.contains("\"mode\": \"outputs_only\""))
        assertTrue(contract.contains(".bbranch/tasks/task-abc123/outputs/"))
        assertTrue(contract.contains("\"protected_actions\""))
    }

    @Test
    fun `the contract escapes a quote in the objective`() {
        val quoted = task.copy(objective = "Write a report that says \"hello\"")

        val contract = builder.buildTaskContract(quoted)

        assertTrue(contract.contains("\\\"hello\\\""))
    }

    @Test
    fun `the digest of the contract is stable and depends on the content`() {
        val digest = builder.digestOf(builder.buildTaskContract(task))
        val same = builder.digestOf(builder.buildTaskContract(task))
        val other = builder.digestOf(builder.buildTaskContract(task.copy(objective = "something else")))

        assertEquals(digest, same)
        assertEquals(64, digest.length)
        assertNotEquals(digest, other)
    }

    @Test
    fun `the instructions name the output file and the branch`() {
        val instructions = builder.buildTaskInstructions(task)

        assertTrue(instructions.contains("result.md"))
        assertTrue(instructions.contains("bbranch/task-abc123"))
        assertTrue(instructions.contains(task.objective))
    }
}
