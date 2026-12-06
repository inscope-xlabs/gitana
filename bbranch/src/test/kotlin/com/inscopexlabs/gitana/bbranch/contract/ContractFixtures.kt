package com.inscopexlabs.gitana.bbranch.contract

/**
 * The contracts that the tests of the contract package use.
 */
object ContractFixtures {

    /** A contract that holds every field and that passes the validation. */
    fun valid(): BuildTaskContract = BuildTaskContract(
        task = TaskBlock(
            taskId = "task-abc123",
            executionId = "exec-def456",
            attempt = 1,
            title = "Add a greeting",
            objective = "Write a Kotlin file that prints a greeting.",
            successCriteria = listOf("The file src/main/kotlin/Hello.kt exists."),
        ),
        repository = RepositoryBlock(
            provider = "github",
            repository = "acme/widgets",
            branch = "bbranch/task-abc123",
            baseRevision = "1111111111111111111111111111111111111111",
            templateRevision = ContractMigration.TEMPLATE_REVISION,
        ),
        policy = PolicyBlock(
            approvedWritePaths = listOf("src/"),
            deniedPaths = PolicyBlock.DEFAULT_DENIED_PATHS,
        ),
        delivery = DeliveryBlock(
            transport = TransportBlock(
                allowed = listOf(Transport.GIT_PUSH, Transport.STRUCTURED_TEXT_V1),
                preferred = Transport.GIT_PUSH,
            ),
            requiredArtifacts = listOf(
                Deliverable(
                    path = "src/main/kotlin/Hello.kt",
                    mediaType = "text/x-kotlin",
                    required = true,
                    encoding = "utf-8",
                    validation = listOf("brackets-balanced"),
                    maxBytes = 65536L,
                    description = "Minimal Hello World",
                ),
            ),
        ),
    )

    /** A contract that holds three deliverables. */
    fun withThreeDeliverables(): BuildTaskContract = valid().copy(
        delivery = valid().delivery.copy(
            requiredArtifacts = listOf(
                Deliverable("src/main/kotlin/Hello.kt", "text/x-kotlin", true, "utf-8", listOf("brackets-balanced"), 65536L, ""),
                Deliverable("docs/notes.md", "text/markdown", true, "utf-8", listOf("markdown-basic"), 131072L, ""),
                Deliverable("config/hello.yaml", "application/yaml", true, "utf-8", listOf("yaml-parse"), 65536L, ""),
            ),
        ),
        policy = valid().policy.copy(approvedWritePaths = listOf("src/", "docs/", "config/")),
    )
}
