package com.inscopexlabs.gitana.bbranch.delivery.patch

/**
 * Stable machine-readable rejection codes for the `unified_diff_v1` patch pipeline.
 */
enum class PatchRejectionCode {
    /** No patch text or bytes were provided. */
    PATCH_EMPTY,

    /** The received patch payload exceeds `delivery.limits.max_patch_bytes`. */
    PATCH_TOO_LARGE,

    /** The patch modifies more distinct files than `delivery.limits.max_patch_files`. */
    PATCH_TOO_MANY_FILES,

    /** The active task contract does not allow `unified_diff_v1`. */
    PATCH_TRANSPORT_NOT_ALLOWED,

    /** No eligible provisioned task/execution is active for patch submission. */
    PATCH_TASK_NOT_ELIGIBLE,

    /** Task, execution, repository, branch, or contract digest does not match. */
    PATCH_CONTRACT_MISMATCH,

    /** The task branch head moved away from the pinned baseline commit. */
    PATCH_BASELINE_STALE,

    /** Input uses an unsupported format such as a `git format-patch` email series or rename header. */
    PATCH_FORMAT_UNSUPPORTED,

    /** Unified diff syntax, headers, or hunk counts are malformed. */
    PATCH_MALFORMED,

    /** A patch file section or hunk ended unexpectedly before its declared line counts. */
    PATCH_TRUNCATED,

    /** Binary patches or binary files are rejected in POC v2. */
    PATCH_BINARY_UNSUPPORTED,

    /** File mode changes, executable bits, symlinks, or submodules are rejected. */
    PATCH_MODE_UNSUPPORTED,

    /** Two file sections in the patch target the same or case-colliding path. */
    PATCH_DUPLICATE_OR_CONFLICTING_FILE,

    /** A file path fails `PathPolicy` canonicalization or safety checks. */
    PATCH_PATH_UNSAFE,

    /** A file path matches `policy.denied_paths` or protected locations. */
    PATCH_PATH_DENIED,

    /** A file path lies outside `policy.approved_write_paths`. */
    PATCH_PATH_OUTSIDE_APPROVED,

    /** The patch attempts a deletion when policy or required deliverables forbid it. */
    PATCH_DELETION_NOT_PERMITTED,

    /** The base file expected for a modification or deletion does not exist at the baseline. */
    PATCH_BASE_FILE_MISSING,

    /** An addition targets a path that already exists at the baseline. */
    PATCH_TARGET_ALREADY_EXISTS,

    /** A hunk did not match the exact context lines at the expected offset (zero fuzz). */
    PATCH_HUNK_CONFLICT,

    /** Patch bytes or resulting file bytes are not valid UTF-8. */
    PATCH_INVALID_UTF8,

    /** A resulting file exceeds its declared deliverable `max_bytes`. */
    PATCH_FILE_TOO_LARGE,

    /** Total resulting output bytes exceed `delivery.limits.max_total_bytes`. */
    PATCH_TOTAL_TOO_LARGE,

    /** A resulting file failed one of its pinned contract validators. */
    PATCH_VALIDATION_FAILED,

    /** A required contract deliverable is absent from the staged resulting tree. */
    PATCH_MISSING_REQUIRED_ARTIFACT,

    /** The branch head moved between admission and atomic application; no force update occurred. */
    PATCH_BRANCH_HEAD_RACE,

    /** Post-write branch/commit/tree verification failed. */
    PATCH_COMMIT_VERIFICATION_FAILED,

    /** The provider returned an ambiguous result; reconciliation is required before retry. */
    PATCH_AMBIGUOUS_PROVIDER_RESPONSE,
}

/**
 * One stable rejection produced during patch admission or application.
 *
 * @property code machine-readable rejection code.
 * @property component pipeline stage that rejected the patch.
 * @property operation operation that failed.
 * @property retryable true when retrying the exact submission may succeed after reconciliation.
 * @property correlationId identifier linking the rejection to audit events.
 * @property message operator-safe explanation without secrets.
 * @property path optional repository-relative path associated with the failure.
 * @property hunkIndex optional 1-based hunk index inside [path] where the failure occurred.
 * @property line optional 1-based line number in the patch or file.
 */
data class PatchRejection(
    val code: PatchRejectionCode,
    val component: String,
    val operation: String,
    val retryable: Boolean,
    val correlationId: String,
    val message: String,
    val path: String? = null,
    val hunkIndex: Int? = null,
    val line: Int? = null,
)
