package com.inscopexlabs.gitana.bbranch.v31.transfer

/**
 * The authenticated identity of an operator.
 *
 * The sign-off of section 6.1 of the addendum is only proof when the operator behind it
 * was authenticated, so the identity is a fact of its own and never a name that the
 * response or the agent supplied. The subject is the stable identifier of the operator
 * at the provider, in the form `provider:id:login`.
 *
 * @property subject the stable identifier of the operator.
 * @property provider the provider that authenticated the operator.
 * @property authenticatedAt when the provider authenticated the operator.
 * @property assurance the strength of the authentication.
 */
data class OperatorIdentity(
    val subject: String,
    val provider: String,
    val authenticatedAt: String,
    val assurance: String = ASSURANCE_VERIFIED,
) {

    /** Whether the identity may be used to authorise a decision. */
    val verified: Boolean
        get() = assurance == ASSURANCE_VERIFIED && subject.isNotBlank() && provider.isNotBlank()

    companion object {

        /** The assurance that the POC accepts. */
        const val ASSURANCE_VERIFIED: String = "verified"

        /** The provider of the POC. */
        const val GITHUB: String = "github"

        /**
         * Builds the identity of a GitHub operator.
         *
         * @param login the login of the operator.
         * @param id the identifier of the operator at the provider.
         * @param authenticatedAt when the provider authenticated the operator.
         */
        fun ofGithub(login: String, id: String, authenticatedAt: String): OperatorIdentity =
            OperatorIdentity(
                subject = GITHUB + ":" + id + ":" + login,
                provider = GITHUB,
                authenticatedAt = authenticatedAt,
            )
    }
}

/**
 * The roles that an operator may hold for a repository.
 */
enum class OperatorRole {

    /** The operator may sign a response off. */
    SIGNER,

    /** The operator may resolve a conflict of a transfer. */
    RESOLVER,
}

/**
 * The directory of the operators that may act for a repository.
 *
 * The directory is the authorisation half of the sign-off: the authentication proves who
 * the operator is, and the directory proves what that operator may decide. An operator
 * that is not in the directory may sign nothing.
 *
 * @param entries the roles of every operator, by subject.
 */
class OperatorDirectory(entries: Map<String, Set<OperatorRole>>) {

    private val roles: Map<String, Set<OperatorRole>> = entries.mapValues { entry -> entry.value.toSet() }

    /** The roles that the subject holds. */
    fun rolesOf(subject: String): Set<OperatorRole> = roles[subject] ?: emptySet()

    /** Whether the subject may sign a response off. */
    fun maySignOff(subject: String): Boolean = OperatorRole.SIGNER in rolesOf(subject)

    /** Whether the subject may resolve a conflict. */
    fun mayResolve(subject: String): Boolean = OperatorRole.RESOLVER in rolesOf(subject)
}

/**
 * The verifier of the identity of an operator.
 *
 * The verifier is the boundary between the credential of the operator and the trusted
 * system. It returns the identity that the provider proved, and never a name that the
 * caller supplied.
 */
interface OperatorIdentityVerifier {

    /**
     * Verifies the identity that a credential speaks for.
     *
     * @param token the credential of the operator.
     * @return the identity, or the reason why it could not be verified.
     */
    fun verify(token: String): Result<OperatorIdentity>
}

/**
 * The verifier that the POC uses on the device.
 *
 * The identity is resolved from a table instead of from the network, so that the sign-off
 * can be exercised without a provider. The production verifier asks the provider for the
 * identity that the token belongs to.
 *
 * @param identities the identity of every token that the device knows.
 */
class InMemoryOperatorIdentityVerifier(
    private val identities: Map<String, OperatorIdentity>,
) : OperatorIdentityVerifier {

    override fun verify(token: String): Result<OperatorIdentity> {
        if (token.isBlank()) {
            return Result.failure(IllegalArgumentException("The request carries no credential."))
        }
        val identity = identities[token]
            ?: return Result.failure(IllegalArgumentException("The credential does not resolve to an identity."))
        return Result.success(identity)
    }
}
