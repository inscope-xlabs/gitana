package com.inscopexlabs.gitana.bbranch.provision

import com.inscopexlabs.gitana.bbranch.contract.ContractFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Standard 2, Stage 5: the files that the task branch carries are covered, so that the
 * agent always finds what it needs on the branch.
 */
class TaskFileRendererTest {

    @Test
    fun `the sheet of the task names the objective, the files and the rules`() {
        val contract = ContractFixtures.withThreeDeliverables()

        val sheet = TaskFileRenderer.renderTaskMarkdown(contract)

        assertTrue(sheet.contains("# Add a greeting"))
        assertTrue(sheet.contains("Write a Kotlin file that prints a greeting."))
        assertTrue(sheet.contains("src/main/kotlin/Hello.kt"))
        assertTrue(sheet.contains("docs/notes.md"))
        assertTrue(sheet.contains("config/hello.yaml"))
        assertTrue(sheet.contains("The file src/main/kotlin/Hello.kt exists."))
        assertTrue(sheet.contains("merge"))
    }

    @Test
    fun `the row of a required file is complete`() {
        val contract = ContractFixtures.valid()
        val deliverable = contract.delivery.requiredArtifacts.first { it.required }

        val sheet = TaskFileRenderer.renderTaskMarkdown(contract)

        val row = sheet.lineSequence().first { it.startsWith("| `" + deliverable.path + "`") }
        assertTrue(row.contains("| yes | " + deliverable.validation.joinToString(", ") + " | "))
        assertTrue(row.endsWith((deliverable.maxBytes?.toString() ?: "") + " |"))
    }

    @Test
    fun `the sheet carries the description and points to the agent instructions`() {
        val valid = ContractFixtures.valid()
        val contract = valid.copy(task = valid.task.copy(description = "Written for new contributors."))

        val sheet = TaskFileRenderer.renderTaskMarkdown(contract)

        assertTrue(sheet.contains("Written for new contributors."))
        assertTrue(sheet.contains("**Read first:** `AGENTS.md`"))
    }

    @Test
    fun `the sheet of the task carries the digest of the contract`() {
        val contract = ContractFixtures.valid()

        val sheet = TaskFileRenderer.renderTaskMarkdown(contract)

        assertTrue(sheet.contains(contract.digest()))
    }

    @Test
    fun `the summary of the task is readable json that names the branch`() {
        val contract = ContractFixtures.valid()

        val summary = TaskFileRenderer.renderTaskJson(contract)

        assertTrue(summary.contains("\"branch\":\"bbranch/task-abc123\""))
        assertTrue(summary.contains(contract.digest()))
        assertTrue(summary.contains("\"base_revision\""))
    }

    @Test
    fun `the copy of the contract is the canonical document`() {
        val contract = ContractFixtures.valid()

        assertEquals(contract.canonicalJson(), TaskFileRenderer.renderContract(contract))
    }
}
