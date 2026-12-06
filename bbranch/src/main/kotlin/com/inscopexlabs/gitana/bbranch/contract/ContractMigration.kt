package com.inscopexlabs.gitana.bbranch.contract

/**
 * The result of a migration.
 *
 * @property contract the contract after the migration.
 * @property flagged true when the task came from the base POC and should be reviewed.
 * @property notes what the migration did, in plain language.
 */
data class MigrationResult(
    val contract: BuildTaskContract,
    val flagged: Boolean,
    val notes: List<String>,
)

/**
 * The migration of the contracts of the base POC into the version 1.1.
 *
 * A task of the base POC delivered exactly one file, at the path that the task recorded.
 * Such a task is mapped to a contract with one deliverable at that very path, and it is
 * flagged, so that the operator can widen it. No new task ever falls back to a result file
 * (addendum, stage 1).
 *
 * Standard 1, Stage 3: a task of the base POC is mapped to an explicit one entry
 * deliverable list and is flagged, so that no task falls back to a result file behind the
 * back of the operator.
 */
object ContractMigration {

    /** The path that the base POC used, when it did not record one. */
    const val LEGACY_OUTPUT_PATH: String = "outputs/result.md"

    /**
     * Builds the contract of a task of the base POC.
     *
     * @param taskId the identity of the task.
     * @param repository the repository in the owner/name form.
     * @param branch the branch of the task.
     * @param baseRevision the commit the branch was cut from.
     * @param title the title of the task.
     * @param objective the objective of the task.
     * @param legacyPath the path that the task recorded.
     */
    fun fromLegacyTask(
        taskId: String,
        repository: String,
        branch: String,
        baseRevision: String,
        title: String,
        objective: String,
        legacyPath: String = LEGACY_OUTPUT_PATH,
    ): MigrationResult {
        val path = legacyPath.ifBlank { LEGACY_OUTPUT_PATH }
        val suggestion = MediaTypeInference.suggest(path)
        val contract = BuildTaskContract(
            task = TaskBlock(
                taskId = taskId,
                executionId = "exec-" + taskId,
                attempt = 1,
                title = title,
                objective = objective,
                successCriteria = listOf("The file " + path + " is delivered and stored on the device."),
            ),
            repository = RepositoryBlock(
                provider = "github",
                repository = repository,
                branch = branch,
                baseRevision = baseRevision,
                templateRevision = TEMPLATE_REVISION,
            ),
            policy = PolicyBlock(
                approvedWritePaths = listOf(directoryOf(path) + "/"),
                deniedPaths = PolicyBlock.DEFAULT_DENIED_PATHS,
            ),
            delivery = DeliveryBlock(
                transport = TransportBlock(
                    allowed = listOf(Transport.GIT_PUSH, Transport.STRUCTURED_TEXT_V1),
                    preferred = Transport.GIT_PUSH,
                ),
                requiredArtifacts = listOf(
                    Deliverable(
                        path = path,
                        mediaType = suggestion.mediaType,
                        required = true,
                        encoding = suggestion.encoding,
                        validation = listOfNotNull(suggestion.validator),
                        maxBytes = suggestion.defaultMaxBytes,
                        description = "The deliverable of the task of the base POC.",
                    ),
                ),
            ),
        )
        return MigrationResult(
            contract = contract,
            flagged = true,
            notes = listOf(
                "The task came from the base POC and delivered exactly one file.",
                "It was mapped to one deliverable at " + path + ".",
                "Review the deliverables and widen the task when it needs more than one file.",
            ),
        )
    }

    /**
     * Moves a contract of the version 1.0 to the version 1.1.
     *
     * A contract of the version 1.0 has no transport and no limit for the total size.
     */
    fun migrate(contract: BuildTaskContract): MigrationResult {
        if (contract.contract.version == CONTRACT_VERSION) {
            return MigrationResult(contract, flagged = false, notes = emptyList())
        }
        val migrated = contract.copy(
            contract = contract.contract.copy(version = CONTRACT_VERSION),
            delivery = contract.delivery.copy(
                transport = if (contract.delivery.transport.allowed.isEmpty()) {
                    TransportBlock(
                        allowed = listOf(Transport.GIT_PUSH, Transport.STRUCTURED_TEXT_V1),
                        preferred = Transport.GIT_PUSH,
                    )
                } else {
                    contract.delivery.transport
                },
            ),
        )
        return MigrationResult(
            contract = migrated,
            flagged = false,
            notes = listOf("The contract was moved to the version " + CONTRACT_VERSION + "."),
        )
    }

    /** The directory that holds the file at [path]. */
    fun directoryOf(path: String): String =
        if (path.contains('/')) path.substringBeforeLast('/') else ""

    /** The revision of the task file layout that this version of the app writes. */
    const val TEMPLATE_REVISION: String = "bbranch-task-layout/1.1"
}
