package com.inscopexlabs.gitana.bbranch.v31.credential

/**
 * One request to write to the repository.
 *
 * @property repository the repository in the owner/name form.
 * @property ref the reference that the write targets.
 * @property paths the paths that the write changes.
 * @property force whether the write replaces the history of the reference.
 * @property delete whether the write deletes the reference.
 */
data class WriteRequest(
    val repository: String,
    val ref: String,
    val paths: List<String>,
    val force: Boolean = false,
    val delete: Boolean = false,
)

/**
 * The decision of the broker.
 *
 * @property allowed whether the write may go through.
 * @property reason why the write was refused.
 */
data class BrokerDecision(val allowed: Boolean, val reason: String) {
    companion object {
        /** The decision that lets a write through. */
        fun allow(): BrokerDecision = BrokerDecision(allowed = true, reason = "the write is inside the grant")

        /** The decision that refuses a write. */
        fun refuse(reason: String): BrokerDecision = BrokerDecision(allowed = false, reason = reason)
    }
}

/**
 * The authorisation rules of the trusted push broker.
 *
 * The rules are the controls of section 4.3 of the addendum. A GitHub token is scoped to
 * a repository and not to a branch, so the branch scope has to be enforced by the broker
 * and not by the token. Every rule fails closed: a write that cannot be decided is
 * refused.
 *
 * The rules are a pure function of the grant and of the request, so the same decision can
 * be made on the device, in the broker and in the tests of both.
 */
object BrokerPolicy {

    /**
     * Decides whether a write may go through.
     *
     * @param grant the grant that the writer carries.
     * @param request the write that the writer asks for.
     * @param now the moment of the decision, as an RFC 3339 timestamp in UTC.
     */
    fun decide(grant: ResponseGrant, request: WriteRequest, now: String): BrokerDecision {
        if (grant.revoked) {
            return BrokerDecision.refuse("The credential of the response has been revoked.")
        }
        if (!grant.isUsableAt(now)) {
            return BrokerDecision.refuse("The credential of the response has expired.")
        }
        if (request.repository != grant.repository) {
            return BrokerDecision.refuse("The credential does not speak for the repository.")
        }
        if (request.delete) {
            return BrokerDecision.refuse("A response may not delete a reference.")
        }
        if (request.force) {
            return BrokerDecision.refuse("A response may not replace the history of a reference.")
        }
        if (request.ref != grant.branch) {
            return BrokerDecision.refuse(
                "The credential may only update " + grant.branch + " and not " + request.ref + ".",
            )
        }
        for (path in request.paths) {
            if (!isInsideRoots(path, grant.writeRoots)) {
                return BrokerDecision.refuse("The path " + path + " lies outside the roots of the grant.")
            }
        }
        return BrokerDecision.allow()
    }

    /**
     * Reports whether a path lies inside one of the roots.
     *
     * The comparison is by segments, so that a path cannot escape a root by naming it in
     * another shape.
     *
     * @param path the path of the change.
     * @param roots the roots of the grant.
     */
    fun isInsideRoots(path: String, roots: List<String>): Boolean {
        if (path.startsWith("/")) {
            return false
        }
        val segments = path.split("/").filter { segment -> segment.isNotEmpty() }
        if (segments.isEmpty()) {
            return false
        }
        // A path that names a parent or a current directory cannot be checked by segments
        // alone, so it is refused before the comparison.
        if (segments.any { segment -> segment == "." || segment == ".." }) {
            return false
        }
        return roots.any { root ->
            val target = root.split("/").filter { segment -> segment.isNotEmpty() }
            target.isNotEmpty() && segments.size >= target.size &&
                segments.subList(0, target.size) == target
        }
    }
}
