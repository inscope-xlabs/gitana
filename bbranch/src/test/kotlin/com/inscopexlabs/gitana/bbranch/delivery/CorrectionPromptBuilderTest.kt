package com.inscopexlabs.gitana.bbranch.delivery

import com.inscopexlabs.gitana.bbranch.contract.ContractFixtures
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Standard 2, Stage 5: the correction prompt is covered, because the operator copies it
 * and gives it to the agent.
 */
class CorrectionPromptBuilderTest {

    @Test
    fun `a file that was not declared is removed`() {
        val contract = ContractFixtures.valid()
        val outcome = DeliveryOutcome(
            accepted = false,
            files = emptyList(),
            rejections = listOf(
                DeliveryRejection(
                    code = DeliveryRejectionCode.REJECTED_CONTRACT_MISMATCH,
                    component = "contract",
                    operation = "check",
                    retryable = false,
                    correlationId = "cid",
                    message = "The answer delivers outputs/result.md, which the task does not declare.",
                    path = "outputs/result.md",
                ),
            ),
            totalBytes = 0L,
        )

        val prompt = CorrectionPromptBuilder.build(outcome, contract)

        assertTrue(prompt.contains("Remove outputs/result.md (not declared)."))
    }

    @Test
    fun `a file that is missing is added`() {
        val contract = ContractFixtures.valid()
        val outcome = DeliveryOutcome(
            accepted = false,
            files = emptyList(),
            rejections = listOf(
                DeliveryRejection(
                    code = DeliveryRejectionCode.REJECTED_CONTRACT_MISMATCH,
                    component = "contract",
                    operation = "check",
                    retryable = false,
                    correlationId = "cid",
                    message = "The answer does not deliver src/main/kotlin/Hello.kt.",
                    path = "src/main/kotlin/Hello.kt",
                ),
            ),
            totalBytes = 0L,
        )

        val prompt = CorrectionPromptBuilder.build(outcome, contract)

        assertTrue(prompt.contains("Add src/main/kotlin/Hello.kt."))
    }

    @Test
    fun `the prompt names the digest of the contract and asks for the envelope only`() {
        val contract = ContractFixtures.valid()
        val outcome = DeliveryOutcome(
            accepted = false,
            files = emptyList(),
            rejections = listOf(
                DeliveryRejection(
                    code = DeliveryRejectionCode.REJECTED_VALIDATION_FAILED,
                    component = "validator",
                    operation = "validate",
                    retryable = true,
                    correlationId = "cid",
                    message = "A bracket is open.",
                    path = "src/main/kotlin/Hello.kt",
                    line = 2,
                ),
            ),
            totalBytes = 0L,
        )

        val prompt = CorrectionPromptBuilder.build(outcome, contract)

        assertTrue(prompt.contains("Fix src/main/kotlin/Hello.kt: A bracket is open. (line 2)"))
        assertTrue(prompt.contains(contract.digest()))
        assertTrue(prompt.contains("Reply with the envelope only"))
    }
}
