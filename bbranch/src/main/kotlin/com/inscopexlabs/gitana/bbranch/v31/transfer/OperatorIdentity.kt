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
 * The directory is read from the private storage of the app, so it is read again for
 * every decision and a directory that is written while the app runs takes effect at once.
 * The reading is a suspending boundary, because the directory is read from the disk.
 */
interface OperatorDirectory {

    /** The roles that the subject holds. */
    suspend fun rolesOf(subject: String): Set<OperatorRole>

    /** Whether the subject may sign a response off. */
    suspend fun maySignOff(subject: String): Boolean

    /** Whether the subject may resolve a conflict. */
    suspend fun mayResolve(subject: String): Boolean
}

/**
 * The part of a directory that can be written.
 *
 * Reading the directory decides what an operator may do. Writing it decides who the
 * operators are, so the write path is a separate interface that only the workflow's grant
 * action reaches, and that action checks who asks.
 */
interface OperatorAdministration {

    /** Whether the directory holds no operator at all. */
    suspend fun isEmpty(): Boolean

    /** Grants a role to the subject. */
    suspend fun grant(subject: String, role: OperatorRole)
}

/**
 * The verifier of the identity of an operator.
 *
 * The verifier is the boundary between the credential of the operator and the trusted
 * system. It returns the identity that the provider proved, and never a name that the
 * caller supplied.
 *
 * The verification is a suspending boundary: the provider is reached over the network, so
 * the verification happens on the dispatcher of the provider adapter and never on the
 * thread of the caller.
 */
interface OperatorIdentityVerifier {

    /**
     * Verifies the identity that a credential speaks for.
     *
     * @param token the credential of the operator.
     * @return the identity, or the reason why it could not be verified.
     */
    suspend fun verify(token: String): Result<OperatorIdentity>
}
