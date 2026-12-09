package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorIdentity
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorIdentityVerifier
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlin.coroutines.cancellation.CancellationException

/**
 * The verifier of the identity of an operator, as the provider proves it.
 *
 * The verifier asks the provider who the credential speaks for and reads the login and
 * the identifier of that user. The identity is therefore a fact of the provider and never
 * a name that the caller supplied: the subject of the identity is built with
 * [OperatorIdentity.ofGithub] out of the answer of the provider.
 *
 * A credential that the provider refuses, a credential that names nobody and an assurance
 * that is not verified are all a failure. The verifier never answers with an identity it
 * did not read from the provider.
 *
 * The verification is a suspending boundary: the provider is reached over the network, so
 * it happens on the dispatcher of the provider client and never on the thread of the
 * caller.
 *
 * @property gitHub the provider port.
 * @property clock the moment the provider answered, for the record of the identity.
 */
class GitHubOperatorIdentityVerifier(
    private val gitHub: BBranchGitHubPort,
    private val clock: () -> String = { DateTimeFormatter.ISO_INSTANT.format(Instant.now()) },
) : OperatorIdentityVerifier {

    override suspend fun verify(token: String): Result<OperatorIdentity> {
        if (token.isBlank()) {
            return Result.failure(IllegalArgumentException("The request carries no credential."))
        }
        val user = try {
            gitHub.readUser(token)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            return Result.failure(
                IllegalArgumentException(
                    "The credential does not resolve to an identity: " +
                        (failure.message ?: failure::class.java.simpleName),
                ),
            )
        }
        if (user.login.isBlank() || user.id.isBlank()) {
            return Result.failure(
                IllegalArgumentException("The provider did not name the operator that the credential speaks for."),
            )
        }
        val identity = OperatorIdentity.ofGithub(user.login, user.id, clock())
        if (!identity.verified) {
            return Result.failure(IllegalArgumentException("The identity of the operator is not verified."))
        }
        return Result.success(identity)
    }
}
