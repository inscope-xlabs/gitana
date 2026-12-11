package com.inscopexlabs.gitana.gitbridge.core.audit

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink

/**
 * The pipeline's [AuditSink], backed by the one [AuditEmitter] (plan task F2).
 *
 * Standard 1 – Stage 1: writes the event of a successful dispatch and reports whether audit storage
 *                       can take an event now.
 * Standard 1 – Stage 2: shares the emitter, and so the validating sink and the Room sink, with
 *                       [BridgeService] and the bootstrapper. There is one audit path.
 * Standard 1 – Stage 3: a failure is not swallowed. The pipeline turns a failed write after a
 *                       mutating dispatch into `OUTCOME_UNKNOWN`, so the request is never retried
 *                       as if nothing had happened, and refuses a mutating request before dispatch
 *                       when storage is known to be unavailable.
 * Standard 2 – Stage 4: all calls suspend cleanly in the caller's scope and rethrow cancellation.
 * Standard 2 – Stage 5: wraps an injected [AuditEmitter] with no hidden dependencies.
 */
class PipelineAuditSink(private val emitter: AuditEmitter) : AuditSink {

    override suspend fun record(request: RequestEnvelope, result: ToolResult) =
        record(request, result, null)

    override suspend fun record(request: RequestEnvelope, result: ToolResult, canonicalPath: String?) =
        emitter.recordOrThrow(request, RequestState.SUCCEEDED, result, null, canonicalPath)

    override suspend fun ensureAvailable() = emitter.probe()
}
