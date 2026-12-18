package com.inscopexlabs.gitana.bbranch.delivery.patch

import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.PathPolicy
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.contract.ValidatorRegistry
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID

/**
 * Outcome of Phase A non-mutating patch admission.
 */
sealed class PatchAdmissionOutcome {
    data class Accepted(val admitted: AdmittedPatchSet) : PatchAdmissionOutcome()
    data class Rejected(
        val rejections: List<PatchRejection>,
        val metadata: PatchMetadata,
        val auditEvents: List<PatchAuditEvent>,
    ) : PatchAdmissionOutcome()
}

/**
 * Phase A of the `unified_diff_v1` patch pipeline (POC v2 addendum section 6.1).
 *
 * Admission is strictly non-mutating: it reads baseline files at the pinned baseline commit SHA,
 * parses the unified diff, enforces path and size policies, applies hunks in memory with exact
 * context and zero fuzz, runs pinned validators, builds the operator review preview, and emits
 * non-secret audit events. It never modifies the repository or branch.
 *
 * Standard 2, Stage 5: constructor-injected dependencies allow testing against a fake provider
 * without Android or network dependencies.
 */
class PatchAdmissionService(
    private val gitHub: BBranchGitHubPort,
    private val registry: ValidatorRegistry = ValidatorRegistry.builtIn(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val correlationIdFactory: () -> String = { "cid-" + UUID.randomUUID().toString().take(8) },
    private val patchSetIdFactory: () -> String = { "pset-" + UUID.randomUUID().toString().take(8) },
) {

    /**
     * Admits [rawPatchText] against [contract] and [provisionedTask] without mutating the branch.
     */
    suspend fun admit(
        rawPatchText: String,
        inputMethod: PatchInputMethod,
        contract: BuildTaskContract,
        provisionedTask: ProvisionedTask?,
        attempt: Int = 1,
    ): PatchAdmissionOutcome = admit(
        rawPatchBytes = rawPatchText.toByteArray(Charsets.UTF_8),
        inputMethod = inputMethod,
        contract = contract,
        provisionedTask = provisionedTask,
        attempt = attempt,
    )

    /**
     * Admits [rawPatchBytes] against [contract] and [provisionedTask] without mutating the branch.
     */
    suspend fun admit(
        rawPatchBytes: ByteArray,
        inputMethod: PatchInputMethod,
        contract: BuildTaskContract,
        provisionedTask: ProvisionedTask?,
        attempt: Int = 1,
    ): PatchAdmissionOutcome {
        val now = clock()
        val cid = correlationIdFactory()
        val patchSetId = patchSetIdFactory()
        val payloadSha256 = sha256Hex(rawPatchBytes)
        val byteLength = rawPatchBytes.size.toLong()
        val contractDigest = contract.digest()
        val expectedBaseRevision = provisionedTask?.branchHeadSha?.takeIf { it.isNotBlank() }
            ?: provisionedTask?.baseCommitSha?.takeIf { it.isNotBlank() }
            ?: contract.repository.baseRevision

        val events = mutableListOf<PatchAuditEvent>()
        fun audit(type: PatchAuditEventType, message: String) {
            events += PatchAuditEvent(
                timestampMillis = clock(),
                type = type,
                message = message,
                correlationId = cid,
            )
        }

        fun baseMetadata(
            derivedPaths: List<String>,
            outcome: String,
        ): PatchMetadata = PatchMetadata(
            patchSetId = patchSetId,
            taskId = contract.task.taskId,
            executionId = contract.task.executionId,
            attempt = attempt,
            contractDigest = contractDigest,
            repository = contract.repository.repository,
            taskBranch = provisionedTask?.branch ?: contract.repository.branch,
            expectedBaseRevision = expectedBaseRevision,
            receivedTimestampMillis = now,
            inputMethod = inputMethod,
            format = Transport.UNIFIED_DIFF_V1,
            byteLength = byteLength,
            payloadSha256 = payloadSha256,
            parserVersion = UnifiedDiffParser.PARSER_VERSION,
            derivedChangedPaths = derivedPaths,
            validationOutcome = outcome,
        )

        fun fail(
            rejections: List<PatchRejection>,
            derivedPaths: List<String> = emptyList(),
        ): PatchAdmissionOutcome.Rejected {
            audit(
                PatchAuditEventType.FAILURE_OR_RECONCILIATION,
                "Patch admission rejected (${rejections.firstOrNull()?.code?.name ?: "UNKNOWN"}).",
            )
            return PatchAdmissionOutcome.Rejected(
                rejections = rejections,
                metadata = baseMetadata(derivedPaths, "rejected"),
                auditEvents = events.toList(),
            )
        }

        audit(
            PatchAuditEventType.PATCH_RECEIVED,
            "Received patch via ${inputMethod.wireName} ($byteLength bytes).",
        )
        audit(
            PatchAuditEventType.PATCH_DIGEST_COMPUTED,
            "Computed payload SHA-256 $payloadSha256.",
        )

        // 1. Bind to eligible task and transport.
        if (provisionedTask == null) {
            return fail(
                listOf(
                    rejection(
                        PatchRejectionCode.PATCH_TASK_NOT_ELIGIBLE,
                        component = "admission",
                        operation = "bind_task",
                        correlationId = cid,
                        message = "Provision the task branch before submitting a patch.",
                    ),
                ),
            )
        }
        if (provisionedTask.taskId != contract.task.taskId ||
            provisionedTask.executionId != contract.task.executionId ||
            provisionedTask.contractDigest != contractDigest ||
            provisionedTask.repository != contract.repository.repository
        ) {
            return fail(
                listOf(
                    rejection(
                        PatchRejectionCode.PATCH_CONTRACT_MISMATCH,
                        component = "admission",
                        operation = "bind_task",
                        correlationId = cid,
                        message = "The provisioned task does not match the active contract digest or identity.",
                    ),
                ),
            )
        }
        if (!contract.delivery.transport.allowed.contains(Transport.UNIFIED_DIFF_V1)) {
            return fail(
                listOf(
                    rejection(
                        PatchRejectionCode.PATCH_TRANSPORT_NOT_ALLOWED,
                        component = "admission",
                        operation = "check_transport",
                        correlationId = cid,
                        message = "This task contract does not allow unified_diff_v1 patch delivery.",
                    ),
                ),
            )
        }

        // 2. Enforce patch byte limit before parsing.
        if (rawPatchBytes.isEmpty()) {
            return fail(
                listOf(
                    rejection(
                        PatchRejectionCode.PATCH_EMPTY,
                        component = "admission",
                        operation = "receive",
                        correlationId = cid,
                        message = "The patch payload is empty.",
                        retryable = true,
                    ),
                ),
            )
        }
        val maxPatchBytes = contract.delivery.limits.effectiveMaxPatchBytes()
        if (byteLength > maxPatchBytes) {
            return fail(
                listOf(
                    rejection(
                        PatchRejectionCode.PATCH_TOO_LARGE,
                        component = "limits",
                        operation = "check_patch_bytes",
                        correlationId = cid,
                        message = "The patch payload is $byteLength bytes, which exceeds the limit of $maxPatchBytes bytes.",
                    ),
                ),
            )
        }

        // The patch must name the contract revision it was prepared for, wherever the handoff asked it to.
        val (namedDigest, diffText) = PatchContractLine.extract(rawPatchBytes.toString(Charsets.UTF_8))
        val lineRequired = provisionedTask.prompt.contains(PatchContractLine.HANDOFF_HEADING)
        if ((namedDigest == null && lineRequired) || (namedDigest != null && namedDigest != contractDigest)) {
            val problem = if (namedDigest == null) {
                "The patch has no `Contract:` line, so it cannot be matched to this task."
            } else {
                "The patch was prepared for a different contract revision."
            }
            return fail(
                listOf(
                    rejection(
                        PatchRejectionCode.PATCH_CONTRACT_MISMATCH,
                        component = "admission",
                        operation = "check_contract_line",
                        correlationId = cid,
                        message = problem + " Its first line must be `" + PatchContractLine.of(contractDigest) +
                            "`. Ask the agent to redo it from the current handoff.",
                        retryable = true,
                    ),
                ),
            )
        }
        val diffBytes = if (namedDigest == null) rawPatchBytes else diffText.toByteArray(Charsets.UTF_8)

        // 3. Parse unified diff strictly before hitting remote baseline files when possible.
        val parsed = when (val parseResult = UnifiedDiffParser.parse(diffBytes, cid)) {
            is PatchParseResult.Failure -> {
                audit(
                    PatchAuditEventType.PARSER_RESULT,
                    "Parser rejected patch: ${parseResult.rejections.firstOrNull()?.message.orEmpty()}",
                )
                return fail(parseResult.rejections)
            }
            is PatchParseResult.Success -> {
                audit(
                    PatchAuditEventType.PARSER_RESULT,
                    "Parsed ${parseResult.patch.files.size} file section(s).",
                )
                parseResult.patch
            }
        }
        val derivedPaths = parsed.files.map { PathPolicy.canonical(it.effectivePath) }

        val maxPatchFiles = contract.delivery.limits.effectiveMaxPatchFiles()
        if (parsed.files.size > maxPatchFiles) {
            return fail(
                listOf(
                    rejection(
                        PatchRejectionCode.PATCH_TOO_MANY_FILES,
                        component = "limits",
                        operation = "check_patch_files",
                        correlationId = cid,
                        message = "The patch touches ${parsed.files.size} files, exceeding the limit of $maxPatchFiles files.",
                    ),
                ),
                derivedPaths,
            )
        }

        // 4. Verify path safety, denied paths, approved write paths, and deletion policy.
        val pathRejections = checkPathsAndPolicy(parsed, contract, cid)
        if (pathRejections.isNotEmpty()) {
            audit(
                PatchAuditEventType.PATH_POLICY_RESULT,
                "Path policy rejected ${pathRejections.size} item(s).",
            )
            return fail(pathRejections, derivedPaths)
        }
        audit(PatchAuditEventType.PATH_POLICY_RESULT, "All ${derivedPaths.size} changed path(s) satisfy policy.")

        // 5. Verify repository reference and pinned branch head baseline (never silently rebase).
        val repoRef = parseRepoRef(contract.repository.repository)
            ?: return fail(
                listOf(
                    rejection(
                        PatchRejectionCode.PATCH_CONTRACT_MISMATCH,
                        component = "baseline",
                        operation = "parse_repository",
                        correlationId = cid,
                        message = "Repository name `${contract.repository.repository}` is invalid.",
                    ),
                ),
                derivedPaths,
            )
        if (expectedBaseRevision.isBlank()) {
            return fail(
                listOf(
                    rejection(
                        PatchRejectionCode.PATCH_TASK_NOT_ELIGIBLE,
                        component = "baseline",
                        operation = "check_baseline",
                        correlationId = cid,
                        message = "No baseline commit SHA is pinned for the task execution.",
                    ),
                ),
                derivedPaths,
            )
        }

        val currentBranchHead = gitHub.readBranchHead(repoRef, provisionedTask.branch)
        if (currentBranchHead == null || currentBranchHead != expectedBaseRevision) {
            audit(
                PatchAuditEventType.BASELINE_CHECKED,
                "Baseline rejected: branch `${provisionedTask.branch}` head is `${currentBranchHead ?: "missing"}`, expected `$expectedBaseRevision`.",
            )
            return fail(
                listOf(
                    rejection(
                        PatchRejectionCode.PATCH_BASELINE_STALE,
                        component = "baseline",
                        operation = "check_branch_head",
                        correlationId = cid,
                        message = if (currentBranchHead == null) {
                            "The task branch `${provisionedTask.branch}` no longer exists on the repository."
                        } else {
                            "The task branch moved from pinned baseline ${expectedBaseRevision.take(12)} to ${currentBranchHead.take(12)}. Re-generate the patch against the current baseline; Gitana will not silently rebase."
                        },
                    ),
                ),
                derivedPaths,
            )
        }
        audit(
            PatchAuditEventType.BASELINE_CHECKED,
            "Branch `${provisionedTask.branch}` confirmed at pinned baseline $expectedBaseRevision.",
        )

        // 6. Read base files and apply hunks in memory with zero fuzz.
        val stagedFiles = mutableListOf<StagedPatchFile>()
        val previews = mutableListOf<PatchFilePreview>()
        val applyRejections = mutableListOf<PatchRejection>()

        for (section in parsed.files) {
            val canonicalPath = PathPolicy.canonical(section.effectivePath)
            val baselineBytes = gitHub.readFileAtCommit(repoRef, expectedBaseRevision, canonicalPath)

            when (section.kind) {
                PatchChangeKind.ADD -> {
                    if (baselineBytes != null) {
                        applyRejections += rejection(
                            PatchRejectionCode.PATCH_TARGET_ALREADY_EXISTS,
                            component = "applier",
                            operation = "check_add_target",
                            correlationId = cid,
                            message = "Cannot add `$canonicalPath` because it already exists at baseline ${expectedBaseRevision.take(12)}.",
                            path = canonicalPath,
                        )
                        continue
                    }
                    val newText = applyAddHunk(section.hunks.single())
                    val newBytes = newText.toByteArray(Charsets.UTF_8)
                    val deliverable = contract.delivery.requiredArtifacts.firstOrNull {
                        PathPolicy.canonical(it.path) == canonicalPath
                    }
                    val (valState, valMsg, valRejections) = validateFileBytes(
                        canonicalPath,
                        newBytes,
                        deliverable?.maxBytes,
                        deliverable?.validation.orEmpty(),
                        cid,
                    )
                    applyRejections += valRejections
                    val diffText = section.renderNormalizedDiff()
                    stagedFiles += StagedPatchFile(
                        path = canonicalPath,
                        kind = PatchChangeKind.ADD,
                        oldBytes = null,
                        newBytes = newBytes,
                        resultSha256 = sha256Hex(newBytes),
                        validationState = valState,
                        validationMessage = valMsg,
                        diffText = diffText,
                    )
                    previews += previewFor(section, canonicalPath, null, newBytes.size, valState, valMsg, diffText)
                }

                PatchChangeKind.DELETE -> {
                    if (baselineBytes == null) {
                        applyRejections += rejection(
                            PatchRejectionCode.PATCH_BASE_FILE_MISSING,
                            component = "applier",
                            operation = "check_delete_base",
                            correlationId = cid,
                            message = "Cannot delete `$canonicalPath` because it does not exist at baseline ${expectedBaseRevision.take(12)}.",
                            path = canonicalPath,
                        )
                        continue
                    }
                    val baselineText = decodeStrictUtf8(baselineBytes)
                    if (baselineText == null) {
                        applyRejections += rejection(
                            PatchRejectionCode.PATCH_INVALID_UTF8,
                            component = "applier",
                            operation = "decode_base",
                            correlationId = cid,
                            message = "Baseline file `$canonicalPath` is not valid UTF-8 text and cannot be patched.",
                            path = canonicalPath,
                        )
                        continue
                    }
                    val deleteError = verifyDeleteHunk(canonicalPath, baselineText, section.hunks.single(), cid)
                    if (deleteError != null) {
                        applyRejections += deleteError
                        continue
                    }
                    val valMsg = "Deleted file verified against baseline."
                    val diffText = section.renderNormalizedDiff()
                    stagedFiles += StagedPatchFile(
                        path = canonicalPath,
                        kind = PatchChangeKind.DELETE,
                        oldBytes = baselineBytes,
                        newBytes = null,
                        resultSha256 = "",
                        validationState = "passed",
                        validationMessage = valMsg,
                        diffText = diffText,
                    )
                    previews += previewFor(section, canonicalPath, baselineBytes.size, null, "passed", valMsg, diffText)
                }

                PatchChangeKind.MODIFY -> {
                    if (baselineBytes == null) {
                        applyRejections += rejection(
                            PatchRejectionCode.PATCH_BASE_FILE_MISSING,
                            component = "applier",
                            operation = "check_modify_base",
                            correlationId = cid,
                            message = "Cannot modify `$canonicalPath` because it does not exist at baseline ${expectedBaseRevision.take(12)}.",
                            path = canonicalPath,
                        )
                        continue
                    }
                    val baselineText = decodeStrictUtf8(baselineBytes)
                    if (baselineText == null) {
                        applyRejections += rejection(
                            PatchRejectionCode.PATCH_INVALID_UTF8,
                            component = "applier",
                            operation = "decode_base",
                            correlationId = cid,
                            message = "Baseline file `$canonicalPath` is not valid UTF-8 text and cannot be patched.",
                            path = canonicalPath,
                        )
                        continue
                    }
                    val hunkResult = applyModifyHunks(canonicalPath, baselineText, section.hunks, cid)
                    if (hunkResult.rejection != null) {
                        applyRejections += hunkResult.rejection
                        continue
                    }
                    val newBytes = hunkResult.resultText!!.toByteArray(Charsets.UTF_8)
                    val deliverable = contract.delivery.requiredArtifacts.firstOrNull {
                        PathPolicy.canonical(it.path) == canonicalPath
                    }
                    val (valState, valMsg, valRejections) = validateFileBytes(
                        canonicalPath,
                        newBytes,
                        deliverable?.maxBytes,
                        deliverable?.validation.orEmpty(),
                        cid,
                    )
                    applyRejections += valRejections
                    val diffText = section.renderNormalizedDiff()
                    stagedFiles += StagedPatchFile(
                        path = canonicalPath,
                        kind = PatchChangeKind.MODIFY,
                        oldBytes = baselineBytes,
                        newBytes = newBytes,
                        resultSha256 = sha256Hex(newBytes),
                        validationState = valState,
                        validationMessage = valMsg,
                        diffText = diffText,
                    )
                    previews += previewFor(section, canonicalPath, baselineBytes.size, newBytes.size, valState, valMsg, diffText)
                }
            }
        }

        // 7. Enforce total byte limit on resulting bytes and required artifact coverage.
        val totalResultBytes = stagedFiles.sumOf { it.newBytes?.size?.toLong() ?: 0L }
        if (totalResultBytes > contract.delivery.limits.maxTotalBytes) {
            applyRejections += rejection(
                PatchRejectionCode.PATCH_TOTAL_TOO_LARGE,
                component = "limits",
                operation = "check_total_bytes",
                correlationId = cid,
                message = "Total resulting bytes ($totalResultBytes) exceed contract max_total_bytes (${contract.delivery.limits.maxTotalBytes}).",
            )
        }

        val stagedByPath = stagedFiles.associateBy { PathPolicy.canonical(it.path) }
        for (deliverable in contract.delivery.requiredArtifacts.filter { it.required }) {
            val reqPath = PathPolicy.canonical(deliverable.path)
            val staged = stagedByPath[reqPath]
            if (staged != null && staged.kind == PatchChangeKind.DELETE) {
                applyRejections += rejection(
                    PatchRejectionCode.PATCH_DELETION_NOT_PERMITTED,
                    component = "policy",
                    operation = "check_required_artifacts",
                    correlationId = cid,
                    message = "Cannot delete required deliverable `$reqPath`.",
                    path = reqPath,
                )
            } else if (staged == null && gitHub.readFileAtCommit(repoRef, expectedBaseRevision, reqPath) == null) {
                applyRejections += rejection(
                    PatchRejectionCode.PATCH_MISSING_REQUIRED_ARTIFACT,
                    component = "validator",
                    operation = "check_required_artifacts",
                    correlationId = cid,
                    message = "Required deliverable `$reqPath` is missing from the patch and baseline.",
                    path = reqPath,
                )
            }
        }

        if (applyRejections.isNotEmpty()) {
            audit(
                PatchAuditEventType.VALIDATION_RESULT,
                "Validation/application rejected (${applyRejections.first().code.name}).",
            )
            return fail(applyRejections, derivedPaths)
        }

        audit(
            PatchAuditEventType.VALIDATION_RESULT,
            "All ${stagedFiles.size} staged file(s) applied cleanly and passed validators.",
        )

        val stagedTreeDigest = computeStagedTreeDigest(stagedFiles)
        val preview = PatchPreview(
            patchSetId = patchSetId,
            files = previews,
            totalAddedFiles = stagedFiles.count { it.kind == PatchChangeKind.ADD },
            totalModifiedFiles = stagedFiles.count { it.kind == PatchChangeKind.MODIFY },
            totalDeletedFiles = stagedFiles.count { it.kind == PatchChangeKind.DELETE },
            totalResultBytes = totalResultBytes,
            stagedTreeDigest = stagedTreeDigest,
            policySummary = "Approved roots: ${contract.policy.approvedWritePaths.joinToString(", ")}; " +
                "deletions ${if (isDeletionForbidden(contract)) "disabled" else "permitted for non-required policy paths"}",
        )
        audit(
            PatchAuditEventType.PREVIEW_PRESENTED,
            "Prepared non-mutating preview ($stagedTreeDigest) awaiting explicit operator authorization.",
        )

        return PatchAdmissionOutcome.Accepted(
            AdmittedPatchSet(
                metadata = baseMetadata(derivedPaths, "passed"),
                parsed = parsed,
                stagedFiles = stagedFiles,
                preview = preview,
                auditEvents = events.toList(),
            ),
        )
    }

    private fun checkPathsAndPolicy(
        parsed: ParsedPatch,
        contract: BuildTaskContract,
        cid: String,
    ): List<PatchRejection> {
        val rejections = mutableListOf<PatchRejection>()
        val deletionForbidden = isDeletionForbidden(contract)
        val allDenied = (DEFAULT_DENIED_PATHS + contract.policy.deniedPaths).distinct()

        for (section in parsed.files) {
            val pathsToCheck = listOfNotNull(section.oldPath, section.newPath).distinct()
            for (rawPath in pathsToCheck) {
                val unsafe = PathPolicy.rejectionReason(rawPath)
                if (unsafe != null) {
                    rejections += rejection(
                        PatchRejectionCode.PATCH_PATH_UNSAFE,
                        component = "path_policy",
                        operation = "canonicalize",
                        correlationId = cid,
                        message = "Path `$rawPath` is unsafe: $unsafe",
                        path = rawPath,
                    )
                    continue
                }
                val canonical = PathPolicy.canonical(rawPath)
                if (PathPolicy.isDenied(canonical, allDenied)) {
                    rejections += rejection(
                        PatchRejectionCode.PATCH_PATH_DENIED,
                        component = "path_policy",
                        operation = "check_denied",
                        correlationId = cid,
                        message = "Path `$canonical` matches a denied or protected location.",
                        path = canonical,
                    )
                    continue
                }
                if (!PathPolicy.isWithinApproved(canonical, contract.policy.approvedWritePaths)) {
                    rejections += rejection(
                        PatchRejectionCode.PATCH_PATH_OUTSIDE_APPROVED,
                        component = "path_policy",
                        operation = "check_approved",
                        correlationId = cid,
                        message = "Path `$canonical` lies outside policy.approved_write_paths.",
                        path = canonical,
                    )
                    continue
                }
            }
            if (section.kind == PatchChangeKind.DELETE && deletionForbidden) {
                rejections += rejection(
                    PatchRejectionCode.PATCH_DELETION_NOT_PERMITTED,
                    component = "path_policy",
                    operation = "check_delete",
                    correlationId = cid,
                    message = "Deletion of `${PathPolicy.canonical(section.effectivePath)}` is forbidden by task policy.",
                    path = PathPolicy.canonical(section.effectivePath),
                )
            }
        }
        return rejections
    }

    private fun isDeletionForbidden(contract: BuildTaskContract): Boolean =
        contract.policy.protectedActions.any { it.equals("delete", ignoreCase = true) }

    private fun applyAddHunk(hunk: PatchHunk): String {
        val addedLines = hunk.lines.map { it.text }
        if (addedLines.isEmpty()) return ""
        return addedLines.joinToString("\n") + if (!hunk.noNewlineAtNewEnd) "\n" else ""
    }

    private fun verifyDeleteHunk(
        path: String,
        baselineText: String,
        hunk: PatchHunk,
        cid: String,
    ): PatchRejection? {
        val (oldLines, oldHasTrailingNewline) = splitFileLines(baselineText)
        val expectedStart = if (oldLines.isEmpty()) 0 else 1
        if ((hunk.oldStart != expectedStart && !(oldLines.isEmpty() && hunk.oldStart == 1)) ||
            hunk.oldCount != oldLines.size
        ) {
            return rejection(
                PatchRejectionCode.PATCH_HUNK_CONFLICT,
                component = "applier",
                operation = "apply_delete_hunk",
                correlationId = cid,
                message = "Deletion hunk for `$path` does not match the full baseline file line count (${oldLines.size}).",
                path = path,
                hunkIndex = 1,
                line = hunk.oldStart,
            )
        }
        if (oldLines.isNotEmpty() && hunk.noNewlineAtOldEnd == oldHasTrailingNewline) {
            return rejection(
                PatchRejectionCode.PATCH_HUNK_CONFLICT,
                component = "applier",
                operation = "apply_delete_hunk",
                correlationId = cid,
                message = "Deletion hunk for `$path` disagrees with baseline trailing newline.",
                path = path,
                hunkIndex = 1,
                line = oldLines.size,
            )
        }
        hunk.lines.forEachIndexed { idx, line ->
            if (oldLines[idx] != line.text) {
                return rejection(
                    PatchRejectionCode.PATCH_HUNK_CONFLICT,
                    component = "applier",
                    operation = "apply_delete_hunk",
                    correlationId = cid,
                    message = "Deletion hunk for `$path` does not match baseline content at line ${idx + 1}.",
                    path = path,
                    hunkIndex = 1,
                    line = idx + 1,
                )
            }
        }
        return null
    }

    private data class ModifyHunkOutcome(
        val resultText: String? = null,
        val rejection: PatchRejection? = null,
    )

    private fun applyModifyHunks(
        path: String,
        baselineText: String,
        hunks: List<PatchHunk>,
        cid: String,
    ): ModifyHunkOutcome {
        val (oldLines, oldHasTrailingNewline) = splitFileLines(baselineText)
        var oldCursor = 0
        val outLines = mutableListOf<String>()
        var newHasTrailingNewline = oldHasTrailingNewline

        for ((idx, hunk) in hunks.withIndex()) {
            val hunkNumber = idx + 1
            val expectedStartIndex = if (hunk.oldCount == 0) hunk.oldStart else hunk.oldStart - 1
            if (expectedStartIndex < oldCursor || expectedStartIndex > oldLines.size) {
                return ModifyHunkOutcome(
                    rejection = rejection(
                        PatchRejectionCode.PATCH_HUNK_CONFLICT,
                        component = "applier",
                        operation = "apply_hunk",
                        correlationId = cid,
                        message = "Hunk $hunkNumber of `$path` expects offset ${hunk.oldStart}, incompatible with baseline (${oldLines.size} lines).",
                        path = path,
                        hunkIndex = hunkNumber,
                        line = hunk.oldStart,
                    ),
                )
            }
            while (oldCursor < expectedStartIndex) {
                outLines += oldLines[oldCursor++]
            }
            for (line in hunk.lines) {
                when (line.kind) {
                    PatchLineKind.CONTEXT -> {
                        if (oldCursor >= oldLines.size || oldLines[oldCursor] != line.text) {
                            return ModifyHunkOutcome(
                                rejection = rejection(
                                    PatchRejectionCode.PATCH_HUNK_CONFLICT,
                                    component = "applier",
                                    operation = "match_context",
                                    correlationId = cid,
                                    message = "Hunk $hunkNumber of `$path` failed exact context match at baseline line ${oldCursor + 1}.",
                                    path = path,
                                    hunkIndex = hunkNumber,
                                    line = oldCursor + 1,
                                ),
                            )
                        }
                        outLines += line.text
                        oldCursor++
                    }
                    PatchLineKind.REMOVE -> {
                        if (oldCursor >= oldLines.size || oldLines[oldCursor] != line.text) {
                            return ModifyHunkOutcome(
                                rejection = rejection(
                                    PatchRejectionCode.PATCH_HUNK_CONFLICT,
                                    component = "applier",
                                    operation = "match_remove",
                                    correlationId = cid,
                                    message = "Hunk $hunkNumber of `$path` failed exact removal match at baseline line ${oldCursor + 1}.",
                                    path = path,
                                    hunkIndex = hunkNumber,
                                    line = oldCursor + 1,
                                ),
                            )
                        }
                        oldCursor++
                    }
                    PatchLineKind.ADD -> {
                        outLines += line.text
                    }
                }
            }
            if (hunk.noNewlineAtOldEnd && (oldCursor != oldLines.size || oldHasTrailingNewline)) {
                return ModifyHunkOutcome(
                    rejection = rejection(
                        PatchRejectionCode.PATCH_HUNK_CONFLICT,
                        component = "applier",
                        operation = "check_old_eof_newline",
                        correlationId = cid,
                        message = "Hunk $hunkNumber of `$path` expects no trailing newline on baseline file, which does not match baseline.",
                        path = path,
                        hunkIndex = hunkNumber,
                        line = oldCursor,
                    ),
                )
            }
            if (hunk.noNewlineAtNewEnd) {
                if (idx != hunks.lastIndex || oldCursor != oldLines.size) {
                    return ModifyHunkOutcome(
                        rejection = rejection(
                            PatchRejectionCode.PATCH_MALFORMED,
                            component = "applier",
                            operation = "check_new_eof_newline",
                            correlationId = cid,
                            message = "`\\ No newline at end of file` in hunk $hunkNumber of `$path` did not occur at end of file.",
                            path = path,
                            hunkIndex = hunkNumber,
                            line = oldCursor,
                        ),
                    )
                }
                newHasTrailingNewline = false
            } else if (oldCursor == oldLines.size && !oldHasTrailingNewline && hunk.lines.any { it.kind == PatchLineKind.ADD }) {
                newHasTrailingNewline = true
            }
        }

        while (oldCursor < oldLines.size) {
            outLines += oldLines[oldCursor++]
        }

        val rendered = if (outLines.isEmpty()) {
            ""
        } else {
            outLines.joinToString("\n") + if (newHasTrailingNewline) "\n" else ""
        }
        return ModifyHunkOutcome(resultText = rendered)
    }

    private fun validateFileBytes(
        path: String,
        bytes: ByteArray,
        maxBytes: Long?,
        validatorNames: List<String>,
        cid: String,
    ): Triple<String, String, List<PatchRejection>> {
        val rejections = mutableListOf<PatchRejection>()
        if (decodeStrictUtf8(bytes) == null) {
            val msg = "Resulting file `$path` is not valid UTF-8."
            rejections += rejection(
                PatchRejectionCode.PATCH_INVALID_UTF8,
                component = "validator",
                operation = "check_utf8",
                correlationId = cid,
                message = msg,
                path = path,
            )
            return Triple("failed", msg, rejections)
        }
        if (maxBytes != null && bytes.size.toLong() > maxBytes) {
            val msg = "Resulting file `$path` is ${bytes.size} bytes, exceeding deliverable cap of $maxBytes bytes."
            rejections += rejection(
                PatchRejectionCode.PATCH_FILE_TOO_LARGE,
                component = "limits",
                operation = "check_file_bytes",
                correlationId = cid,
                message = msg,
                path = path,
            )
            return Triple("failed", msg, rejections)
        }
        for (name in validatorNames) {
            val validator = registry.find(name) ?: continue
            val outcome = validator.validate(bytes)
            if (!outcome.passed) {
                rejections += rejection(
                    PatchRejectionCode.PATCH_VALIDATION_FAILED,
                    component = "validator",
                    operation = name,
                    correlationId = cid,
                    message = outcome.message,
                    path = path,
                    line = outcome.line,
                    retryable = true,
                )
                return Triple("failed", outcome.message, rejections)
            }
        }
        return Triple("passed", "Passed all contract validators.", rejections)
    }

    private fun previewFor(
        section: PatchFileSection,
        canonicalPath: String,
        oldBytes: Int?,
        newBytes: Int?,
        validationState: String,
        validationMessage: String,
        diffText: String,
    ): PatchFilePreview {
        val allLines = section.hunks.flatMap { it.lines }
        return PatchFilePreview(
            path = canonicalPath,
            changeKind = section.kind,
            oldBytes = oldBytes,
            newBytes = newBytes,
            hunkCount = section.hunks.size,
            additions = allLines.count { it.kind == PatchLineKind.ADD },
            deletions = allLines.count { it.kind == PatchLineKind.REMOVE },
            validationState = validationState,
            validationMessage = validationMessage,
            diffText = diffText,
        )
    }

    private fun computeStagedTreeDigest(files: List<StagedPatchFile>): String {
        val manifest = files
            .sortedBy { PathPolicy.canonical(it.path) }
            .joinToString("\n") { file ->
                "${file.kind.name}|${PathPolicy.canonical(file.path)}|${file.resultSha256}"
            }
        return sha256Hex(manifest.toByteArray(Charsets.UTF_8))
    }

    private fun splitFileLines(text: String): Pair<List<String>, Boolean> {
        if (text.isEmpty()) return emptyList<String>() to false
        val hasTrailingNewline = text.endsWith("\n")
        val raw = text.split("\n")
        val lines = if (hasTrailingNewline) raw.dropLast(1) else raw
        return lines to hasTrailingNewline
    }

    private fun decodeStrictUtf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

    private fun parseRepoRef(repository: String): RepositoryRef? {
        val parts = repository.split("/")
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) return null
        return RepositoryRef(parts[0], parts[1])
    }

    private fun rejection(
        code: PatchRejectionCode,
        component: String,
        operation: String,
        correlationId: String,
        message: String,
        path: String? = null,
        hunkIndex: Int? = null,
        line: Int? = null,
        retryable: Boolean = false,
    ): PatchRejection = PatchRejection(
        code = code,
        component = component,
        operation = operation,
        retryable = retryable,
        correlationId = correlationId,
        message = message,
        path = path,
        hunkIndex = hunkIndex,
        line = line,
    )

    companion object {
        private val DEFAULT_DENIED_PATHS = listOf(
            ".git",
            ".github/workflows",
            ".bbranch",
        )
    }
}
