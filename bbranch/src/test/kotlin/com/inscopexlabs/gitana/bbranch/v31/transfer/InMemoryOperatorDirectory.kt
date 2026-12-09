package com.inscopexlabs.gitana.bbranch.v31.transfer

/**
 * The directory of the operators, held in memory.
 *
 * The double lives in the test source set, so that it can never be reached from the
 * production code of the app.
 *
 * @param entries the roles of every operator, by subject.
 */
class InMemoryOperatorDirectory(
    entries: Map<String, Set<OperatorRole>>,
) : OperatorDirectory {

    private val roles: Map<String, Set<OperatorRole>> = entries.mapValues { entry -> entry.value.toSet() }

    override suspend fun rolesOf(subject: String): Set<OperatorRole> = roles[subject] ?: emptySet()

    override suspend fun maySignOff(subject: String): Boolean = OperatorRole.SIGNER in rolesOf(subject)

    override suspend fun mayResolve(subject: String): Boolean = OperatorRole.RESOLVER in rolesOf(subject)
}
