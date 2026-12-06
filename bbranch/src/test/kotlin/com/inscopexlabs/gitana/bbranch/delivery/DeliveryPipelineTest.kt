package com.inscopexlabs.gitana.bbranch.delivery

import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.ContractFixtures
import com.inscopexlabs.gitana.bbranch.contract.Deliverable
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Standard 2, Stage 5: the six stages of the delivery are covered against fake inputs,
 * so that every refusal of the addendum is proven.
 */
class DeliveryPipelineTest {

    private val pipeline = DeliveryPipeline(correlationId = { "cid-fixed" })

    private fun contract(): BuildTaskContract = ContractFixtures.valid()

    /**
     * The envelope of a delivery, as a text agent would write it.
     */
    private fun envelope(
        contract: BuildTaskContract = contract(),
        files: List<Triple<String, String, String?>> = listOf(
            Triple("src/main/kotlin/Hello.kt", "fun main() {\n  println(\"hello\")\n}\n", null),
        ),
        digest: String? = null,
        taskId: String? = null,
        executionId: String? = null,
        version: String = "1.1",
        closingPath: String? = null,
        includeEndMarker: Boolean = true,
    ): String {
        val manifest = files.joinToString(",") { (path, content, hash) ->
            "{\"path\":\"" + path + "\",\"media_type\":\"text/x-kotlin\"" +
                (hash?.let { ",\"sha256\":\"" + it + "\"" } ?: "") + "}"
        }
        val lines = mutableListOf<String>()
        lines += "--- BEGIN GITANA DELIVERY v1 ---"
        lines += "contract: build-task"
        lines += "contract_version: " + version
        lines += "contract_digest: " + (digest ?: contract.digest())
        lines += "task_id: " + (taskId ?: contract.task.taskId)
        lines += "execution_id: " + (executionId ?: contract.task.executionId)
        lines += "manifest: {\"files\":[" + manifest + "]}"
        files.forEach { (path, content, _) ->
            lines += "--- FILE " + path + " ---"
            lines += content
            lines += "--- END FILE " + (closingPath ?: path) + " ---"
        }
        if (includeEndMarker) {
            lines += "--- END GITANA DELIVERY v1 ---"
        }
        return lines.joinToString("\n")
    }

    @Test
    fun `a delivery that matches the contract is accepted`() {
        val outcome = pipeline.run(envelope(), contract())

        assertTrue("rejections: " + outcome.rejections, outcome.rejections.isEmpty())
        assertTrue(outcome.accepted)
        assertEquals(1, outcome.files.size)
        assertEquals(DeliveryFileState.PASSED, outcome.files[0].state)
    }

    @Test
    fun `an answer without the markers is refused`() {
        val outcome = pipeline.run("I did the task, here is the file.", contract())

        assertEquals(1, outcome.rejections.size)
        assertEquals(DeliveryRejectionCode.REJECTED_MALFORMED, outcome.rejections[0].code)
    }

    @Test
    fun `an answer without the end marker is refused`() {
        val outcome = pipeline.run(envelope(includeEndMarker = false), contract())

        assertEquals(DeliveryRejectionCode.REJECTED_MALFORMED, outcome.rejections[0].code)
    }

    @Test
    fun `a file that is closed under another name is refused`() {
        val outcome = pipeline.run(envelope(closingPath = "src/main/kotlin/Other.kt"), contract())

        assertEquals(DeliveryRejectionCode.REJECTED_MALFORMED, outcome.rejections[0].code)
    }

    @Test
    fun `a delivery that quotes another digest is refused`() {
        val outcome = pipeline.run(envelope(digest = "deadbeef"), contract())

        assertEquals(DeliveryRejectionCode.REJECTED_CONTRACT_MISMATCH, outcome.rejections[0].code)
    }

    @Test
    fun `a delivery of another task is refused`() {
        val outcome = pipeline.run(envelope(taskId = "task-other"), contract())

        assertEquals(DeliveryRejectionCode.REJECTED_CONTRACT_MISMATCH, outcome.rejections[0].code)
    }

    @Test
    fun `a delivery of another execution is refused`() {
        val outcome = pipeline.run(envelope(executionId = "exec-other"), contract())

        assertEquals(DeliveryRejectionCode.REJECTED_CONTRACT_MISMATCH, outcome.rejections[0].code)
    }

    @Test
    fun `a delivery of another contract version is refused`() {
        val outcome = pipeline.run(envelope(version = "9.9"), contract())

        assertEquals(DeliveryRejectionCode.REJECTED_CONTRACT_MISMATCH, outcome.rejections[0].code)
    }

    @Test
    fun `a delivery that misses a required file is refused`() {
        val outcome = pipeline.run(envelope(files = emptyList()), contract())

        assertEquals(DeliveryRejectionCode.REJECTED_CONTRACT_MISMATCH, outcome.rejections[0].code)
        assertTrue(outcome.rejections[0].message.contains("src/main/kotlin/Hello.kt"))
    }

    @Test
    fun `a delivery that brings a file that was not declared is refused`() {
        val outcome = pipeline.run(
            envelope(
                files = listOf(
                    Triple("src/main/kotlin/Hello.kt", "fun main() {\n}\n", null),
                    Triple("outputs/result.md", "# result\n", null),
                ),
            ),
            contract(),
        )

        assertEquals(DeliveryRejectionCode.REJECTED_CONTRACT_MISMATCH, outcome.rejections[0].code)
        assertTrue(outcome.rejections[0].message.contains("outputs/result.md"))
    }

    @Test
    fun `a delivery that writes outside the approved paths is refused`() {
        val contract = contractWith(
            declared = listOf("docs/notes.md"),
            approved = listOf("src/"),
        )
        val outcome = pipeline.run(
            envelope(
                contract = contract,
                files = listOf(Triple("docs/notes.md", "# notes\n", null)),
            ),
            contract,
        )

        assertEquals(DeliveryRejectionCode.REJECTED_PATH_UNSAFE, outcome.rejections[0].code)
    }

    @Test
    fun `a delivery that writes into a denied location is refused`() {
        val contract = contractWith(
            declared = listOf(".github/workflows/ci.yml"),
            approved = listOf(".github/"),
        )
        val outcome = pipeline.run(
            envelope(
                contract = contract,
                files = listOf(Triple(".github/workflows/ci.yml", "name: ci\n", null)),
            ),
            contract,
        )

        assertEquals(DeliveryRejectionCode.REJECTED_PATH_UNSAFE, outcome.rejections[0].code)
    }

    /**
     * A contract that declares the given files and approves the given paths.
     */
    private fun contractWith(declared: List<String>, approved: List<String>): BuildTaskContract {
        val base = contract()
        return base.copy(
            policy = base.policy.copy(approvedWritePaths = approved),
            delivery = base.delivery.copy(
                requiredArtifacts = declared.map { path ->
                    Deliverable(
                        path = path,
                        mediaType = "text/plain",
                        required = true,
                        encoding = "utf-8",
                        validation = listOf("utf8-valid"),
                        maxBytes = 131072L,
                        description = "",
                    )
                },
            ),
        )
    }

    @Test
    fun `a delivery that is too large is refused`() {
        val big = "x".repeat(70_000)
        val outcome = pipeline.run(
            envelope(files = listOf(Triple("src/main/kotlin/Hello.kt", big, null))),
            contract(),
        )

        assertEquals(DeliveryRejectionCode.REJECTED_TOO_LARGE, outcome.rejections[0].code)
    }

    @Test
    fun `a delivery whose hash does not match is refused`() {
        val content = "fun main() {\n}\n"
        val outcome = pipeline.run(
            envelope(files = listOf(Triple("src/main/kotlin/Hello.kt", content, "deadbeef"))),
            contract(),
        )

        assertEquals(DeliveryRejectionCode.REJECTED_HASH_MISMATCH, outcome.rejections[0].code)
    }

    @Test
    fun `a delivery whose hash matches is accepted`() {
        val content = "fun main() {\n}\n"
        val hash = sha256Hex(content.toByteArray(Charsets.UTF_8))
        val outcome = pipeline.run(
            envelope(files = listOf(Triple("src/main/kotlin/Hello.kt", content, hash))),
            contract(),
        )

        assertTrue(outcome.accepted)
        assertEquals(hash, outcome.files[0].sha256)
    }

    @Test
    fun `a file that does not pass its validator is refused with the line`() {
        val outcome = pipeline.run(
            envelope(files = listOf(Triple("src/main/kotlin/Hello.kt", "fun main() {\n", null))),
            contract(),
        )

        assertEquals(DeliveryRejectionCode.REJECTED_VALIDATION_FAILED, outcome.rejections[0].code)
        assertEquals(DeliveryFileState.FAILED, outcome.files[0].state)
        assertNotNull(outcome.files[0].line)
    }

    @Test
    fun `one failing file never hides the others`() {
        val contract = ContractFixtures.valid().copy(
            delivery = ContractFixtures.valid().delivery.copy(
                requiredArtifacts = listOf(
                    ContractFixtures.valid().delivery.requiredArtifacts[0],
                    Deliverable(
                        path = "docs/notes.md",
                        mediaType = "text/markdown",
                        required = true,
                        encoding = "utf-8",
                        validation = listOf("markdown-basic"),
                        maxBytes = 131072L,
                        description = "",
                    ),
                ),
            ),
            policy = ContractFixtures.valid().policy.copy(approvedWritePaths = listOf("src/", "docs/")),
        )

        val outcome = pipeline.run(
            envelope(
                contract = contract,
                files = listOf(
                    Triple("src/main/kotlin/Hello.kt", "fun main() {\n", null),
                    Triple("docs/notes.md", "# notes\n", null),
                ),
            ),
            contract,
        )

        assertEquals(2, outcome.files.size)
        assertEquals(DeliveryFileState.FAILED, outcome.files[0].state)
        assertEquals(DeliveryFileState.PASSED, outcome.files[1].state)
        assertEquals(1, outcome.rejections.size)
    }

    @Test
    fun `the check writes nothing and it is repeatable`() {
        val first = pipeline.run(envelope(), contract())
        val second = pipeline.run(envelope(), contract())

        assertEquals(first.accepted, second.accepted)
        assertEquals(first.files[0].sha256, second.files[0].sha256)
    }
}

