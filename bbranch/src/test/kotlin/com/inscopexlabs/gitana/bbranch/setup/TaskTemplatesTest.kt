package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.contract.ContractValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.runBlocking

/**
 * Standard 2, Stage 5: the templates of the wizard are covered, so that a template always
 * produces a contract that the validation accepts.
 */
class TaskTemplatesTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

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

    @Test
    fun `FileTemplateStore round trips service type fields`() = runBlocking {
        val store = FileTemplateStore(temporaryFolder.root)
        val original = TaskTemplate(
            id = "service-upgrade",
            name = "Service task upgrade",
            title = "Advance one register item",
            objective = "Execute the next plan item and update the register.",
            description = "One item only; unified diff delivery; keep required deliverables.",
            deliverables = listOf(
                DraftDeliverable(
                    path = "service-tasks/runs/service-task-upgrade/register.md",
                    required = true,
                    description = "Progress register",
                    mediaType = "text/markdown",
                    encoding = "utf-8",
                ),
            ),
            successCriteria = listOf("The selected item is advanced.", "A run report is present."),
            inputs = listOf(
                DraftInput(id = "run-config", path = "run-config.md", content = "series: service-task-upgrade"),
            ),
            approvedWritePaths = listOf("service-tasks/runs/service-task-upgrade/", "bbranch/src/"),
            deniedPaths = listOf(".git/", ".bbranch/"),
            deliveryTransport = "unified_diff_v1",
            builtIn = false,
            serviceType = true,
        )

        store.save(original)
        val listed = store.list()
        assertEquals(1, listed.size)
        val loaded = listed.single()

        assertEquals(original.id, loaded.id)
        assertEquals(original.description, loaded.description)
        assertEquals(original.successCriteria, loaded.successCriteria)
        assertEquals(1, loaded.inputs.size)
        assertEquals("run-config.md", loaded.inputs[0].path)
        assertEquals(original.approvedWritePaths, loaded.approvedWritePaths)
        assertEquals(original.deniedPaths, loaded.deniedPaths)
        assertEquals("unified_diff_v1", loaded.deliveryTransport)
        assertFalse(loaded.builtIn)
        assertTrue(loaded.serviceType)
    }

    @Test
    fun `a template saved without the service type flag loads as an ordinary template`() = runBlocking {
        val directory = temporaryFolder.newFolder("templates")
        java.io.File(directory, "saved-old.json").writeText("""{"id":"saved-old","name":"Old"}""")

        val loaded = FileTemplateStore(temporaryFolder.root).list().single()

        assertFalse(loaded.serviceType)
    }
}
