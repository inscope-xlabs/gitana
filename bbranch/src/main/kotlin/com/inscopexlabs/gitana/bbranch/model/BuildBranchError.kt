package com.inscopexlabs.gitana.bbranch.model

/**
 * The failure of one Build Branch operation.
 *
 * The error model of the specification (section 15.2) asks for a stable machine readable
 * code, the component, the operation, a retryability classification, a correlation id and a
 * safe human readable explanation. Secrets and raw credentials are excluded by construction:
 * a failure only ever carries a code and a message that the code chose to publish.
 */
data class BuildBranchFailure(
    val code: BuildBranchErrorCode,
    val component: String,
    val operation: String,
    val retryable: Boolean,
    val correlationId: String,
    val message: String,
)

/**
 * The stable codes of the Build Branch error model.
 *
 * The names are part of the contract with the operator interface and MUST NOT change meaning.
 */
enum class BuildBranchErrorCode {
    /** The operator input was rejected before anything was sent to the provider. */
    INVALID_INPUT,

    /** The provider answered with a failure status. */
    PROVIDER_ERROR,

    /** The provider could not be reached. */
    NETWORK_ERROR,

    /** The provider answered, but the answer did not have the expected shape. */
    UNEXPECTED_RESPONSE,

    /** The task branch does not exist any more. */
    BRANCH_MISSING,

    /** A file was found outside the permitted output directory, or its path is unsafe. */
    PATH_NOT_PERMITTED,

    /** A file was larger than the size limit of the POC. */
    FILE_TOO_LARGE,

    /** The collected bytes did not match the size the provider reported. */
    INTEGRITY_MISMATCH,

    /** The operator asked for something that the current lifecycle position forbids. */
    INVALID_STATE,

    /** The task could not be stored on the device. */
    LOCAL_STORAGE_ERROR,
}
