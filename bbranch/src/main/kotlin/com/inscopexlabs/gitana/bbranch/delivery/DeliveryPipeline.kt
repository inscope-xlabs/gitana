package com.inscopexlabs.gitana.bbranch.delivery

import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.ContractValidator
import com.inscopexlabs.gitana.bbranch.contract.PathPolicy
import com.inscopexlabs.gitana.bbranch.contract.ValidatorRegistry
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import java.util.UUID

/**
 * The check of a delivery, in six stages.
 *
 * The stages are the ones of the addendum (stage 4):
 *
 * 1. the envelope is readable and it quotes a supported contract;
 * 2. the envelope belongs to this task: the identifiers, the digest, the required files
 *    and the absence of extras;
 * 3. the paths of the files are safe and they lie inside the approved write paths;
 * 4. the files and the delivery stay inside their size caps;
 * 5. the hashes and the sizes that the envelope declares are checked, and the ones that
 *    it does not declare are computed and recorded (decision D3);
 * 6. the content of every file passes the validator of its media type.
 *
 * The pipeline is **side effect free**: it reads, it never writes. Nothing reaches the
 * branch until the operator presses **Commit to branch** (addendum, stage 4).
 *
 * The content of the envelope is data and is never executed.
 */
class DeliveryPipeline(
    private val registry: ValidatorRegistry = ValidatorRegistry.builtIn(),
    private val correlationId: () -> String = { "cid-" + UUID.randomUUID().toString().take(8) },
) {

    /**
     * Checks the delivery of [text] against [contract].
     */
    fun run(text: String, contract: BuildTaskContract): DeliveryOutcome {
        val id = correlationId()
        val parsed = EnvelopeParser.parse(text, id)
        val envelope = parsed.envelope
        if (envelope == null) {
            return DeliveryOutcome(
                accepted = false,
                files = emptyList(),
                rejections = parsed.rejections,
                totalBytes = 0L,
            )
        }

        val conformance = checkConformance(envelope, contract, id)
        if (conformance.isNotEmpty()) {
            return DeliveryOutcome(false, emptyList(), conformance, 0L)
        }
        val safety = checkPaths(envelope, contract, id)
        if (safety.isNotEmpty()) {
            return DeliveryOutcome(false, emptyList(), safety, 0L)
        }
        val limits = checkLimits(envelope, contract, id)
        if (limits.isNotEmpty()) {
            return DeliveryOutcome(false, emptyList(), limits, 0L)
        }
        val integrity = checkIntegrity(envelope, id)
        if (integrity.isNotEmpty()) {
            return DeliveryOutcome(false, emptyList(), integrity, 0L)
        }
        val validation = checkContent(envelope, contract, id)
        return DeliveryOutcome(
            accepted = validation.none { it.state == DeliveryFileState.FAILED },
            files = validation,
            rejections = validation
                .filter { it.state == DeliveryFileState.FAILED }
                .map { file ->
                    DeliveryRejection(
                        code = DeliveryRejectionCode.REJECTED_VALIDATION_FAILED,
                        component = "validator",
                        operation = "validate",
                        retryable = true,
                        correlationId = id,
                        message = file.message,
                        path = file.path,
                        line = file.line,
                    )
                },
            totalBytes = validation.sumOf { it.sizeBytes },
        )
    }

    /**
     * Stage 2: the envelope belongs to this task.
     */
    private fun checkConformance(
        envelope: Envelope,
        contract: BuildTaskContract,
        id: String,
    ): List<DeliveryRejection> {
        val rejections = mutableListOf<DeliveryRejection>()
        if (envelope.contractVersion != contract.contract.version) {
            rejections += mismatch(
                "The answer quotes the contract version " + envelope.contractVersion +
                    ", but the task was published with the version " + contract.contract.version + ".",
                id,
            )
        }
        if (envelope.contractDigest != contract.digest()) {
            rejections += mismatch(
                "The answer quotes the contract digest " + envelope.contractDigest +
                    ", but the task has the digest " + contract.digest() + ".",
                id,
            )
        }
        if (envelope.taskId != contract.task.taskId) {
            rejections += mismatch(
                "The answer belongs to the task " + envelope.taskId +
                    ", and this task is " + contract.task.taskId + ".",
                id,
            )
        }
        if (envelope.executionId != contract.task.executionId) {
            rejections += mismatch(
                "The answer belongs to the execution " + envelope.executionId +
                    ", and this execution is " + contract.task.executionId + ".",
                id,
            )
        }
        val declared = contract.delivery.requiredArtifacts.associate { it.path to it }
        envelope.files.forEach { file ->
            if (!declared.containsKey(file.path)) {
                rejections += mismatch(
                    "The answer delivers " + file.path + ", which the task does not declare.",
                    id,
                    file.path,
                )
            }
        }
        contract.delivery.requiredArtifacts.filter { it.required }.forEach { deliverable ->
            if (envelope.files.none { it.path == deliverable.path }) {
                rejections += mismatch(
                    "The answer does not deliver " + deliverable.path + ", which the task requires.",
                    id,
                    deliverable.path,
                )
            }
        }
        return rejections
    }

    /**
     * Stage 3: the paths of the files are safe.
     */
    private fun checkPaths(
        envelope: Envelope,
        contract: BuildTaskContract,
        id: String,
    ): List<DeliveryRejection> {
        val rejections = mutableListOf<DeliveryRejection>()
        envelope.files.forEach { file ->
            val unsafe = PathPolicy.rejectionReason(file.path)
            if (unsafe != null) {
                rejections += unsafe(
                    "The path " + file.path + " cannot be used: " + unsafe,
                    id,
                    file.path,
                )
                return@forEach
            }
            if (PathPolicy.isDenied(file.path, contract.policy.deniedPaths)) {
                rejections += unsafe(
                    "The path " + file.path + " lies inside a denied location.",
                    id,
                    file.path,
                )
            } else if (!PathPolicy.isWithinApproved(file.path, contract.policy.approvedWritePaths)) {
                rejections += unsafe(
                    "The path " + file.path + " lies outside the approved write paths.",
                    id,
                    file.path,
                )
            }
        }
        return rejections
    }

    /**
     * Stage 4: the sizes stay inside their caps.
     */
    private fun checkLimits(
        envelope: Envelope,
        contract: BuildTaskContract,
        id: String,
    ): List<DeliveryRejection> {
        val rejections = mutableListOf<DeliveryRejection>()
        val caps = contract.delivery.requiredArtifacts.associate { it.path to it.maxBytes }
        envelope.files.forEach { file ->
            val bytes = file.content.toByteArray(Charsets.UTF_8).size.toLong()
            val cap = caps[file.path]
            if (cap != null && bytes > cap) {
                rejections += tooLarge(
                    "The file " + file.path + " is " + bytes + " bytes and its cap is " + cap + " bytes.",
                    id,
                    file.path,
                )
            }
        }
        val total = envelope.files.sumOf { file -> file.content.toByteArray(Charsets.UTF_8).size.toLong() }
        if (total > contract.delivery.limits.maxTotalBytes) {
            rejections += tooLarge(
                "The delivery is " + total + " bytes and the cap of the delivery is " +
                    contract.delivery.limits.maxTotalBytes + " bytes.",
                id,
            )
        }
        return rejections
    }

    /**
     * Stage 5: the hashes and the sizes that the envelope declares.
     *
     * A hash and a size that the envelope does not declare are computed and recorded,
     * because an agent that can only reply with text cannot compute them (decision D3).
     */
    private fun checkIntegrity(envelope: Envelope, id: String): List<DeliveryRejection> {
        val rejections = mutableListOf<DeliveryRejection>()
        envelope.files.forEach { file ->
            val bytes = file.content.toByteArray(Charsets.UTF_8)
            val digest = sha256Hex(bytes)
            file.sha256?.let { declared ->
                if (!declared.equals(digest, ignoreCase = true)) {
                    rejections += DeliveryRejection(
                        code = DeliveryRejectionCode.REJECTED_HASH_MISMATCH,
                        component = "integrity",
                        operation = "check",
                        retryable = true,
                        correlationId = id,
                        message = "The content of " + file.path + " does not match the digest it declares.",
                        path = file.path,
                    )
                }
            }
            file.sizeBytes?.let { declared ->
                if (declared != bytes.size.toLong()) {
                    rejections += DeliveryRejection(
                        code = DeliveryRejectionCode.REJECTED_HASH_MISMATCH,
                        component = "integrity",
                        operation = "check",
                        retryable = true,
                        correlationId = id,
                        message = "The file " + file.path + " is " + bytes.size +
                            " bytes and it declares " + declared + " bytes.",
                        path = file.path,
                    )
                }
            }
        }
        return rejections
    }

    /**
     * Stage 6: the content of every file passes the validator of its media type.
     *
     * Every file is checked, so that one failing file never hides the others.
     */
    private fun checkContent(
        envelope: Envelope,
        contract: BuildTaskContract,
        id: String,
    ): List<DeliveryFileResult> {
        val validators = contract.delivery.requiredArtifacts.associate { deliverable ->
            deliverable.path to deliverable.validation
        }
        return envelope.files.map { file ->
            val bytes = file.content.toByteArray(Charsets.UTF_8)
            val names = validators[file.path].orEmpty()
            var outcome: com.inscopexlabs.gitana.bbranch.contract.ValidationOutcome? = null
            names.forEach { name ->
                val validator = registry.find(name) ?: return@forEach
                val result = validator.validate(bytes)
                if (!result.passed && (outcome == null || outcome.passed)) {
                    outcome = result
                }
            }
            val result = outcome
            DeliveryFileResult(
                path = file.path,
                state = if (result == null || result.passed) {
                    DeliveryFileState.PASSED
                } else {
                    DeliveryFileState.FAILED
                },
                message = result?.message ?: "The content passed every validator of the file.",
                line = result?.line,
                sha256 = sha256Hex(bytes),
                sizeBytes = bytes.size.toLong(),
                content = file.content,
            )
        }
    }

    private fun mismatch(message: String, id: String, path: String? = null) = DeliveryRejection(
        code = DeliveryRejectionCode.REJECTED_CONTRACT_MISMATCH,
        component = "contract",
        operation = "check",
        retryable = false,
        correlationId = id,
        message = message,
        path = path,
    )

    private fun unsafe(message: String, id: String, path: String) = DeliveryRejection(
        code = DeliveryRejectionCode.REJECTED_PATH_UNSAFE,
        component = "path",
        operation = "check",
        retryable = false,
        correlationId = id,
        message = message,
        path = path,
    )

    private fun tooLarge(message: String, id: String, path: String? = null) = DeliveryRejection(
        code = DeliveryRejectionCode.REJECTED_TOO_LARGE,
        component = "limits",
        operation = "check",
        retryable = false,
        correlationId = id,
        message = message,
        path = path,
    )
}
