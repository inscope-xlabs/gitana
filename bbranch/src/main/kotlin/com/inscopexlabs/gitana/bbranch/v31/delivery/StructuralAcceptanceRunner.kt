package com.inscopexlabs.gitana.bbranch.v31.delivery

import com.inscopexlabs.gitana.bbranch.v31.V31
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * The acceptance runner that checks what Gitana can check on the device.
 *
 * Decision V31-OI-09 puts the build and the tests in the CI of the repository, and keeps the
 * application of the patch and the inspection of the result in Gitana. This runner is the
 * inspection of the result. It checks that the delivery tree carries nothing of the
 * `.build-branch/` namespace and no path that could escape the tree or reach into `.git/`.
 *
 * It does not build, it does not run a test, and it does not verify a checkable invariant: it
 * reports no verified invariant, so a contract that declares one is refused by gate P5 until
 * a runner that can verify it exists. The summary says so in the delivery record, so that the
 * record never claims more than was checked. The pull request that follows is checked by the
 * CI of the repository before anyone merges it.
 *
 * @param clock the clock of the report.
 */
class StructuralAcceptanceRunner(
    private val clock: () -> Instant = { Instant.now() },
) : AcceptanceCheckRunner {

    override fun evaluate(deliveryTree: Map<String, ByteArray>, deliveryCommitSha: String): AcceptanceCheckReport {
        val problems = deliveryTree.keys.sorted().mapNotNull { path -> problemWith(path) }
        val summary = if (problems.isEmpty()) {
            "Structural checks passed on " + deliveryTree.size + " files. Build and tests run in the CI of the " +
                "repository on the pull request (V31-OI-09); no invariant was verified here."
        } else {
            "Structural checks failed: " + problems.take(MAX_REPORTED).joinToString("; ") +
                if (problems.size > MAX_REPORTED) "; and " + (problems.size - MAX_REPORTED) + " more." else "."
        }
        return AcceptanceCheckReport(
            targetTreeDigest = AcceptanceCheckReport.treeDigestOf(deliveryTree),
            passed = problems.isEmpty(),
            verifiedInvariantIds = emptyList(),
            summary = summary,
            checkedAt = clock().truncatedTo(ChronoUnit.SECONDS).toString(),
            toolVersion = TOOL_VERSION,
        )
    }

    private fun problemWith(path: String): String? {
        val segments = path.split('/')
        return when {
            path.isEmpty() -> "an empty path"
            path.startsWith("/") || path.contains('\\') || path.contains('\u0000') -> "the path $path is not relative"
            segments.any { it.isEmpty() || it == "." || it == ".." } -> "the path $path has an empty or dotted segment"
            segments.any { it.equals(".git", ignoreCase = true) } -> "the path $path reaches into .git"
            path.startsWith(V31.NAMESPACE) -> "the path $path is in the .build-branch namespace"
            else -> null
        }
    }

    private companion object {

        const val TOOL_VERSION: String = "gitana-structural-1"

        const val MAX_REPORTED: Int = 5
    }
}
