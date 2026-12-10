// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/application/GitHostDispatcher.kt
package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeException
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.core.ports.GitHostPort

/**
 * Joins the pipeline's dispatch step to the GitHub adapter (plan task F1).
 *
 * Standard 1 – Stage 1: [dispatch] hands the request to the [GitHostPort] and returns its result.
 * Standard 1 – Stage 2: the host is injected, so core depends on no GitHub type and the join is
 *                       tested with a fake host.
 * Standard 1 – Stage 3: a request whose operation names a path but arrives without a canonical
 *                       path is refused before any GitHub call. Failures and cancellation from
 *                       the host propagate unchanged, so the pipeline still maps a lost
 *                       acknowledgement to `OUTCOME_UNKNOWN` (RTB-43, RTB-44).
 *
 * The pipeline canonicalizes a path once (`RTB-49`) and checks policy against that result. This
 * join sends the same canonical path to GitHub, so the path that was checked is the path that is
 * operated on. The raw path the agent supplied never reaches the host for `read_file`,
 * `write_file` or `delete_file`.
 *
 * Standard 2 – Stage 4: Stateless suspending delegate executing solely in its caller's coroutine
 *                       scope, launching no background jobs and rethrowing cancellation intact.
 * Standard 2 – Stage 5: [GitHostPort] is constructor-injected, with both `dispatch` overloads
 *                       (including bounded `deadlineMillis`) covered by unit tests
 *                       (`GitHostDispatcherF1Test`).
 */
class GitHostDispatcher(
    private val host: GitHostPort,
) : GitHubAdapter {

    override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult =
        host.execute(withCanonicalPath(request, canonicalPath))

    override suspend fun dispatch(
        request: RequestEnvelope,
        canonicalPath: String?,
        deadlineMillis: Long,
    ): ToolResult = host.execute(withCanonicalPath(request, canonicalPath), deadlineMillis)

    private fun withCanonicalPath(request: RequestEnvelope, canonicalPath: String?): RequestEnvelope =
        when (val args = request.arguments) {
            is ReadFileArgs -> request.copy(arguments = args.copy(path = canonicalOrRefuse(canonicalPath)))
            is WriteFileArgs -> request.copy(arguments = args.copy(path = canonicalOrRefuse(canonicalPath)))
            is DeleteFileArgs -> request.copy(arguments = args.copy(path = canonicalOrRefuse(canonicalPath)))
            else -> request
        }

    /** A path operation without a canonical path was not canonicalized, so it fails closed. */
    private fun canonicalOrRefuse(canonicalPath: String?): String =
        canonicalPath ?: throw BridgeException(
            BridgeError(
                code = ErrorCode.VALIDATION_FAILED,
                category = ErrorCategory.VALIDATION,
                httpStatus = 400,
                retryable = false,
                executionState = ExecutionState.NOT_STARTED,
                message = "The request path was not canonicalized, so it was not sent to GitHub.",
            ),
        )
}
