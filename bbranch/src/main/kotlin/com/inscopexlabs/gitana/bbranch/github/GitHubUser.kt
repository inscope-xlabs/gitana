package com.inscopexlabs.gitana.bbranch.github

/**
 * The user that a credential speaks for, as the provider reports it.
 *
 * The identity of an operator is a fact of the provider and never a name that the caller
 * supplied. The login may be changed by the operator, the identifier may not, so the
 * identifier is what the trusted records bind a decision to.
 *
 * @property login the login of the operator at the provider.
 * @property id the stable identifier of the operator at the provider.
 */
data class GitHubUser(
    val login: String,
    val id: String,
)
