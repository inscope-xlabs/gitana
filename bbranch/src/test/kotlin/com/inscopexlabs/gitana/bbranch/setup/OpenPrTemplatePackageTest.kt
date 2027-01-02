package com.inscopexlabs.gitana.bbranch.setup

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shipped Open PR template must stay importable by the real package parser. */
class OpenPrTemplatePackageTest {

    @Test
    fun `the open pr task package imports`() {
        val text = File("../service-tasks/open-pr/task-package.json").readText()

        val result = TaskPackage.parse(text)

        assertTrue(result.toString(), result is TaskPackageParseResult.Success)
        val task = (result as TaskPackageParseResult.Success).taskPackage.tasks.single()
        assertEquals("service-tasks/pr-runs/report.md", task.deliverables.single().path)
        assertEquals("run-config.md", task.inputs.single().path)
    }
}
