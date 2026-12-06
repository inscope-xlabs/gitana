package com.inscopexlabs.gitana.bbranch.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Standard 2, Stage 5: the task identity and the path policy are covered, because the
 * whole safety of the collection depends on them (POC plan, section 10).
 */
class TaskIdentityTest {

    private val identity = DefaultTaskIdentityGenerator()

    @Test
    fun `a task id is unique and a branch name belongs to the task`() {
        val first = identity.newTaskId()
        val second = identity.newTaskId()

        assertNotEquals(first, second)
        assertTrue(first.startsWith("task-"))
        assertEquals("bbranch/" + first, identity.branchName(first))
    }

    @Test
    fun `the execution id belongs to the task`() {
        val taskId = identity.newTaskId()

        val executionId = identity.newExecutionId(taskId)

        assertTrue(executionId.startsWith("exec-"))
        assertNotEquals(executionId, identity.newExecutionId(taskId))
    }

    @Test
    fun `the paths of the task live in the task directory of the branch`() {
        val taskId = identity.newTaskId()

        assertEquals(".bbranch/tasks/" + taskId, identity.taskDirectory(taskId))
        assertEquals(".bbranch/tasks/" + taskId + "/outputs", identity.outputDirectory(taskId))
        assertEquals(
            ".bbranch/tasks/" + taskId + "/outputs/result.md",
            identity.outputPath(taskId, "result.md"),
        )
    }

    @Test
    fun `the expected output file of the task is accepted`() {
        val taskId = identity.newTaskId()
        val path = identity.outputPath(taskId, "result.md")

        assertNull(identity.rejectionReason(taskId, path))
    }

    @Test
    fun `a parent traversal is rejected`() {
        val taskId = identity.newTaskId()

        val reason = identity.rejectionReason(taskId, identity.outputDirectory(taskId) + "/../secret.md")

        assertTrue(reason != null && reason.contains("parent"))
    }

    @Test
    fun `an absolute path is rejected`() {
        val taskId = identity.newTaskId()

        val reason = identity.rejectionReason(taskId, "/etc/passwd")

        assertTrue(reason != null && reason.contains("absolute"))
    }

    @Test
    fun `a path outside the output directory is rejected`() {
        val taskId = identity.newTaskId()

        val reason = identity.rejectionReason(taskId, ".bbranch/tasks/" + taskId + "/task.json")

        assertTrue(reason != null && reason.contains("outside"))
    }

    @Test
    fun `a path with a backslash separator is normalised`() {
        val taskId = identity.newTaskId()

        val reason = identity.rejectionReason(taskId, identity.outputDirectory(taskId) + "\\result.md")

        assertNull(reason)
    }

    @Test
    fun `a traversal with a backslash separator is rejected`() {
        val taskId = identity.newTaskId()

        val reason = identity.rejectionReason(taskId, identity.outputDirectory(taskId) + "\\..\\..\\secret.md")

        assertTrue(reason != null && reason.contains("parent"))
    }

    @Test
    fun `a path that names a directory is rejected`() {
        val taskId = identity.newTaskId()

        val reason = identity.rejectionReason(taskId, identity.outputDirectory(taskId) + "/nested/result.md")

        assertTrue(reason != null && reason.contains("directly inside"))
    }

    @Test
    fun `a file name with a separator is rejected`() {
        val reason = identity.rejectionReasonForFileName("dir/result.md")

        assertTrue(reason != null && reason.contains("separator"))
    }

    @Test
    fun `a plain file name is accepted`() {
        assertNull(identity.rejectionReasonForFileName("result.md"))
    }
}
