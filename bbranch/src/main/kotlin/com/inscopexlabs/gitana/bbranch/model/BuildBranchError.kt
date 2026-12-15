package com.inscopexlabs.gitana.bbranch.model

/**
 * The failure of one Build Branch operation.
 *
 * The error model of the specification (section 15.2) asks for a stable machine readable
 * code, the component, the operation, a retryability classification, a correlation id and a
 * safe human readable explanation. Secrets and raw credentials are excluded by construction:
 * a failure only ever carries a code and a message that the code chose to publish.
 *
 * @property code the stable machine readable code.
 * @property component the component that failed.
 * @property operation the operation that failed.
 * @property retryable true when repeating the operation is safe and may succeed.
 * @property correlationId the id that ties the failure to the operation.
 * @property message the safe human readable explanation.
 */
data class BuildBranchFailure(
    val code: BuildBranchErrorCode,
    val component: String,
    val operation: String,
    val retryable: Boolean,
    val correlationId: String,
    val message: String,
) {
    companion object {

        /** The component that owns every failure of this module. */
        const val COMPONENT: String = "bbranch"

        /** The operator input was rejected before anything was sent to the provider. */
        fun invalidInput(operation: String, message: String, correlationId: String): BuildBranchFailure =
            BuildBranchFailure(
                BuildBranchErrorCode.INVALID_INPUT,
                COMPONENT,
                operation,
                false,
                correlationId,
                message,
            )

        /** The provider rejected the GitHub credential (for example HTTP 401). */
        fun authenticationError(
            operation: String,
            message: String,
            correlationId: String,
        ): BuildBranchFailure =
            BuildBranchFailure(
                BuildBranchErrorCode.AUTHENTICATION_FAILED,
                COMPONENT,
                operation,
                false,
                correlationId,
                message,
            )

        /**
         * The provider answered with a failure status.
         *
         * @param retryable true when repeating the request can succeed, which is the case for
         * a server fault and for a rate limit, but not for a rejected request.
         */
        fun providerError(
            operation: String,
            message: String,
            correlationId: String,
            retryable: Boolean = true,
        ): BuildBranchFailure =
            BuildBranchFailure(
                BuildBranchErrorCode.PROVIDER_ERROR,
                COMPONENT,
                operation,
                retryable,
                correlationId,
                message,
            )

        /** The provider could not be reached. */
        fun networkError(operation: String, message: String, correlationId: String): BuildBranchFailure =
            BuildBranchFailure(
                BuildBranchErrorCode.NETWORK_ERROR,
                COMPONENT,
                operation,
                true,
                correlationId,
                message,
            )

        /** The provider answered, but the answer did not have the expected shape. */
        fun unexpectedResponse(operation: String, message: String, correlationId: String): BuildBranchFailure =
            BuildBranchFailure(
                BuildBranchErrorCode.UNEXPECTED_RESPONSE,
                COMPONENT,
                operation,
                true,
                correlationId,
                message,
            )

        /** The task branch does not exist any more. */
        fun branchMissing(operation: String, message: String, correlationId: String): BuildBranchFailure =
            BuildBranchFailure(
                BuildBranchErrorCode.BRANCH_MISSING,
                COMPONENT,
                operation,
                false,
                correlationId,
                message,
            )

        /** A file was found outside the permitted output directory, or its path is unsafe. */
        fun pathNotPermitted(operation: String, message: String, correlationId: String): BuildBranchFailure =
            BuildBranchFailure(
                BuildBranchErrorCode.PATH_NOT_PERMITTED,
                COMPONENT,
                operation,
                false,
                correlationId,
                message,
            )

        /** A file was larger than the size limit of the POC. */
        fun fileTooLarge(operation: String, message: String, correlationId: String): BuildBranchFailure =
            BuildBranchFailure(
                BuildBranchErrorCode.FILE_TOO_LARGE,
                COMPONENT,
                operation,
                false,
                correlationId,
                message,
            )

        /** The collected bytes did not match the size the provider reported. */
        fun integrityMismatch(operation: String, message: String, correlationId: String): BuildBranchFailure =
            BuildBranchFailure(
                BuildBranchErrorCode.INTEGRITY_MISMATCH,
                COMPONENT,
                operation,
                true,
                correlationId,
                message,
            )

        /** The operator asked for something that the current lifecycle position forbids. */
        fun invalidState(operation: String, message: String, correlationId: String): BuildBranchFailure =
            BuildBranchFailure(
                BuildBranchErrorCode.INVALID_STATE,
                COMPONENT,
                operation,
                false,
                correlationId,
                message,
            )

        /** The task could not be stored on the device. */
        fun localStorageError(operation: String, message: String, correlationId: String): BuildBranchFailure =
            BuildBranchFailure(
                BuildBranchErrorCode.LOCAL_STORAGE_ERROR,
                COMPONENT,
                operation,
                true,
                correlationId,
                message,
            )
    }
}

/**
 * The stable codes of the Build Branch error model.
 *
 * The names are part of the contract with the operator interface and MUST NOT change meaning.
 */
enum class BuildBranchErrorCode {
    /** The operator input was rejected before anything was sent to the provider. */
    INVALID_INPUT,

    /** The provider rejected the GitHub credential (for example HTTP 401). */
    AUTHENTICATION_FAILED,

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
