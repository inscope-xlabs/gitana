package com.inscopexlabs.gitana.bbranch.delivery.patch

/**
 * Review summary for one file in an admitted patch set.
 *
 * @property path canonical repository-relative path.
 * @property changeKind addition, modification, or deletion.
 * @property oldBytes original file byte size at baseline, or null for additions.
 * @property newBytes resulting file byte size, or null for deletions.
 * @property hunkCount number of hunks applied.
 * @property additions count of added lines (`+`).
 * @property deletions count of removed lines (`-`).
 * @property validationState validator outcome (`passed` or `failed`).
 * @property validationMessage plain-language validator message.
 * @property diffText unified diff text for operator inspection.
 */
data class PatchFilePreview(
    val path: String,
    val changeKind: PatchChangeKind,
    val oldBytes: Int?,
    val newBytes: Int?,
    val hunkCount: Int,
    val additions: Int,
    val deletions: Int,
    val validationState: String,
    val validationMessage: String,
    val diffText: String,
)

/**
 * Operator review preview built during non-mutating Phase A admission.
 */
data class PatchPreview(
    val patchSetId: String,
    val files: List<PatchFilePreview>,
    val totalAddedFiles: Int,
    val totalModifiedFiles: Int,
    val totalDeletedFiles: Int,
    val totalResultBytes: Long,
    val stagedTreeDigest: String,
    val policySummary: String,
)
