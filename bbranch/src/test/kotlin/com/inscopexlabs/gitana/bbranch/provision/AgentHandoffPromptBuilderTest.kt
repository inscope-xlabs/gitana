package com.inscopexlabs.gitana.bbranch.provision

import com.inscopexlabs.gitana.bbranch.contract.ContractFixtures
import com.inscopexlabs.gitana.bbranch.contract.InputBlock
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Standard 2, Stage 5: the instructions for the agent are covered, because the shape of
 * the envelope is what the intake of the delivery checks later.
 */
class AgentHandoffPromptBuilderTest {

    @Test
    fun `the instructions of an agent that pushes name the branch and the paths`() {
        val contract = ContractFixtures.valid()

        val prompt = AgentHandoffPromptBuilder.buildForGitAgent(contract)

        assertTrue(prompt.contains("bbranch/task-abc123"))
        assertTrue(prompt.contains("acme/widgets"))
        assertTrue(prompt.contains("src/main/kotlin/Hello.kt"))
        assertTrue(prompt.contains("You may not merge"))
        assertTrue(prompt.contains("delete the branch"))
    }

    @Test
    fun `a required file keeps its description and every handoff names the agent instructions`() {
        val valid = ContractFixtures.valid()
        val contract = valid.copy(
            delivery = valid.delivery.copy(
                requiredArtifacts = valid.delivery.requiredArtifacts.map {
                    it.copy(required = true, description = "The greeting program")
                },
            ),
        )
        val path = ".bbranch/tasks/task-abc123/AGENTS.md"

        val git = AgentHandoffPromptBuilder.buildForGitAgent(contract)

        assertTrue(git.contains("(required) — The greeting program"))
        assertTrue(git.contains(path))
        assertTrue(AgentHandoffPromptBuilder.buildForTextAgent(contract).contains(path))
        assertTrue(AgentHandoffPromptBuilder.buildForPatchAgent(contract).contains(path))
    }

    @Test
    fun `the instructions of a text agent carry the envelope with the paths of the task`() {
        val contract = ContractFixtures.withThreeDeliverables()

        val prompt = AgentHandoffPromptBuilder.buildForTextAgent(contract)

        assertTrue(prompt.contains(AgentHandoffPromptBuilder.ENVELOPE_BEGIN))
        assertTrue(prompt.contains(AgentHandoffPromptBuilder.ENVELOPE_END))
        assertTrue(prompt.contains("--- FILE src/main/kotlin/Hello.kt ---"))
        assertTrue(prompt.contains("--- FILE docs/notes.md ---"))
        assertTrue(prompt.contains("--- FILE config/hello.yaml ---"))
        assertTrue(prompt.contains("contract_digest: " + contract.digest()))
        assertTrue(prompt.contains("Reply with the envelope below and with nothing else"))
    }

    @Test
    fun `the envelope of the instructions names the task and the manifest`() {
        val contract = ContractFixtures.valid()

        val skeleton = AgentHandoffPromptBuilder.envelopeSkeleton(contract)

        assertTrue(skeleton.contains("contract: build-task"))
        assertTrue(skeleton.contains("contract_version: 1.1"))
        assertTrue(skeleton.contains("task_id: task-abc123"))
        assertTrue(skeleton.contains("execution_id: exec-def456"))
        assertTrue(skeleton.contains("\"manifest\"") || skeleton.contains("manifest:"))
        assertTrue(skeleton.contains("\"path\":\"src/main/kotlin/Hello.kt\""))
    }

    @Test
    fun `the instructions of a text agent say that the hashes are optional`() {
        val contract = ContractFixtures.valid()

        val prompt = AgentHandoffPromptBuilder.buildForTextAgent(contract)

        assertTrue(prompt.contains("optional"))
        assertTrue(prompt.contains("sha256"))
    }

    @Test
    fun `the instructions never carry a token`() {
        val contract = ContractFixtures.valid()

        val prompt = AgentHandoffPromptBuilder.build(contract, false)

        assertTrue(!prompt.contains("ghp_"))
        assertTrue(!prompt.contains("token"))
    }

    @Test
    fun `patch prompt binds task execution branch baseline digest deliverables and diff rules`() {
        val contract = ContractFixtures.valid().let {
            it.copy(
                delivery = it.delivery.copy(
                    transport = com.inscopexlabs.gitana.bbranch.contract.TransportBlock(
                        allowed = listOf(com.inscopexlabs.gitana.bbranch.contract.Transport.UNIFIED_DIFF_V1),
                        preferred = com.inscopexlabs.gitana.bbranch.contract.Transport.UNIFIED_DIFF_V1,
                        fallbackOrder = listOf(com.inscopexlabs.gitana.bbranch.contract.Transport.UNIFIED_DIFF_V1),
                    ),
                ),
            )
        }
        val pinnedSha = "deadbeef1234567890abcdef1234567890abcdef"

        val prompt = AgentHandoffPromptBuilder.buildForContract(contract, pinnedSha)

        assertTrue(prompt.contains(contract.task.taskId))
        assertTrue(prompt.contains(contract.task.executionId))
        assertTrue(prompt.contains(contract.repository.branch))
        assertTrue(prompt.contains(pinnedSha))
        assertTrue(prompt.contains(contract.digest()))
        assertTrue(prompt.contains("src/main/kotlin/Hello.kt"))
        assertTrue(prompt.contains("unified_diff_v1"))
        assertTrue(prompt.contains("/dev/null"))
        assertTrue(prompt.contains("Tests actually performed") || prompt.contains("tests actually performed"))
        assertTrue(!prompt.contains("ghp_"))
    }

    @Test
    fun `a patch handoff tells the patch base apart from the source commit`() {
        val contract = ContractFixtures.valid()
        val head = "b".repeat(40)

        val prompt = AgentHandoffPromptBuilder.buildForPatchAgent(contract, head)

        assertTrue(prompt.contains("Patch base commit SHA (head of the task branch): " + head))
        assertTrue(prompt.contains("`base_sha` in contract.json): " + contract.repository.baseRevision))
    }

    @Test
    fun `updated handoff explicitly marks the previous handoff and digest as VOID across all agent modes`() {
        val contract = ContractFixtures.valid()
        val oldDigest = "f".repeat(64)

        val gitPrompt = AgentHandoffPromptBuilder.buildForGitAgent(
            contract = contract,
            contractRevision = 2,
            supersededDigest = oldDigest,
        )
        val textPrompt = AgentHandoffPromptBuilder.buildForTextAgent(
            contract = contract,
            contractRevision = 2,
            supersededDigest = oldDigest,
        )
        val patchPrompt = AgentHandoffPromptBuilder.buildForPatchAgent(
            contract = contract,
            baseCommitSha = "b".repeat(40),
            contractRevision = 2,
            supersededDigest = oldDigest,
        )

        listOf(gitPrompt, textPrompt, patchPrompt).forEach { prompt ->
            assertTrue(prompt.contains("Supersedes previous handoff (Revision 2)"))
            assertTrue(prompt.contains(oldDigest))
            assertTrue(prompt.contains("VOID"))
        }

        val initialPrompt = AgentHandoffPromptBuilder.buildForTextAgent(contract)
        assertTrue(!initialPrompt.contains("VOID"))
    }

    @Test
    fun `every handoff says where an input is and carries its content`() {
        val contract = ContractFixtures.valid().copy(
            inputs = listOf(InputBlock(id = "input-1", path = "notes.txt", mediaType = "text/plain")),
        )
        val path = ".bbranch/tasks/task-abc123/inputs/notes.txt"
        val files = mapOf(path to "use the blue theme")

        listOf(
            AgentHandoffPromptBuilder.buildForGitAgent(contract, inputFiles = files),
            AgentHandoffPromptBuilder.buildForTextAgent(contract, inputFiles = files),
            AgentHandoffPromptBuilder.buildForPatchAgent(contract, inputFiles = files),
            AgentHandoffPromptBuilder.buildForContract(contract, inputFiles = files),
        ).forEach { prompt ->
            assertTrue(prompt.contains(path))
            assertTrue(prompt.contains("use the blue theme"))
        }
    }

    @Test
    fun `an empty or oversized input is named as such`() {
        val contract = ContractFixtures.valid().copy(
            inputs = listOf(
                InputBlock(id = "input-1", path = "empty.txt", mediaType = "text/plain"),
                InputBlock(id = "input-2", path = "big.txt", mediaType = "text/plain"),
            ),
        )
        val directory = ".bbranch/tasks/task-abc123/inputs/"
        val big = "x".repeat(HandoffInputs.MAX_INLINE_CHARS + 1)

        val prompt = AgentHandoffPromptBuilder.buildForTextAgent(
            contract,
            inputFiles = mapOf(directory + "empty.txt" to "", directory + "big.txt" to big),
        )

        assertTrue(prompt.contains("This input is empty"))
        assertTrue(prompt.contains("Too long to copy here"))
        assertTrue(!prompt.contains(big))
    }
}
