package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.contract.ContractValidator
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.toJson
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskPackageTest {

    private class FakeIdentityGenerator : TaskIdentityGenerator {
        private var taskCounter = 0
        private var execCounter = 0

        override fun newTaskId(): String = "task-pkg-${++taskCounter}"
        override fun newExecutionId(taskId: String): String = "exec-pkg-${++execCounter}"
        override fun branchName(taskId: String): String = "bbranch/$taskId"
        override fun taskDirectory(taskId: String): String = ".bbranch/tasks/$taskId"
        override fun outputDirectory(taskId: String): String = ".bbranch/tasks/$taskId/outputs"
        override fun outputPath(taskId: String, fileName: String): String = ".bbranch/tasks/$taskId/outputs/$fileName"
        override fun rejectionReason(taskId: String, path: String): String? = null
        override fun rejectionReasonForFileName(fileName: String): String? = null
    }

    private fun validPackageJson(
        tasksJson: String = validTaskJson(),
        extraTopLevel: String = "",
        packageName: String = "\"bbranch-task-package\"",
        version: String = "1",
    ): String {
        val extra = if (extraTopLevel.isBlank()) "" else ", $extraTopLevel"
        return """
            {
              "package": $packageName,
              "version": $version,
              "tasks": [
                $tasksJson
              ]$extra
            }
        """.trimIndent()
    }

    private fun validTaskJson(
        repository: String? = "acme/widgets",
        title: String = "Task status guide",
        objective: String = "Write a short guide to the four task statuses.",
        description: String? = "Create one Markdown file. No code changes.",
        successCriteria: String = """["All four statuses appear in order"]""",
        deliverables: String = """[{ "path": "docs/status-guide.md", "required": true, "description": "The guide" }]""",
        inputs: String? = """[{ "path": "facts.md", "content": "Draft, Provisioned, Submitted, Committed." }]""",
        agentCapability: String? = "patch",
        extraFields: String = "",
    ): String {
        val parts = mutableListOf<String>()
        if (repository != null) parts += "\"repository\": ${Json.write(repository.toJson())}"
        parts += "\"title\": ${Json.write(title.toJson())}"
        parts += "\"objective\": ${Json.write(objective.toJson())}"
        if (description != null) parts += "\"description\": ${Json.write(description.toJson())}"
        parts += "\"success_criteria\": $successCriteria"
        parts += "\"deliverables\": $deliverables"
        if (inputs != null) parts += "\"inputs\": $inputs"
        if (agentCapability != null) parts += "\"agent_capability\": ${Json.write(agentCapability.toJson())}"
        if (extraFields.isNotBlank()) parts += extraFields
        return "{\n${parts.joinToString(",\n")}\n}"
    }

    private fun assertFailure(
        rawText: String,
        expectedTaskNumber: Int?,
        expectedField: String,
        expectedReasonFragment: String? = null,
    ): TaskPackageError {
        val result = TaskPackage.parse(rawText)
        assertTrue("Expected Failure but got $result", result is TaskPackageParseResult.Failure)
        val error = (result as TaskPackageParseResult.Failure).error
        assertEquals("Unexpected taskNumber in ${error.message}", expectedTaskNumber, error.taskNumber)
        assertEquals("Unexpected field in ${error.message}", expectedField, error.field)
        assertTrue(error.reason.isNotBlank())
        assertTrue(error.message.contains(expectedField))
        if (expectedTaskNumber != null) {
            assertTrue(error.message.contains("Task $expectedTaskNumber"))
        }
        if (expectedReasonFragment != null) {
            assertTrue(
                "Expected '${error.reason}' to contain '$expectedReasonFragment'",
                error.reason.contains(expectedReasonFragment, ignoreCase = true),
            )
        }
        return error
    }

    @Test
    fun `round trip preserves all fields through render and parse`() {
        val original = TaskPackage(
            tasks = listOf(
                TaskPackageTask(
                    repository = "acme/widgets",
                    title = "Task status guide",
                    objective = "Write a short guide to the four task statuses.",
                    description = "Create one Markdown file. No code changes.",
                    successCriteria = listOf("All four statuses appear in order", "Examples are concise"),
                    deliverables = listOf(
                        TaskPackageDeliverable(
                            path = "docs/status-guide.md",
                            required = true,
                            description = "The guide",
                            mediaType = "text/markdown",
                            maxBytes = 65536L,
                        ),
                        TaskPackageDeliverable(
                            path = "docs/notes.txt",
                            required = false,
                        ),
                    ),
                    inputs = listOf(
                        TaskPackageInput(path = "facts.md", content = "Status list"),
                    ),
                    agentCapability = AgentCapability.PATCH_ONLY,
                ),
            ),
        )

        val rendered = TaskPackage.render(original)
        val parsed = TaskPackage.parse(rendered)

        assertTrue(parsed is TaskPackageParseResult.Success)
        assertEquals(original, (parsed as TaskPackageParseResult.Success).taskPackage)
    }

    @Test
    fun `round trip through TaskSetupDraft assigns fresh task and execution IDs`() {
        val pkgResult = TaskPackage.parse(
            validPackageJson(
                tasksJson = listOf(
                    validTaskJson(title = "Task A", agentCapability = "git"),
                    validTaskJson(title = "Task B", repository = null, description = null, inputs = null, agentCapability = null),
                ).joinToString(",\n"),
            ),
        )
        assertTrue(pkgResult is TaskPackageParseResult.Success)
        val pkg = (pkgResult as TaskPackageParseResult.Success).taskPackage

        val identity = FakeIdentityGenerator()
        val drafts = pkg.toDrafts(identity = identity, updatedAtMillis = 1234L)
        assertEquals(2, drafts.size)

        assertEquals("task-pkg-1", drafts[0].id)
        assertEquals("exec-pkg-1", drafts[0].executionId)
        assertEquals("acme/widgets", drafts[0].repository)
        assertEquals(AgentCapability.RUNS_GIT, drafts[0].capability)
        assertEquals("text/markdown", drafts[0].deliverables[0].mediaType)
        assertEquals("input-1", drafts[0].inputs[0].id)
        assertEquals(TaskSetupContractBuilder.digestOf("Draft, Provisioned, Submitted, Committed."), drafts[0].inputs[0].digest)
        assertEquals(1234L, drafts[0].updatedAtMillis)

        assertEquals("task-pkg-2", drafts[1].id)
        assertEquals("exec-pkg-2", drafts[1].executionId)
        assertEquals("", drafts[1].repository)
        assertEquals("", drafts[1].description)
        assertTrue(drafts[1].inputs.isEmpty())
        assertEquals(AgentCapability.UNSURE, drafts[1].capability)
        assertNotEquals(drafts[0].id, drafts[1].id)
        assertNotEquals(drafts[0].executionId, drafts[1].executionId)

        val reExported = TaskPackage.fromDrafts(drafts)
        val reParsed = TaskPackage.parse(TaskPackage.render(reExported))
        assertTrue(reParsed is TaskPackageParseResult.Success)
        val finalDraft = (reParsed as TaskPackageParseResult.Success).taskPackage.toDrafts(identity = FakeIdentityGenerator())[0]
        assertEquals(drafts[0].title, finalDraft.title)
        assertEquals(drafts[0].objective, finalDraft.objective)
        assertEquals(drafts[0].description, finalDraft.description)
        assertEquals(drafts[0].successCriteria, finalDraft.successCriteria)
        assertEquals(drafts[0].capability, finalDraft.capability)

        val contract = TaskSetupContractBuilder.build(
            draft = drafts[0],
            executionId = drafts[0].executionId,
            branch = "bbranch/" + drafts[0].id,
            baseRevision = "abc123",
        )
        assertTrue(ContractValidator().validate(contract).isEmpty())
    }

    @Test
    fun `parses capability wire values git patch text and unsure`() {
        val cases = mapOf(
            "git" to AgentCapability.RUNS_GIT,
            "patch" to AgentCapability.PATCH_ONLY,
            "text" to AgentCapability.TEXT_ONLY,
            "unsure" to AgentCapability.UNSURE,
        )
        for ((wire, expected) in cases) {
            val result = TaskPackage.parse(validPackageJson(tasksJson = validTaskJson(agentCapability = wire)))
            assertTrue(result is TaskPackageParseResult.Success)
            assertEquals(expected, (result as TaskPackageParseResult.Success).taskPackage.tasks.single().agentCapability)
        }
    }

    @Test
    fun `accepts json wrapped in markdown code fence`() {
        val fencedJson = "```json\n${validPackageJson()}\n```"
        val parsedJson = TaskPackage.parse(fencedJson)
        assertTrue(parsedJson is TaskPackageParseResult.Success)

        val plainFence = "  ```\r\n${validPackageJson()}\r\n```  "
        val parsedPlain = TaskPackage.parse(plainFence)
        assertTrue(parsedPlain is TaskPackageParseResult.Success)

        val bodyWithBackticks = validPackageJson(
            tasksJson = validTaskJson(description = "Use ```kotlin\nprintln()\n``` in examples."),
        )
        val nestedFence = "```json\n$bodyWithBackticks\n```"
        val parsedNested = TaskPackage.parse(nestedFence)
        assertTrue(parsedNested is TaskPackageParseResult.Success)
        assertTrue((parsedNested as TaskPackageParseResult.Success).taskPackage.tasks.single().description.contains("```kotlin"))
    }

    @Test
    fun `refuses unclosed markdown code fence`() {
        val unclosed = "```json\n${validPackageJson()}"
        assertFailure(unclosed, null, "package", "fence")
    }

    @Test
    fun `refuses blank input`() {
        assertFailure("   \n  ", null, "package", "empty")
    }

    @Test
    fun `refuses invalid json`() {
        assertFailure("{not valid json", null, "package", "Invalid JSON")
    }

    @Test
    fun `refuses non object root`() {
        assertFailure("[1, 2, 3]", null, "package", "object")
    }

    @Test
    fun `refuses package larger than 1 MB`() {
        val bigContent = "a".repeat(TaskPackage.MAX_PACKAGE_BYTES + 1)
        val bigPackage = validPackageJson(
            tasksJson = validTaskJson(
                inputs = """[{ "path": "big.txt", "content": "$bigContent" }]""",
            ),
        )
        assertFailure(bigPackage, null, "package", "1 MB")
    }

    @Test
    fun `refuses wrong package name`() {
        assertFailure(validPackageJson(packageName = "\"other-package\""), null, "package", "bbranch-task-package")
    }

    @Test
    fun `refuses wrong version`() {
        assertFailure(validPackageJson(version = "2"), null, "version", "Unsupported package version")
        assertFailure(validPackageJson(version = "\"1\""), null, "version", "integer")
        assertFailure(validPackageJson(version = "1.5"), null, "version", "integer")
    }

    @Test
    fun `refuses zero or more than twenty tasks`() {
        val emptyTasks = """{"package":"bbranch-task-package","version":1,"tasks":[]}"""
        assertFailure(emptyTasks, null, "tasks", "at least 1")

        val twentyOneTasks = (1..21).joinToString(",") { validTaskJson(title = "Task $it") }
        assertFailure(validPackageJson(tasksJson = twentyOneTasks), null, "tasks", "at most 20")
    }

    @Test
    fun `refuses unknown top level field`() {
        assertFailure(validPackageJson(extraTopLevel = "\"extra_field\": true"), null, "extra_field", "Unknown field")
    }

    @Test
    fun `refuses unknown task field and names task number`() {
        val tasks = listOf(
            validTaskJson(title = "Valid first"),
            validTaskJson(title = "Invalid second", extraFields = "\"mystery\": 123"),
        ).joinToString(",")
        assertFailure(validPackageJson(tasksJson = tasks), 2, "mystery", "Unknown field")
    }

    @Test
    fun `refuses blank title`() {
        assertFailure(validPackageJson(tasksJson = validTaskJson(title = "   ")), 1, "title", "blank")
    }

    @Test
    fun `refuses blank objective`() {
        assertFailure(validPackageJson(tasksJson = validTaskJson(objective = "")), 1, "objective", "blank")
    }

    @Test
    fun `refuses empty or blank success criteria`() {
        assertFailure(validPackageJson(tasksJson = validTaskJson(successCriteria = "[]")), 1, "success_criteria", "At least one")
        assertFailure(validPackageJson(tasksJson = validTaskJson(successCriteria = """["ok", "  "]""")), 1, "success_criteria[1]", "blank")
    }

    @Test
    fun `refuses empty deliverables`() {
        assertFailure(validPackageJson(tasksJson = validTaskJson(deliverables = "[]")), 1, "deliverables", "At least one")
    }

    @Test
    fun `refuses invalid agent capability`() {
        assertFailure(
            validPackageJson(tasksJson = validTaskJson(agentCapability = "writes_files")),
            1,
            "agent_capability",
            "Unsupported agent_capability",
        )
    }

    @Test
    fun `refuses non positive deliverable max_bytes`() {
        val raw = validPackageJson(
            tasksJson = validTaskJson(
                deliverables = """[{ "path": "docs/a.md", "max_bytes": 0 }]""",
            ),
        )
        assertFailure(raw, 1, "deliverables[0].max_bytes", "positive integer")
    }

    @Test
    fun `refuses duplicate deliverable paths case insensitively`() {
        val raw = validPackageJson(
            tasksJson = validTaskJson(
                deliverables = """
                    [
                      { "path": "docs/Guide.md" },
                      { "path": "docs/guide.md" }
                    ]
                """.trimIndent(),
            ),
        )
        assertFailure(raw, 1, "deliverables[1].path", "Duplicate deliverable path")
    }

    @Test
    fun `refuses duplicate input paths case insensitively`() {
        val raw = validPackageJson(
            tasksJson = validTaskJson(
                inputs = """
                    [
                      { "path": "Notes/Facts.md", "content": "one" },
                      { "path": "notes/facts.md", "content": "two" }
                    ]
                """.trimIndent(),
            ),
        )
        assertFailure(raw, 1, "inputs[1].path", "Duplicate input path")
    }

    @Test
    fun `refuses path policy violations on deliverables and inputs`() {
        val deniedAndUnsafe = listOf(
            "../secret.txt",
            "/etc/passwd",
            "docs%2Fguide.md",
            "C:\\guide.txt",
            "docs/",
            ".git/config",
            "nested/.git/hooks/pre-commit",
            ".github/workflows/ci.yml",
            ".bbranch/tasks/t1/task.json",
        )
        for (badPath in deniedAndUnsafe) {
            val badDeliverable = validPackageJson(
                tasksJson = validTaskJson(
                    deliverables = Json.write(
                        com.inscopexlabs.gitana.bbranch.contract.jsonArray(
                            listOf(jsonObject("path" to badPath.toJson())),
                        ),
                    ),
                ),
            )
            assertFailure(badDeliverable, 1, "deliverables[0].path")

            val badInput = validPackageJson(
                tasksJson = validTaskJson(
                    inputs = Json.write(
                        com.inscopexlabs.gitana.bbranch.contract.jsonArray(
                            listOf(jsonObject("path" to badPath.toJson(), "content" to "x".toJson())),
                        ),
                    ),
                ),
            )
            assertFailure(badInput, 1, "inputs[0].path")
        }
    }

    @Test
    fun `refuses whole package on first invalid task`() {
        val tasks = listOf(
            validTaskJson(title = "Task one ok"),
            validTaskJson(title = "  "),
            validTaskJson(objective = "  "),
        ).joinToString(",")
        assertFailure(validPackageJson(tasksJson = tasks), 2, "title", "blank")
    }

    @Test
    fun `refuses forbidden fields at package task deliverable and input levels`() {
        val taskForbidden = listOf(
            "\"task_id\": \"task-1\"" to "task_id",
            "\"execution_id\": \"exec-1\"" to "execution_id",
            "\"branch\": \"bbranch/t1\"" to "branch",
            "\"commit_sha\": \"abc123\"" to "commit_sha",
            "\"digest\": \"sha\"" to "digest",
            "\"created_by\": \"github:1:alice\"" to "created_by",
            "\"token\": \"ghp_secret\"" to "token",
            "\"approved_write_paths\": [\"docs/a.md\"]" to "approved_write_paths",
            "\"denied_paths\": [\".git/\"]" to "denied_paths",
            "\"transport\": {\"preferred\": \"patch\"}" to "transport",
            "\"execution\": {\"max_attempts\": 2}" to "execution",
            "\"limits\": {\"max_total_bytes\": 100}" to "limits",
            "\"progress\": \"done\"" to "progress",
            "\"history\": []" to "history",
        )
        for ((fieldJson, fieldName) in taskForbidden) {
            val raw = validPackageJson(tasksJson = validTaskJson(extraFields = fieldJson))
            assertFailure(raw, 1, fieldName, "Forbidden field")
        }

        val deliverableForbidden = validPackageJson(
            tasksJson = validTaskJson(
                deliverables = """[{ "path": "docs/a.md", "validator": "markdown-basic" }]""",
            ),
        )
        assertFailure(deliverableForbidden, 1, "deliverables[0].validator", "Forbidden field")

        val inputForbidden = validPackageJson(
            tasksJson = validTaskJson(
                inputs = """[{ "path": "facts.md", "content": "hi", "digest": "abc" }]""",
            ),
        )
        assertFailure(inputForbidden, 1, "inputs[0].digest", "Forbidden field")

        val topForbidden = validPackageJson(extraTopLevel = "\"token\": \"secret\"")
        assertFailure(topForbidden, null, "token", "Forbidden field")
    }
}
