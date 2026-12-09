package com.inscopexlabs.gitana.bbranch.v31.transfer

/**
 * The verifier of the identity of an operator, resolved from a table.
 *
 * The identity is resolved from a table instead of from the network, so that the sign-off
 * can be exercised without a provider. The double lives in the test source set, so that
 * it can never be reached from the production code of the app.
 *
 * @param identities the identity of every token that the device knows.
 */
class InMemoryOperatorIdentityVerifier(
    private val identities: Map<String, OperatorIdentity>,
) : OperatorIdentityVerifier {

    override suspend fun verify(token: String): Result<OperatorIdentity> {
        if (token.isBlank()) {
            return Result.failure(IllegalArgumentException("The request carries no credential."))
        }
        val identity = identities[token]
            ?: return Result.failure(IllegalArgumentException("The credential does not resolve to an identity."))
        return Result.success(identity)
    }
}
