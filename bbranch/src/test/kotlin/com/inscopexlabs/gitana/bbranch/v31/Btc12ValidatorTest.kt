package com.inscopexlabs.gitana.bbranch.v31

import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12IssueCode
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Validator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tests of the cross field rules of a contract.
 */
class Btc12ValidatorTest {

    private val quote: String = V31Fixture.QUOTE

    private fun validate(text: String): List<Btc12IssueCode> =
        Btc12Validator.validate(Btc12Contract.parse(text)).map { issue -> issue.code }

    private fun assertRefused(text: String, expected: Btc12IssueCode) {
        val codes = validate(text)
        assertTrue("the codes are " + codes, codes.contains(expected))
    }

    @Test
    fun `the contract of the fixture satisfies every rule`() {
        assertEquals(emptyList<Btc12IssueCode>(), validate(V31Fixture.contractText()))
    }

    @Test
    fun `a branch that is not bound to the task id is refused`() {
        val text = V31Fixture.contractText()
            .replace("branch: " + quote + V31Fixture.BRANCH + quote, "branch: " + quote + "task/task-other12345" + quote)
        assertTrue(validate(text).contains(Btc12IssueCode.BRANCH_BINDING))
    }

    @Test
    fun `criteria that differ from the success criteria are refused`() {
        val text = V31Fixture.contractText().replaceFirst(
            "- " + quote + "The gate refuses a delivery that carries the dossier namespace." + quote,
            "- " + quote + "Another criterion." + quote,
        )
        assertTrue(validate(text).contains(Btc12IssueCode.CRITERIA_MISMATCH))
    }

    @Test
    fun `an artefact outside the approved write paths is refused`() {
        val text = V31Fixture.contractText().replace("bbranch/src/main/kotlin/Gate.kt", "docs/readme.md")
        assertRefused(text, Btc12IssueCode.PATH_OUTSIDE_APPROVED)
    }

    @Test
    fun `an artefact inside a denied path is refused`() {
        val text = V31Fixture.contractText()
            .replace("bbranch/src/main/kotlin/Gate.kt", ".build-branch/dossier/spec/gate.kt")
        assertRefused(text, Btc12IssueCode.PATH_DENIED)
    }

    @Test
    fun `budgets that contradict one another are refused`() {
        val text = V31Fixture.contractText().replace("context_bytes_total: 1048576", "context_bytes_total: 1024")
        assertTrue(validate(text).contains(Btc12IssueCode.BUDGET_INCONSISTENT))
    }

    @Test
    fun `a task that requires itself is refused`() {
        val text = V31Fixture.contractText().replace("requires: []", "requires: [" + quote + V31Fixture.TASK_ID + quote + "]")
        assertTrue(validate(text).contains(Btc12IssueCode.DEPENDENCY_SELF_REFERENCE))
    }

    @Test
    fun `a supersession without a digest is refused`() {
        val text = V31Fixture.contractText().replace(
            "created_at: " + quote + "2026-12-08T10:00:00Z" + quote,
            "created_at: " + quote + "2026-12-08T10:00:00Z" + quote +
                "\n  supersedes_task_id: " + quote + "task-other12345" + quote,
        )
        assertTrue(validate(text).contains(Btc12IssueCode.SUPERSESSION_INCOMPLETE))
    }

    @Test
    fun `an invariant that the dossier does not declare is refused`() {
        val text = V31Fixture.contractText().replace(
            "      path: " + quote + ".build-branch/dossier/invariants/checkable/gate.md" + quote,
            "      path: " + quote + ".build-branch/dossier/invariants/checkable/other.md" + quote,
        )
        assertRefused(text, Btc12IssueCode.CATEGORY_MISMATCH)
    }
}
