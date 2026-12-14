package com.inscopexlabs.gitana.bbranch.delivery.patch

import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.delivery.Attestation
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.TreeEntry
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.OperationIntent
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationType
import java.util.UUID

/**
 * Outcome of Phase B atomic patch application.
 */
sealed class PatchApplicationOutcome {
    data class Applied(
        val commitSha: String,
        val attestation: Attestation,
        val metadata: PatchMetadata,
        val auditEvents: List<PatchAuditEvent>,
        val noop: Boolean = false,
        val reconciled: Boolean = false,
    ) : PatchApplicationOutcome()

    data class Failed(
        val rejection: PatchRejection,
        val auditEvents: List<PatchAuditEvent>,
    ) : PatchApplicationOutcome()
}

/**
 * Phase B of the `unified_diff_v1` patch pipeline (POC v2 addendum section 6.2).
 *
 * Atomically publishes an admitted and operator-authorized patch set onto the task branch via
 * GitHub's Git Data API:
 * - Creates blobs for additions/modifications and null-sha tree entries for deletions
 * - Creates one tree and one commit whose sole parent is `expectedBaseRevision`
 * - Rechecks the branch head and updates the ref non-force
 * - Verifies branch head, commit parent/tree, and every modified/added/deleted path post-write
 * - Supports idempotency & ambiguous-provider-response reconciliation via [OperationJournal]
 */
class PatchApplicationService(
    private val gitHub: BBranchGitHubPort,
    private val journal: OperationJournal,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val correlationIdFactory: () -> String = { "cid-" + UUID.randomUUID().toString().take(8) },
) {

    /**
     * Atomically applies [admitted] onto the task branch under [authorization].
     */
    suspend fun apply(
        admitted: AdmittedPatchSet,
        contract: BuildTaskContract,
        authorization: OperatorAuthorization,
        commitSummary: String = "Build Branch patch for ${contract.task.taskId} (${admitted.stagedFiles.size} file(s))",
        agentId: String = "unknown",
    ): PatchApplicationOutcome {
        val cid = correlationIdFactory()
        val events = admitted.auditEvents.toMutableList()
        fun audit(type: PatchAuditEventType, message: String) {
            events += PatchAuditEvent(
                timestampMillis = clock(),
                type = type,
                message = message,
                correlationId = cid,
            )
        }

        fun fail(
            code: PatchRejectionCode,
            operation: String,
            message: String,
            retryable: Boolean = false,
            path: String? = null,
        ): PatchApplicationOutcome.Failed {
            audit(PatchAuditEventType.FAILURE_OR_RECONCILIATION, message)
            return PatchApplicationOutcome.Failed(
                rejection = PatchRejection(
                    code = code,
                    component = "application",
                    operation = operation,
                    retryable = retryable,
                    correlationId = cid,
                    message = message,
                    path = path,
                ),
                auditEvents = events.toList(),
            )
        }

        val metadata = admitted.metadata
        val contractDigest = contract.digest()
        // 1. Reconfirm task identity, contract digest, and authorization binding.
        if (metadata.taskId != contract.task.taskId ||
            metadata.executionId != contract.task.executionId ||
            metadata.contractDigest != contractDigest ||
            metadata.validationOutcome != "passed" ||
            authorization.patchSetId != metadata.patchSetId ||
            authorization.payloadSha256 != metadata.payloadSha256 ||
            authorization.stagedTreeDigest != admitted.preview.stagedTreeDigest
        ) {
            return fail(
                code = PatchRejectionCode.PATCH_CONTRACT_MISMATCH,
                operation = "verify_authorization",
                message = "Operator authorization does not match the admitted patch digest or active contract.",
            )
        }

        val repoParts = contract.repository.repository.split("/")
        if (repoParts.size != 2 || repoParts[0].isBlank() || repoParts[1].isBlank()) {
            return fail(
                code = PatchRejectionCode.PATCH_CONTRACT_MISMATCH,
                operation = "parse_repository",
                message = "Invalid repository reference `${contract.repository.repository}`.",
            )
        }
        val repo = RepositoryRef(repoParts[0], repoParts[1])
        val branch = metadata.taskBranch
        val expectedBase = metadata.expectedBaseRevision

        audit(
            PatchAuditEventType.OPERATOR_DECISION,
            "Operator `${authorization.operatorLogin.ifBlank { "operator" }}` authorized patch ${metadata.patchSetId}.",
        )

        val attestation = Attestation(
            transport = Transport.UNIFIED_DIFF_V1,
            agentId = agentId.ifBlank { "unknown" },
            envelopeDigest = metadata.payloadSha256,
            contractDigest = contractDigest,
            uploadedBy = authorization.operatorLogin,
            capabilityReason = "Operator authorized unified_diff_v1 patch (${metadata.patchSetId}).",
        )

        val operationId = operationIdFor(contract, metadata.payloadSha256)
        val existingDetail = runCatching { journal.detail(operationId) }.getOrNull()

        // 2. Reconcile previously committed or ambiguously in-flight operation.
        if (existingDetail != null) {
            if (existingDetail.startsWith(PREFIX_COMMITTED)) {
                val recordedSha = existingDetail.removePrefix(PREFIX_COMMITTED)
                val verified = verifyBranchCommit(repo, branch, recordedSha, expectedBase, null, admitted.stagedFiles, cid)
                if (verified != null) {
                    return fail(
                        code = PatchRejectionCode.PATCH_COMMIT_VERIFICATION_FAILED,
                        operation = "reconcile_committed",
                        message = verified.message,
                        path = verified.path,
                    )
                }
                audit(
                    PatchAuditEventType.POST_WRITE_VERIFIED,
                    "Reused verified commit $recordedSha from idempotency journal.",
                )
                return PatchApplicationOutcome.Applied(
                    commitSha = recordedSha,
                    attestation = attestation,
                    metadata = metadata.copy(
                        commitSha = recordedSha,
                        operatorAuthorization = authorization,
                    ),
                    auditEvents = events.toList(),
                    noop = true,
                )
            }
            if (existingDetail.startsWith(PREFIX_CANDIDATE)) {
                val candidateSha = existingDetail.removePrefix(PREFIX_CANDIDATE)
                val headNow = try {
                    gitHub.readBranchHead(repo, branch)
                } catch (err: Throwable) {
                    return fail(
                        code = PatchRejectionCode.PATCH_AMBIGUOUS_PROVIDER_RESPONSE,
                        operation = "reconcile_candidate",
                        message = "Could not reconcile prior commit attempt: ${err.message}",
                        retryable = true,
                    )
                }
                if (headNow == candidateSha) {
                    val verifyFailure = verifyBranchCommit(
                        repo,
                        branch,
                        candidateSha,
                        expectedBase,
                        null,
                        admitted.stagedFiles,
                        cid,
                    )
                    if (verifyFailure != null) {
                        return fail(
                            code = PatchRejectionCode.PATCH_COMMIT_VERIFICATION_FAILED,
                            operation = "reconcile_verify",
                            message = verifyFailure.message,
                            path = verifyFailure.path,
                        )
                    }
                    journal.record(operationId, PREFIX_COMMITTED + candidateSha)
                    audit(
                        PatchAuditEventType.POST_WRITE_VERIFIED,
                        "Reconciled previously ambiguous update; branch `$branch` verified at $candidateSha.",
                    )
                    return PatchApplicationOutcome.Applied(
                        commitSha = candidateSha,
                        attestation = attestation,
                        metadata = metadata.copy(
                            commitSha = candidateSha,
                            operatorAuthorization = authorization,
                        ),
                        auditEvents = events.toList(),
                        reconciled = true,
                    )
                }
                if (headNow != expectedBase) {
                    return fail(
                        code = PatchRejectionCode.PATCH_BRANCH_HEAD_RACE,
                        operation = "reconcile_candidate",
                        message = "Branch `$branch` moved to ${headNow?.take(12) ?: "missing"} while reconciling prior attempt; no force update was performed.",
                    )
                }
                // Prior updateRef never moved the branch; advance ref to candidateSha if valid or re-run below.
            }
        }

        // 3. Reconfirm branch head immediately prior to creating objects.
        val initialHead = try {
            gitHub.readBranchHead(repo, branch)
        } catch (err: Throwable) {
            return fail(
                code = PatchRejectionCode.PATCH_AMBIGUOUS_PROVIDER_RESPONSE,
                operation = "read_branch_head",
                message = "Could not confirm current branch head: ${err.message}",
                retryable = true,
            )
        }
        if (initialHead == null || initialHead != expectedBase) {
            return fail(
                code = PatchRejectionCode.PATCH_BRANCH_HEAD_RACE,
                operation = "check_branch_head",
                message = if (initialHead == null) {
                    "Task branch `$branch` was not found before patch commit."
                } else {
                    "Task branch `$branch` advanced from ${expectedBase.take(12)} to ${initialHead.take(12)} before commit; no force update occurred."
                },
            )
        }

        // 4. Create blobs, single tree (including null-sha deletions), and single commit.
        val baseTreeSha: String
        val entries: List<TreeEntry>
        val newTreeSha: String
        val commitSha: String
        try {
            baseTreeSha = gitHub.readCommitTree(repo, expectedBase)
            entries = admitted.stagedFiles.map { file ->
                if (file.kind == PatchChangeKind.DELETE) {
                    TreeEntry(
                        path = file.path,
                        mode = REGULAR_FILE_MODE,
                        type = "blob",
                        sha = null,
                    )
                } else {
                    val bytes = file.newBytes ?: ByteArray(0)
                    val blobSha = gitHub.createBlob(repo, bytes)
                    TreeEntry(
                        path = file.path,
                        mode = REGULAR_FILE_MODE,
                        type = "blob",
                        sha = blobSha,
                    )
                }
            }
            newTreeSha = gitHub.createTree(repo, baseTreeSha, entries)
            val fullMessage = buildCommitMessage(
                summary = commitSummary,
                attestation = attestation,
                patchSetId = metadata.patchSetId,
                stagedTreeDigest = admitted.preview.stagedTreeDigest,
                expectedBaseRevision = expectedBase,
            )
            commitSha = gitHub.createCommit(
                repository = repo,
                message = fullMessage,
                treeSha = newTreeSha,
                parents = listOf(expectedBase),
            )
            audit(
                PatchAuditEventType.COMMIT_CREATED,
                "Created commit $commitSha over tree $newTreeSha (parent $expectedBase).",
            )
        } catch (err: Throwable) {
            return fail(
                code = PatchRejectionCode.PATCH_AMBIGUOUS_PROVIDER_RESPONSE,
                operation = "create_commit",
                message = "Provider failed while preparing patch commit: ${err.message}",
                retryable = true,
            )
        }

        // 5. Reconfirm branch head again right before non-force ref update.
        val preUpdateHead = try {
            gitHub.readBranchHead(repo, branch)
        } catch (err: Throwable) {
            return fail(
                code = PatchRejectionCode.PATCH_AMBIGUOUS_PROVIDER_RESPONSE,
                operation = "recheck_branch_head",
                message = "Could not reconfirm branch head before ref update: ${err.message}",
                retryable = true,
            )
        }
        if (preUpdateHead != expectedBase) {
            return fail(
                code = PatchRejectionCode.PATCH_BRANCH_HEAD_RACE,
                operation = "recheck_branch_head",
                message = "Task branch `$branch` moved to ${preUpdateHead?.take(12) ?: "missing"} before branch ref update; aborting without force-push.",
            )
        }

        journal.recordIntent(
            OperationIntent(
                operationId = operationId,
                taskId = contract.task.taskId,
                operationType = OperationType.COMMIT,
                repository = contract.repository.repository,
                branch = branch,
                baseSha = expectedBase,
                recordedAtMillis = System.currentTimeMillis(),
            ),
        )
        journal.record(operationId, PREFIX_CANDIDATE + commitSha)

        try {
            val updated = gitHub.updateRef(repo, branch, commitSha)
            if (!updated) {
                return fail(
                    code = PatchRejectionCode.PATCH_AMBIGUOUS_PROVIDER_RESPONSE,
                    operation = "update_ref",
                    message = "Repository provider did not confirm branch ref update; reconcile before retrying.",
                    retryable = true,
                )
            }
            audit(
                PatchAuditEventType.BRANCH_REF_UPDATED,
                "Updated branch `$branch` non-force to $commitSha.",
            )
        } catch (err: Throwable) {
            return fail(
                code = PatchRejectionCode.PATCH_AMBIGUOUS_PROVIDER_RESPONSE,
                operation = "update_ref",
                message = "Provider returned an ambiguous error updating branch `$branch`: ${err.message}. Retry to reconcile.",
                retryable = true,
            )
        }

        // 6. Post-write verification: confirm branch head, commit parent/tree, and file bytes.
        val verifyFailure = verifyBranchCommit(
            repo = repo,
            branch = branch,
            commitSha = commitSha,
            expectedParentSha = expectedBase,
            expectedTreeSha = newTreeSha,
            stagedFiles = admitted.stagedFiles,
            cid = cid,
        )
        if (verifyFailure != null) {
            return fail(
                code = PatchRejectionCode.PATCH_COMMIT_VERIFICATION_FAILED,
                operation = verifyFailure.operation,
                message = verifyFailure.message,
                path = verifyFailure.path,
            )
        }

        journal.record(operationId, PREFIX_COMMITTED + commitSha)
        audit(
            PatchAuditEventType.POST_WRITE_VERIFIED,
            "Verified branch `$branch` head $commitSha, parent, tree, and ${admitted.stagedFiles.size} file(s).",
        )

        return PatchApplicationOutcome.Applied(
            commitSha = commitSha,
            attestation = attestation,
            metadata = metadata.copy(
                commitSha = commitSha,
                operatorAuthorization = authorization,
            ),
            auditEvents = events.toList(),
        )
    }

    private suspend fun verifyBranchCommit(
        repo: RepositoryRef,
        branch: String,
        commitSha: String,
        expectedParentSha: String,
        expectedTreeSha: String?,
        stagedFiles: List<StagedPatchFile>,
        cid: String,
    ): PatchRejection? {
        val observedHead = try {
            gitHub.readBranchHead(repo, branch)
        } catch (err: Throwable) {
            return verifyError(cid, "verify_head", "Failed to read back branch `$branch`: ${err.message}")
        }
        if (observedHead != commitSha) {
            return verifyError(
                cid,
                "verify_head",
                "Expected branch `$branch` to point to $commitSha after commit, but found ${observedHead ?: "missing"}.",
            )
        }
        val commitInfo = try {
            gitHub.readCommitInfo(repo, commitSha)
        } catch (err: Throwable) {
            return verifyError(cid, "verify_commit", "Failed to read back commit $commitSha: ${err.message}")
        }
        if (commitInfo.parents != listOf(expectedParentSha)) {
            return verifyError(
                cid,
                "verify_commit_parent",
                "Commit $commitSha parent mismatch: expected [$expectedParentSha], got ${commitInfo.parents}.",
            )
        }
        if (expectedTreeSha != null && commitInfo.treeSha != expectedTreeSha) {
            return verifyError(
                cid,
                "verify_commit_tree",
                "Commit $commitSha tree mismatch: expected $expectedTreeSha, got ${commitInfo.treeSha}.",
            )
        }
        for (file in stagedFiles) {
            if (file.kind == PatchChangeKind.DELETE) {
                val readBack = try {
                    gitHub.readFileAtCommit(repo, commitSha, file.path)
                } catch (err: Throwable) {
                    return verifyError(
                        cid,
                        "verify_deleted_file",
                        "Failed to verify deletion of `${file.path}`: ${err.message}",
                        file.path,
                    )
                }
                if (readBack != null) {
                    return verifyError(
                        cid,
                        "verify_deleted_file",
                        "File `${file.path}` still exists at commit $commitSha after expected deletion.",
                        file.path,
                    )
                }
            } else {
                val expectedBytes = file.newBytes ?: ByteArray(0)
                val stored = try {
                    gitHub.downloadFile(repo, branch, file.path)
                } catch (err: Throwable) {
                    return verifyError(
                        cid,
                        "verify_written_file",
                        "Failed to read back `${file.path}` after commit: ${err.message}",
                        file.path,
                    )
                }
                if (!stored.contentEquals(expectedBytes)) {
                    return verifyError(
                        cid,
                        "verify_written_file",
                        "File `${file.path}` on branch `$branch` does not match the staged validated bytes.",
                        file.path,
                    )
                }
            }
        }
        return null
    }

    private fun verifyError(
        cid: String,
        operation: String,
        message: String,
        path: String? = null,
    ): PatchRejection = PatchRejection(
        code = PatchRejectionCode.PATCH_COMMIT_VERIFICATION_FAILED,
        component = "verification",
        operation = operation,
        retryable = false,
        correlationId = cid,
        message = message,
        path = path,
    )

    private fun buildCommitMessage(
        summary: String,
        attestation: Attestation,
        patchSetId: String,
        stagedTreeDigest: String,
        expectedBaseRevision: String,
    ): String = buildString {
        append(attestation.commitMessage(summary))
        append('\n')
        append("patch-set-id: ").append(patchSetId).append('\n')
        append("staged-tree-digest: ").append(stagedTreeDigest).append('\n')
        append("expected-base-revision: ").append(expectedBaseRevision)
    }

    companion object {
        private const val REGULAR_FILE_MODE = "100644"
        private const val PREFIX_CANDIDATE = "CANDIDATE:"
        private const val PREFIX_COMMITTED = "COMMITTED:"

        /** Stable operation idempotency key bound to task, execution, and exact patch digest. */
        fun operationIdFor(contract: BuildTaskContract, payloadSha256: String): String =
            "patch-commit-${contract.task.taskId}-${contract.task.executionId}-$payloadSha256"
    }
}
