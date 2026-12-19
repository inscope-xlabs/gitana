package com.inscopexlabs.gitana.gitclient

/** Failures from a [GitClientPort] backend. */
class GitClientException(
    val code: String,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
