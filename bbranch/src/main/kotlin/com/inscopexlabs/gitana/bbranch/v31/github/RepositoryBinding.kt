package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.model.RepositoryRef

/**
 * The source of the repository that the v3.1 adapters work in.
 *
 * The six interfaces of the trusted paths carry no repository, because a task is always
 * worked on in one repository. The repository therefore comes from the source, and the
 * source is empty until the setup of the task binds it.
 */
interface RepositorySource {

    /** The repository that is bound, or null when none is. */
    fun current(): RepositoryRef?
}

/**
 * The binding of the repository, held by the graph of the module.
 *
 * The binding is the one piece of state that the adapters share, and it holds no secret:
 * the owner and the name of the repository are not a credential. It starts empty, so an
 * adapter that is used before a task was set up refuses instead of guessing.
 */
class RepositoryBinding : RepositorySource {

    @Volatile
    private var bound: RepositoryRef? = null

    /** Binds the repository that the task is worked on. */
    fun bind(repository: RepositoryRef) {
        bound = repository
    }

    /** Removes the binding. */
    fun clear() {
        bound = null
    }

    override fun current(): RepositoryRef? = bound
}

/**
 * The repository that the adapter needs, or a clear refusal.
 *
 * @throws IllegalStateException when no repository is bound.
 */
fun RepositorySource.require(): RepositoryRef = current()
    ?: throw IllegalStateException(
        "No repository is bound to the POC v3.1 adapters; the setup of the task binds it.",
    )
