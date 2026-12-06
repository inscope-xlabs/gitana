package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.contract.ContractValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Standard 2, Stage 5: the templates of the wizard are covered, so that a template always
 * produces a contract that the validation accepts.
 */
class TaskTemplatesTest {

    @Test
    fun `the built in templates are the ones the picker offers`() {
        assertEquals(5, TaskTemplates.builtIn.size)
        assertEquals(
            listOf("single-document", "source-file-and-config", "multi-file-feature", "data-or-config", "blank"),
            TaskTemplates.builtIn.map { it.id },
        )
    }

    @Test
    fun `a template with files produces a contract that the validation accepts`() {
        TaskTemplates.builtIn.filter { it.id != "blank" }.forEach { template ->
            val draft = TaskSetupDraft(
                id = "task-1",
                executionId = "exec-1",
                repository = "acme/widgets",
                title = template.title,
                objective = template.objective,
                successCriteria = template.successCriteria,
                deliverables = template.deliverables,
                capability = AgentCapability.TEXT_ONLY,
            )
            val contract = TaskSetupContractBuilder.build(
                draft = draft,
                executionId = draft.executionId,
                branch = "bbranch/task-1",
                baseRevision = "abc",
            )

            assertTrue(
                "The template " + template.id + " should pass the validation.",
                ContractValidator().validate(contract).isEmpty(),
            )
        }
    }

    @Test
    fun `the template of a single document declares one markdown file`() {
        val template = TaskTemplates.find("single-document")

        assertTrue(template != null)
        assertEquals(1, template!!.deliverables.size)
        assertEquals("docs/result.md", template.deliverables[0].path)
        assertEquals("markdown-basic", template.deliverables[0].validator)
        assertEquals(1, template.successCriteria.size)
    }

    @Test
    fun `the template of a multi file feature declares three files`() {
        val template = TaskTemplates.find("multi-file-feature")

        assertTrue(template != null)
        assertEquals(3, template!!.deliverables.size)
        assertEquals(3, template.successCriteria.size)
    }

    @Test
    fun `the blank template declares nothing`() {
        val template = TaskTemplates.find("blank")

        assertTrue(template != null)
        assertTrue(template!!.deliverables.isEmpty())
        assertTrue(template.successCriteria.isEmpty())
    }
}
