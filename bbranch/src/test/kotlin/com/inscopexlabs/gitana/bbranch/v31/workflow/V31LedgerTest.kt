package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.V31Fixture
import com.inscopexlabs.gitana.bbranch.v31.freeze.FreezeGate
import com.inscopexlabs.gitana.bbranch.v31.records.InMemoryTrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseIssuance
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tests of the typed reads and of the projection of the trusted record store.
 */
class V31LedgerTest {

    private val store = InMemoryTrustedRecordStore()
    private val ledger = V31Ledger(store)

    private fun baseline(): TaskBaselineRecord = FreezeGate.evaluate(V31Fixture.freezeInput()).baseline!!

    private fun issuance(responseId: String = "resp-0001-7f3a9c2e"): ResponseIssuance = ResponseIssuance(
        taskId = V31Fixture.TASK_ID,
        responseId = responseId,
        agentId = "claude-code-cli",
        assignmentId = V31Fixture.ASSIGNMENT_ID,
        contractSha = V31Fixture.contract().contractSha,
        dossierManifestSha = V31Fixture.manifest().manifestSha,
        taskIssueHeadSha = V31Fixture.BASE_SHA,
        issueBaseSha = V31Fixture.BASE_SHA,
        permittedBranch = V31.responseBranch(V31Fixture.TASK_ID, responseId),
        permittedWriteRoots = listOf(V31.DELIVERABLES_ROOT, V31.REPORTS_ROOT),
        credentialId = "cred-8d4e2f1a9c0b",
        issuedAt = "2026-12-09T10:00:00Z",
        credentialExpiresAt = "2026-12-09T12:00:00Z",
        expectedDeliveryMode = "unified_diff_v1",
    )

    @Test
    fun `a baseline survives the store`() {
        val written = baseline()
        ledger.recordBaseline(written, "2026-12-09T10:00:00Z")
        assertEquals(written, ledger.baseline(V31Fixture.TASK_ID))
        assertNull(ledger.baseline("task-other"))
    }

    @Test
    fun `an issuance survives the store`() {
        val written = issuance()
        ledger.recordIssuance(written, "2026-12-09T10:00:00Z")
        assertEquals(written, ledger.issuance(V31Fixture.TASK_ID, written.responseId))
        assertEquals(listOf(written), ledger.issuances(V31Fixture.TASK_ID))
    }

    @Test
    fun `the digests of a validation survive the store`() {
        val written = ValidationRecord(
            taskId = V31Fixture.TASK_ID,
            responseId = "resp-0001-7f3a9c2e",
            responseCommitSha = "c111111111111111111111111111111111111111",
            issueBaseSha = V31Fixture.BASE_SHA,
            contractSha = V31Fixture.contract().contractSha,
            dossierManifestSha = V31Fixture.manifest().manifestSha,
            accepted = true,
            gatesPassed = listOf("R1", "R2"),
            gatesFailed = emptyList(),
            approvedPaths = listOf("a.kt"),
            deliverableDigests = mapOf("d.patch" to "ab".repeat(32)),
            recordedAt = "2026-12-09T10:00:00Z",
        )
        val stored = ledger.recordValidation(written, "2026-12-09T10:00:00Z")
        val read = ledger.validationById(stored.recordId)
        assertEquals(mapOf("d.patch" to "ab".repeat(32)), read?.deliverableDigests)
        assertEquals(written.copy(recordId = stored.recordId), read)
    }

    @Test
    fun `a task without a baseline projects as not frozen`() {
        val view = ledger.project(V31Fixture.TASK_ID)
        assertFalse(view.frozen)
        assertTrue(view.responses.isEmpty())
    }

    @Test
    fun `an issued response projects as issued`() {
        ledger.recordBaseline(baseline(), "2026-12-09T10:00:00Z")
        ledger.recordIssuance(issuance(), "2026-12-09T10:00:00Z")
        val view = ledger.project(V31Fixture.TASK_ID)
        assertTrue(view.frozen)
        assertEquals(V31Fixture.BASE_SHA, view.baseSha)
        assertEquals(listOf(ResponseState.ISSUED), view.responses.map { it.state })
        assertEquals(0, view.responses.single().revision)
        assertFalse(view.delivered)
        assertFalse(view.pausedForStaleMain)
    }
}
