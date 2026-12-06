package com.inscopexlabs.gitana.bbranch.delivery

/**
 * The stable codes of the refusals of a delivery.
 *
 * The codes are part of the contract with the operator interface and MUST NOT change
 * meaning (addendum, stage 4: the error model of spec v3, section 15.2).
 */
enum class DeliveryRejectionCode {

    /** The envelope is not a readable envelope. */
    REJECTED_MALFORMED,

    /** The envelope does not belong to this task. */
    REJECTED_CONTRACT_MISMATCH,

    /** A path of the envelope is unsafe, denied or outside the approved write paths. */
    REJECTED_PATH_UNSAFE,

    /** A file is larger than its cap, or the delivery is larger than the total cap. */
    REJECTED_TOO_LARGE,

    /** The bytes of a file do not match the hash or the size that the envelope declared. */
    REJECTED_HASH_MISMATCH,

    /** The content of a file does not pass its validator. */
    REJECTED_VALIDATION_FAILED,
}

/**
 * One refusal of a delivery.
 *
 * @property code the stable code of the refusal.
 * @property component the part of the delivery that refused.
 * @property operation the operation that refused.
 * @property retryable true when the same delivery may be sent again unchanged.
 * @property correlationId the identity of this check.
 * @property message what is wrong, in plain language.
 * @property path the path of the file that was refused, when the refusal belongs to one file.
 * @property line the line that carries the problem, when it is known.
 */
data class DeliveryRejection(
    val code: DeliveryRejectionCode,
    val component: String,
    val operation: String,
    val retryable: Boolean,
    val correlationId: String,
    val message: String,
    val path: String? = null,
    val line: Int? = null,
)

/**
 * The state of one file of a delivery.
 */
enum class DeliveryFileState {

    /** The file is there and it passed its validator. */
    PASSED,

    /** The file is there and it did not pass its validator. */
    FAILED,

    /** The file was declared and it is not in the delivery. */
    MISSING,

    /** The file is in the delivery and it was not declared. */
    UNEXPECTED,
}

/**
 * The result of the check of one file of a delivery.
 *
 * @property path the repository relative path of the file.
 * @property state the state of the file.
 * @property message the reason of the state, in plain language.
 * @property line the line that carries the problem, when it is known.
 * @property sha256 the digest of the bytes that arrived.
 * @property sizeBytes the number of bytes that arrived.
 * @property content the content of the file.
 */
data class DeliveryFileResult(
    val path: String,
    val state: DeliveryFileState,
    val message: String,
    val line: Int? = null,
    val sha256: String,
    val sizeBytes: Long,
    val content: String,
)

/**
 * The result of the check of a whole delivery.
 *
 * @property accepted true when the delivery may be committed.
 * @property files the result of every file, one row per file.
 * @property rejections the refusals, in the order they were found.
 * @property totalBytes the number of bytes that arrived.
 */
data class DeliveryOutcome(
    val accepted: Boolean,
    val files: List<DeliveryFileResult>,
    val rejections: List<DeliveryRejection>,
    val totalBytes: Long,
) {
    /** The files that failed their validator. */
    val failed: List<DeliveryFileResult> get() = files.filter { it.state == DeliveryFileState.FAILED }

    /** The files that were declared but did not arrive. */
    val missing: List<DeliveryFileResult> get() = files.filter { it.state == DeliveryFileState.MISSING }

    /** The files that arrived but were not declared. */
    val unexpected: List<DeliveryFileResult> get() = files.filter { it.state == DeliveryFileState.UNEXPECTED }
}
