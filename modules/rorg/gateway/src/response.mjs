/**
 * Standard response builders, security headers, and zero-secret audit helpers.
 *
 * Enforces P1.2 §1 headers and P1.2 §5 error envelope on every response.
 */

import { PROHIBITED_AUDIT_KEYS } from './types.mjs';
import { redactLinkTokenInPath } from './validation.mjs';

export function baseSecurityHeaders(requestId, { untrustedContent = false } = {}) {
  const headers = new Headers({
    'Cache-Control': 'no-store',
    'Referrer-Policy': 'no-referrer',
    'X-Content-Type-Options': 'nosniff',
    'X-RORG-Request-Id': requestId,
  });
  if (untrustedContent) {
    headers.set('X-RORG-Content-Trust', 'untrusted');
  }
  return headers;
}

export function jsonResponse(body, {
  status = 200,
  requestId,
  untrustedContent = false,
  extraHeaders = {},
} = {}) {
  const payload = JSON.stringify(body);
  const headers = baseSecurityHeaders(requestId, { untrustedContent });
  headers.set('Content-Type', 'application/json; charset=utf-8');
  for (const [k, v] of Object.entries(extraHeaders)) {
    if (v !== undefined && v !== null) headers.set(k, String(v));
  }
  return {
    rawBody: payload,
    response: new Response(payload, { status, headers }),
  };
}

export function errorResponse({
  status,
  code,
  message,
  requestId,
  retryable = false,
  details = {},
  extraHeaders = {},
}) {
  return jsonResponse(
    {
      error: {
        code,
        message,
        requestId,
        retryable,
        details: sanitizeDetails(details),
      },
    },
    { status, requestId, extraHeaders },
  ).response;
}

function sanitizeDetails(details) {
  if (!details || typeof details !== 'object' || Array.isArray(details)) return {};
  const clean = {};
  for (const [k, v] of Object.entries(details)) {
    if (PROHIBITED_AUDIT_KEYS.has(k)) continue;
    clean[k] = v;
  }
  return clean;
}

/**
 * Emit a structured zero-secret audit event conforming to P1.3 §7.
 */
export function buildAuditEvent({
  nowMs,
  requestId,
  gatewayId,
  eventType,
  outcome,
  httpStatus,
  taskId = null,
  grantId = null,
  credentialId = null,
  canonicalRepoId = null,
  baseSha = null,
  path = null,
  routeMode = null,
  errorCode = null,
}) {
  return {
    timestamp: new Date(nowMs).toISOString(),
    requestId,
    gatewayId,
    eventType,
    outcome,
    httpStatus,
    taskId,
    grantId,
    credentialId,
    canonicalRepoId,
    baseSha,
    path: path ? redactLinkTokenInPath(path) : null,
    routeMode,
    errorCode,
  };
}
