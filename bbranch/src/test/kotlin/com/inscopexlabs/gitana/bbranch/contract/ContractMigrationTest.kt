package com.inscopexlabs.gitana.bbranch.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A task of the base POC has to keep working, and it has to be flagged.
 */
class ContractMigrationTest {

    @Test
    fun `a task of the base POC becomes one deliverable at the recorded path`() {
        val result = ContractMigration.fromLegacyTask(
            taskId = "task-abc123",
            repository = "acme/widgets",
            branch = "bbranch/task-abc123",
            baseRevision = "abc",
            title = "Describe the project",
            objective = "Write result.md.",
            legacyPath = "outputs/result.md",
        )

        assertEquals(1, result.contract.delivery.requiredArtifacts.size)
        assertEquals("outputs/result.md", result.contract.delivery.requiredArtifacts.first().path)
        assertTrue(result.contract.delivery.requiredArtifacts.first().required)
    }

    @Test
    fun `a task of the base POC is flagged for review`() {
        val result = ContractMigration.fromLegacyTask(
            taskId = "task-abc123",
            repository = "acme/widgets",
            branch = "bbranch/task-abc123",
            baseRevision = "abc",
            title = "Title",
            objective = "Objective",
        )

        assertTrue(result.flagged)
        assertTrue(result.notes.isNotEmpty())
    }

    @Test
    fun `the migrated task passes the validation`() {
        val result = ContractMigration.fromLegacyTask(
            taskId = "task-abc123",
            repository = "acme/widgets",
            branch = "bbranch/task-abc123",
            baseRevision = "abc",
            title = "Title",
            objective = "Objective",
        )

        assertTrue(ContractValidator().validate(result.contract).isEmpty())
    }

    @Test
    fun `a contract of an older version is moved to the current version`() {
        val legacy = ContractFixtures.valid().copy(contract = ContractBlock(version = "1.0"))

        val result = ContractMigration.migrate(legacy)

        assertEquals(CONTRACT_VERSION, result.contract.contract.version)
        assertTrue(result.contract.delivery.transport.allowed.isNotEmpty())
    }

    @Test
    fun `a contract of the current version is left alone`() {
        val contract = ContractFixtures.valid()

        val result = ContractMigration.migrate(contract)

        assertEquals(contract, result.contract)
        assertTrue(!result.flagged)
    }
}
