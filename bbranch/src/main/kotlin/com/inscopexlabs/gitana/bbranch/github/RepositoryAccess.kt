package com.inscopexlabs.gitana.bbranch.github

import com.inscopexlabs.gitana.bbranch.model.RepositoryRef

/**
 * What the token of the operator may do in a repository.
 *
 * @property repository the repository that was checked.
 * @property exists true when the repository exists.
 * @property isPrivate true when the repository is private.
 * @property canRead true when the token may read the repository.
 * @property canWrite true when the token may write the contents of the repository.
 * @property defaultBranch the name of the default branch.
 * @property headSha the commit the default branch points at.
 * @property message what the check found, in plain language.
 * @property missingPermission the permission that has to be added, when one is missing.
 */
data class RepositoryAccess(
    val repository: RepositoryRef,
    val exists: Boolean,
    val isPrivate: Boolean,
    val canRead: Boolean,
    val canWrite: Boolean,
    val defaultBranch: String,
    val headSha: String,
    val message: String,
    val missingPermission: String? = null,
) {
    /** True when the task may be provisioned in this repository. */
    val ready: Boolean get() = exists && canRead && canWrite
}
