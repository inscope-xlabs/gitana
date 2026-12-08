package com.inscopexlabs.gitana.bbranch.v31.response

import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.V31Fixture
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierTree
import com.inscopexlabs.gitana.bbranch.v31.freeze.FreezeGate
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tests of the gate of a response.
 */
class ResponseGateTest {

    private val responseId = "resp-0001-7f3a9c2e"
    private val deliverable = ".build-branch/response/deliverables/fix.patch"

    private val patchText = """
        diff --git a/bbranch/src/main/kotlin/Gate.kt b/bbranch/src/main/kotlin/Gate.kt
        --- a/bbranch/src/main/kotlin/Gate.kt
        +++ b/bbranch/src/main/kotlin/Gate.kt
        @@ -1,1 +1,2 @@
         class Gate
        +class Gate2
    """.trimIndent() + "\n"

    private val baseTree = mapOf(
        "bbranch/src/main/kotlin/Gate.kt" to "class Gate\n".toByteArray(Charsets.UTF_8),
        "docs/readme.md" to "The readme.\n".toByteArray(Charsets.UTF_8),
    )

    private fun issuance(): ResponseIssuance = ResponseIssuance(
        taskId = V31Fixture.TASK_ID,
        responseId = responseId,
        agentId = "claude-code-cli",
        assignmentId = V31Fixture.ASSIGNMENT_ID,
        contractSha = V31Fixture.contract().contractSha,
        dossierManifestSha = V31Fixture.manifest().manifestSha,
        taskIssueHeadSha = V31Fixture.BASE_SHA,
        issueBaseSha = V31Fixture.BASE_SHA,
        permittedBranch = V31.responseBranch(V31Fixture.TASK_ID, responseId),
        permittedWriteRoots = ResponseWritePolicy.WRITABLE_ROOTS,
        credentialId = "cred-8d4e2f1a9c0b",
        issuedAt = "2026-12-08T13:00:00Z",
        credentialExpiresAt = "2026-12-08T15:00:00Z",
        expectedDeliveryMode = "unified_diff_v1",
    )

    private fun submission(): ResponseSubmission = ResponseSubmission(
        taskId = V31Fixture.TASK_ID,
        responseId = responseId,
        revision = 1,
        supersedesCommitSha = null,
        commitSha = "c111111111111111111111111111111111111111",
        contractSha = V31Fixture.contract().contractSha,
        dossierManifestSha = V31Fixture.manifest().manifestSha,
        issueBaseSha = V31Fixture.BASE_SHA,
        transport = "unified_diff_v1",
        agentVerified = false,
        submittedAt = "2026-12-08T14:00:00Z",
    )

    private fun exitReport(deliverablePath: String = deliverable, assignment: String = V31Fixture.ASSIGNMENT_ID): String = """
        report_version: 1
        task_id: "task-k9m2p4q7x1"
        response_id: "resp-0001-7f3a9c2e"
        assignment_id: "$assignment"
        contract_sha: "${V31Fixture.contract().contractSha}"
        issue_base_sha: "${V31Fixture.BASE_SHA}"
        transport: "unified_diff_v1"
        status: "complete"
        deliverables:
          - deliverable_path: "$deliverablePath"
        summary: "The gate refuses a delivery that carries the dossier namespace."
        generated_at: "2026-12-08T14:00:00Z"
    """.trimIndent() + "\n"

    private fun baseline(): TaskBaselineRecord =
        FreezeGate.evaluate(V31Fixture.freezeInput()).baseline!!

    private fun input(
        contract: Btc12Contract = V31Fixture.contract(),
        deliverables: Map<String, ByteArray> = mapOf(deliverable to patchText.toByteArray(Charsets.UTF_8)),
        reports: Map<String, ByteArray> = mapOf(
            ResponseGate.EXIT_REPORT_PATH to exitReport().toByteArray(Charsets.UTF_8),
        ),
        dossier: DossierTree = V31Fixture.dossier(),
        ancestry: List<String> = listOf("c111111111111111111111111111111111111111", V31Fixture.BASE_SHA),
        changedPaths: List<String> = listOf(deliverable, ResponseGate.EXIT_REPORT_PATH),
    ): ResponseGateInput = ResponseGateInput(
        issuance = issuance(),
        submission = submission(),
        contract = contract,
        baseline = baseline(),
        inheritedDossier = dossier,
        deliverables = deliverables,
        reports = reports,
        baseTree = baseTree,
        ancestry = ancestry,
        changedPaths = changedPaths,
    )

    @Test
    fun `a valid response passes every gate`() {
        val outcome = ResponseGate.evaluate(input())
        assertEquals(emptyList<String>(), outcome.failures.map { it.gate + " " + it.message })
        assertTrue(outcome.accepted)
    }

    @Test
    fun `a response that does not descend from the issue base is refused`() {
        val outcome = ResponseGate.evaluate(input(ancestry = listOf("c111111111111111111111111111111111111111")))
        assertTrue(outcome.failedGates.contains("R1"))
        assertFalse(outcome.accepted)
    }

    @Test
    fun `a change outside the roots is refused`() {
        val outcome = ResponseGate.evaluate(input(changedPaths = listOf("bbranch/src/main/kotlin/Gate.kt")))
        assertTrue(outcome.failedGates.contains("R2"))
    }

    @Test
    fun `a change of the dossier is refused`() {
        val outcome = ResponseGate.evaluate(input(changedPaths = listOf(".build-branch/dossier/spec/spec.md")))
        assertTrue(outcome.failedGates.contains("R2"))
    }

    @Test
    fun `a missing exit report is refused`() {
        val outcome = ResponseGate.evaluate(input(reports = emptyMap()))
        assertTrue(outcome.failedGates.contains("R3"))
    }

    @Test
    fun `an exit report that names another assignment is refused`() {
        val outcome = ResponseGate.evaluate(
            input(
                reports = mapOf(
                    ResponseGate.EXIT_REPORT_PATH to
                        exitReport(assignment = "asgn-other12345").toByteArray(Charsets.UTF_8),
                ),
            ),
        )
        assertTrue(outcome.failedGates.contains("R8"))
    }

    @Test
    fun `a deliverable that the report names but the response does not hold is refused`() {
        val outcome = ResponseGate.evaluate(
            input(
                reports = mapOf(
                    ResponseGate.EXIT_REPORT_PATH to exitReport(
                        deliverablePath = ".build-branch/response/deliverables/other.patch",
                    ).toByteArray(Charsets.UTF_8),
                ),
            ),
        )
        assertTrue(outcome.failedGates.contains("R4"))
    }

    @Test
    fun `a deliverable that the report does not name is refused`() {
        val outcome = ResponseGate.evaluate(
            input(
                deliverables = mapOf(
                    deliverable to patchText.toByteArray(Charsets.UTF_8),
                    ".build-branch/response/deliverables/extra.patch" to patchText.toByteArray(Charsets.UTF_8),
                ),
            ),
        )
        assertTrue(outcome.failedGates.contains("R4"))
    }

    @Test
    fun `a patch that does not apply is refused`() {
        val broken = """
            diff --git a/bbranch/src/main/kotlin/Gate.kt b/bbranch/src/main/kotlin/Gate.kt
            --- a/bbranch/src/main/kotlin/Gate.kt
            +++ b/bbranch/src/main/kotlin/Gate.kt
            @@ -1,1 +1,2 @@
             class SomethingElse
            +class Gate2
        """.trimIndent() + "\n"
        val outcome = ResponseGate.evaluate(
            input(deliverables = mapOf(deliverable to broken.toByteArray(Charsets.UTF_8))),
        )
        assertTrue(outcome.failedGates.contains("R5"))
    }

    @Test
    fun `a patch that changes a path outside the approved write paths is refused`() {
        val elsewhere = """
            diff --git a/docs/readme.md b/docs/readme.md
            --- a/docs/readme.md
            +++ b/docs/readme.md
            @@ -1,1 +1,2 @@
             The readme.
            +More of the readme.
        """.trimIndent() + "\n"
        val outcome = ResponseGate.evaluate(
            input(deliverables = mapOf(deliverable to elsewhere.toByteArray(Charsets.UTF_8))),
        )
        assertTrue(outcome.failedGates.contains("R6"))
    }

    @Test
    fun `a patch that carries a credential is refused`() {
        val leaky = patchText + "ghp_012345678901234567890123456789012345\n"
        val outcome = ResponseGate.evaluate(
            input(deliverables = mapOf(deliverable to leaky.toByteArray(Charsets.UTF_8))),
        )
        assertTrue(outcome.failedGates.contains("R7"))
    }

    @Test
    fun `a dossier that the response changed is refused`() {
        val changed = V31Fixture.dossierContent().toMutableMap()
        changed[V31.CONTRACT_PATH] = V31Fixture.contractText().toByteArray(Charsets.UTF_8)
        changed[".build-branch/dossier/spec/spec.md"] = "changed\n".toByteArray(Charsets.UTF_8)
        val outcome = ResponseGate.evaluate(input(dossier = DossierTree.of(changed)))
        assertTrue(outcome.failedGates.contains("R9"))
    }

    @Test
    fun `a response that is too large is refused`() {
        val smaller = V31Fixture.contractText().replace(
            "deliverables_bytes: 2097152",
            "deliverables_bytes: 10",
        )
        val outcome = ResponseGate.evaluate(
            input(contract = Btc12Contract.parse(smaller)),
        )
        assertTrue(outcome.failedGates.contains("R10"))
    }

    @Test
    fun `the gate records the facts that it proved`() {
        val outcome = ResponseGate.evaluate(input())
        assertEquals(V31Fixture.BASE_SHA, outcome.evidence["issue_base_sha"])
        assertEquals("c111111111111111111111111111111111111111", outcome.evidence["response_commit_sha"])
    }
}
