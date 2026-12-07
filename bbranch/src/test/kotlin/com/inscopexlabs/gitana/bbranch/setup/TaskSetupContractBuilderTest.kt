package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.ContractValidator
import com.inscopexlabs.gitana.bbranch.contract.Transport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Standard 2, Stage 5: the builder that turns the plain language of the wizard into the
 * contract is covered, so that the contract cannot drift away from what the operator saw.
 */
class TaskSetupContractBuilderTest {

    private fun draft(
        capability: AgentCapability = AgentCapability.TEXT_ONLY,
        deliverables: List<DraftDeliverable> = listOf(
            DraftDeliverable(
                path = "src/main/kotlin/Hello.kt",
                mediaType = "text/x-kotlin",
                validator = "brackets-balanced",
                encoding = "utf-8",
                maxBytes = 65536L,
            ),
            DraftDeliverable(
                path = "docs/notes.md",
                mediaType = "text/markdown",
                validator = "markdown-basic",
                encoding = "utf-8",
                maxBytes = 131072L,
            ),
        ),
    ) = TaskSetupDraft(
        id = "task-0000000001",
        executionId = "exec-0000000002",
        repository = "acme/widgets",
        title = "Add the greeting",
        objective = "Write the greeting service.",
        successCriteria = listOf("The service greets the name."),
        deliverables = deliverables,
        capability = capability,
    )

    private fun build(draft: TaskSetupDraft) = TaskSetupContractBuilder.build(
        draft = draft,
        executionId = draft.executionId,
        branch = "bbranch/" + draft.id,
        baseRevision = "abc123",
    )

    @Test
    fun `the draft becomes a contract with the declared files`() {
        val contract = build(draft())

        assertEquals("acme/widgets", contract.repository.repository)
        assertEquals("bbranch/task-0000000001", contract.repository.branch)
        assertEquals("abc123", contract.repository.baseRevision)
        assertEquals(2, contract.delivery.requiredArtifacts.size)
        assertEquals("src/main/kotlin/Hello.kt", contract.delivery.requiredArtifacts[0].path)
        assertEquals(listOf("brackets-balanced"), contract.delivery.requiredArtifacts[0].validation)
        assertEquals(listOf("The service greets the name."), contract.task.successCriteria)
    }

    @Test
    fun `the approved write paths are the declared files and nothing else`() {
        val contract = build(draft())

        assertEquals(
            listOf("src/main/kotlin/Hello.kt", "docs/notes.md"),
            contract.policy.approvedWritePaths,
        )
    }

    @Test
    fun `the denied paths keep the protected locations out`() {
        val contract = build(draft())

        assertTrue(contract.policy.deniedPaths.contains(".git/"))
        assertTrue(contract.policy.deniedPaths.contains(".github/workflows/"))
        assertTrue(contract.policy.deniedPaths.contains(".bbranch/"))
        assertTrue(contract.policy.protectedActions.contains("merge"))
        assertTrue(contract.policy.protectedActions.contains("bypass_checks"))
        assertTrue(contract.policy.protectedActions.contains("change_policy"))
    }

    @Test
    fun `an agent that runs git may push and may answer with text`() {
        val contract = build(draft(capability = AgentCapability.RUNS_GIT))

        assertEquals(
            listOf(Transport.GIT_PUSH, Transport.STRUCTURED_TEXT_V1),
            contract.delivery.transport.allowed,
        )
        assertEquals(Transport.GIT_PUSH, contract.delivery.transport.preferred)
    }

    @Test
    fun `an agent that only replies with text may only answer with an envelope`() {
        val contract = build(draft(capability = AgentCapability.TEXT_ONLY))

        assertEquals(listOf(Transport.STRUCTURED_TEXT_V1), contract.delivery.transport.allowed)
        assertEquals(Transport.STRUCTURED_TEXT_V1, contract.delivery.transport.preferred)
    }

    @Test
    fun `an agent that returns a patch configures unified_diff_v1 with patch limits`() {
        val contract = build(draft(capability = AgentCapability.PATCH_ONLY))

        assertEquals(listOf(Transport.UNIFIED_DIFF_V1), contract.delivery.transport.allowed)
        assertEquals(Transport.UNIFIED_DIFF_V1, contract.delivery.transport.preferred)
        assertEquals(listOf(Transport.UNIFIED_DIFF_V1), contract.delivery.transport.fallbackOrder)
        assertNotNull(contract.delivery.limits.maxPatchBytes)
        assertNotNull(contract.delivery.limits.maxPatchFiles)
    }

    @Test
    fun `an operator who does not know gets the safer text path`() {
        val contract = build(draft(capability = AgentCapability.UNSURE))

        assertEquals(
            listOf(Transport.GIT_PUSH, Transport.STRUCTURED_TEXT_V1),
            contract.delivery.transport.allowed,
        )
        assertEquals(Transport.STRUCTURED_TEXT_V1, contract.delivery.transport.preferred)
        assertEquals(Transport.STRUCTURED_TEXT_V1, contract.delivery.transport.fallbackOrder.first())
    }

    @Test
    fun `an attached input is untrusted and carries a digest`() {
        val withInput = draft().copy(
            inputs = listOf(DraftInput(id = "input-1", path = "notes.txt", content = "hello")),
        )

        val contract = build(withInput)

        assertEquals(1, contract.inputs.size)
        assertEquals("untrusted", contract.inputs[0].trust)
        assertNotNull(contract.inputs[0].digest)
        assertEquals(TaskSetupContractBuilder.digestOf("hello"), contract.inputs[0].digest)
    }

    @Test
    fun `the contract survives the round trip`() {
        val contract = build(draft())

        val parsed = BuildTaskContract.parse(contract.canonicalJson())

        assertNotNull(parsed.contract)
        assertEquals(contract.task.taskId, parsed.contract!!.task.taskId)
        assertEquals(contract.delivery.requiredArtifacts.size, parsed.contract.delivery.requiredArtifacts.size)
        assertEquals(contract.digest(), parsed.contract.digest())
    }

    @Test
    fun `the digest of a contract does not change`() {
        val contract = build(draft())

        assertEquals(contract.digest(), build(draft()).digest())
        assertEquals(64, contract.digest().length)
    }

    @Test
    fun `a contract of a draft with the files is accepted by the validation`() {
        val contract = build(draft())

        assertTrue(ContractValidator().validate(contract).isEmpty())
    }

    @Test
    fun `a draft without a file does not pass the validation`() {
        val contract = build(draft(deliverables = emptyList()))

        assertFalse(ContractValidator().validate(contract).isEmpty())
    }
}
