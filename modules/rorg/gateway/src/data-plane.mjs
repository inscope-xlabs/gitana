/**
 * RORG Data Plane (`/v1/repo/*` and `/v1/l/{link_token}/*`) — strictly read-only.
 *
 * Implements the exact 9-step authorization order from P1.3 §6:
 *  1. GET / HEAD only (405 otherwise; reject X-HTTP-Method-Override mutation)
 *  2. Plane-appropriate token extraction (no query ?token=, no mixing planes)
 *  3. SHA-256 lookup + constant-time hash verification
 *  4. gatewayId + routeMode match
 *  5. status == ACTIVE and now < expiresAt
 *  6. Private repos verify credential ACTIVE, repo match, and credentialVersion
 *  7. Canonical path / exact baseSha check
 *  8. Per-grant rate limit (60 req/min)
 *  9. Zero-secret audit event + read-only GitHub fetch
 *
 * Snapshots always return `501 SNAPSHOT_DEFERRED` (`D-RORG-03` B, `ADD-RORG-002`).
 */

import { constantTimeEqual, decryptPatEnvelope, sha256Hex } from './crypto.mjs';
import { baseSecurityHeaders, buildAuditEvent, errorResponse, jsonResponse } from './response.mjs';
import { CREDENTIAL_STATUS, ERROR_CODES, GRANT_STATUS, LIMITS } from './types.mjs';
import {
  isDirNavigable,
  isPathAllowed,
  isValidCommitSha,
  normalizeRepoPath,
  parseCanonicalRepo,
  redactLinkTokenInPath,
} from './validation.mjs';
import { ProviderError } from './github-adapter.mjs';

const MUTATING_OVERRIDE_HEADER = 'X-HTTP-Method-Override';

export async function handleDataPlane({
  request,
  url,
  requestId,
  store,
  secrets,
  provider,
  clock,
  routeMode, // 'direct' | 'link'
  subPath,   // e.g. '/info', '/tree', '/file', '/snapshot', '/branches', '/commits/<sha>'
  linkToken = null,
}) {
  const nowMs = clock();
  const gatewayId = secrets.gatewayId;
  const kekBytes = secrets.kekBytes;
  const safePathForLog = redactLinkTokenInPath(url.pathname);

  const audit = async (event) => {
    await store.recordAudit(
      buildAuditEvent({
        nowMs,
        requestId,
        gatewayId,
        routeMode,
        ...event,
      }),
    );
  };

  // --- Step 1: Read-only method enforcement ---
  const method = request.method.toUpperCase();
  const override = request.headers.get(MUTATING_OVERRIDE_HEADER)?.toUpperCase();
  if ((method !== 'GET' && method !== 'HEAD') || (override && override !== 'GET' && override !== 'HEAD')) {
    await audit({ eventType: 'data.method_denied', outcome: 'deny', httpStatus: 405, path: safePathForLog, errorCode: ERROR_CODES.METHOD_NOT_ALLOWED });
    return errorResponse({
      status: 405,
      code: ERROR_CODES.METHOD_NOT_ALLOWED,
      message: 'RORG data plane is strictly read-only (GET/HEAD only).',
      requestId,
      extraHeaders: { Allow: 'GET, HEAD' },
    });
  }

  // --- Step 2: Plane-appropriate token extraction ---
  let rawToken = null;
  if (routeMode === 'direct') {
    if (url.searchParams.has('token') || url.searchParams.has('access_token')) {
      return errorResponse({
        status: 401,
        code: ERROR_CODES.GRANT_INVALID,
        message: 'Grant tokens must be sent in the Authorization header, never in query parameters.',
        requestId,
      });
    }
    const authHeader = request.headers.get('Authorization') ?? '';
    if (!authHeader.startsWith('Bearer ')) {
      await audit({ eventType: 'data.grant_missing', outcome: 'deny', httpStatus: 401, path: safePathForLog, errorCode: ERROR_CODES.GRANT_MISSING });
      return errorResponse({
        status: 401,
        code: ERROR_CODES.GRANT_MISSING,
        message: 'Missing Bearer grant token.',
        requestId,
      });
    }
    rawToken = authHeader.slice('Bearer '.length).trim();
  } else {
    if (request.headers.get('Authorization')) {
      return errorResponse({
        status: 401,
        code: ERROR_CODES.GRANT_INVALID,
        message: 'Do not send Authorization headers on RORG-LINK URLs.',
        requestId,
      });
    }
    rawToken = linkToken?.trim() ?? '';
  }

  if (!rawToken) {
    await audit({ eventType: 'data.grant_missing', outcome: 'deny', httpStatus: 401, path: safePathForLog, errorCode: ERROR_CODES.GRANT_MISSING });
    return errorResponse({
      status: 401,
      code: ERROR_CODES.GRANT_MISSING,
      message: 'Missing grant token.',
      requestId,
    });
  }

  // --- Step 3: SHA-256 lookup + constant-time compare ---
  const tokenHash = await sha256Hex(rawToken);
  const grant = await store.getGrantByTokenHash(tokenHash);
  if (!grant || !constantTimeEqual(grant.tokenHash, tokenHash)) {
    await audit({ eventType: 'data.grant_invalid', outcome: 'deny', httpStatus: 401, path: safePathForLog, errorCode: ERROR_CODES.GRANT_INVALID });
    return errorResponse({
      status: 401,
      code: ERROR_CODES.GRANT_INVALID,
      message: 'Invalid grant token.',
      requestId,
    });
  }

  // --- Step 4: gatewayId + routeMode binding ---
  if (!constantTimeEqual(grant.gatewayId, gatewayId)) {
    await audit({ eventType: 'data.gateway_mismatch', outcome: 'deny', httpStatus: 403, grantId: grant.grantId, path: safePathForLog, errorCode: ERROR_CODES.GRANT_INVALID });
    return errorResponse({ status: 403, code: ERROR_CODES.GRANT_INVALID, message: 'Grant does not belong to this gateway.', requestId });
  }
  if (grant.routeMode !== routeMode) {
    await audit({ eventType: 'data.route_mismatch', outcome: 'deny', httpStatus: 403, grantId: grant.grantId, path: safePathForLog, errorCode: ERROR_CODES.ROUTE_MISMATCH });
    return errorResponse({ status: 403, code: ERROR_CODES.ROUTE_MISMATCH, message: 'Grant token routeMode does not match endpoint.', requestId });
  }
  if (routeMode === 'link' && grant.ttlSeconds > LIMITS.LINK_TTL_MAX_SECONDS) {
    return errorResponse({ status: 403, code: ERROR_CODES.GRANT_EXPIRED, message: 'Link grant exceeds 15-minute maximum TTL.', requestId });
  }

  // --- Step 5: status & expiry ---
  if (grant.status === GRANT_STATUS.REVOKED) {
    await audit({ eventType: 'data.grant_revoked', outcome: 'deny', httpStatus: 403, taskId: grant.taskId, grantId: grant.grantId, canonicalRepoId: grant.canonicalRepoId, errorCode: ERROR_CODES.GRANT_REVOKED });
    return errorResponse({ status: 403, code: ERROR_CODES.GRANT_REVOKED, message: 'Grant has been revoked.', requestId });
  }
  if (grant.status === GRANT_STATUS.SUSPENDED) {
    await audit({ eventType: 'data.grant_suspended', outcome: 'deny', httpStatus: 403, taskId: grant.taskId, grantId: grant.grantId, canonicalRepoId: grant.canonicalRepoId, errorCode: ERROR_CODES.GRANT_SUSPENDED });
    return errorResponse({ status: 403, code: ERROR_CODES.GRANT_SUSPENDED, message: 'Grant is temporarily suspended.', requestId });
  }
  if (grant.status === GRANT_STATUS.EXPIRED || nowMs >= Date.parse(grant.expiresAt)) {
    if (grant.status !== GRANT_STATUS.EXPIRED) {
      await store.saveGrant({ ...grant, status: GRANT_STATUS.EXPIRED });
    }
    await audit({ eventType: 'data.grant_expired', outcome: 'deny', httpStatus: 403, taskId: grant.taskId, grantId: grant.grantId, canonicalRepoId: grant.canonicalRepoId, errorCode: ERROR_CODES.GRANT_EXPIRED });
    return errorResponse({ status: 403, code: ERROR_CODES.GRANT_EXPIRED, message: 'Grant has expired.', requestId });
  }

  // --- Step 6: Private repo credential verification (active + version + repo match) ---
  let pat = null;
  if (grant.visibility === 'private') {
    const cred = grant.credentialId ? await store.getCredential(grant.credentialId) : null;
    if (!cred || cred.status !== CREDENTIAL_STATUS.ACTIVE) {
      await audit({ eventType: 'data.cred_revoked', outcome: 'deny', httpStatus: 403, taskId: grant.taskId, grantId: grant.grantId, credentialId: grant.credentialId, canonicalRepoId: grant.canonicalRepoId, errorCode: ERROR_CODES.GRANT_REVOKED });
      return errorResponse({ status: 403, code: ERROR_CODES.GRANT_REVOKED, message: 'Underlying repository credential is revoked or inactive.', requestId });
    }
    if (cred.expiresAt && nowMs >= Date.parse(cred.expiresAt)) {
      await audit({ eventType: 'data.cred_expired', outcome: 'deny', httpStatus: 403, taskId: grant.taskId, grantId: grant.grantId, credentialId: cred.credentialId, canonicalRepoId: grant.canonicalRepoId, errorCode: ERROR_CODES.GRANT_REVOKED });
      return errorResponse({ status: 403, code: ERROR_CODES.GRANT_REVOKED, message: 'Underlying repository credential has expired.', requestId });
    }
    if (cred.canonicalRepoId !== grant.canonicalRepoId) {
      return errorResponse({ status: 403, code: ERROR_CODES.REPO_MISMATCH, message: 'Credential does not match granted repository.', requestId });
    }
    if (cred.credentialVersion !== grant.credentialVersion) {
      await audit({ eventType: 'data.cred_version_mismatch', outcome: 'deny', httpStatus: 403, taskId: grant.taskId, grantId: grant.grantId, credentialId: cred.credentialId, canonicalRepoId: grant.canonicalRepoId, errorCode: ERROR_CODES.GRANT_REVOKED });
      return errorResponse({ status: 403, code: ERROR_CODES.GRANT_REVOKED, message: 'Credential was rotated; grant is no longer valid.', requestId });
    }
    pat = await decryptPatEnvelope({
      kekBytes,
      kekVersion: cred.kekVersion,
      gatewayId,
      credentialId: cred.credentialId,
      canonicalRepoId: cred.canonicalRepoId,
      wrappedDek: cred.wrappedDek,
      dekIv: cred.dekIv,
      patCiphertext: cred.patCiphertext,
      patIv: cred.patIv,
    });
  }

  // --- Step 8: Per-grant rate limiting (60 req/min) ---
  const rate = await store.checkRateLimit(
    `grant:${grant.grantId}`,
    LIMITS.GRANT_RATE_LIMIT_PER_MIN,
    nowMs,
    LIMITS.RATE_WINDOW_MS,
  );
  if (!rate.allowed) {
    return errorResponse({
      status: 429,
      code: ERROR_CODES.RATE_LIMITED,
      message: 'Grant rate limit exceeded.',
      requestId,
      retryable: true,
      extraHeaders: { 'Retry-After': rate.retryAfterSeconds },
    });
  }

  const repo = parseCanonicalRepo(grant.canonicalRepoId);

  try {
    // /snapshot -> ALWAYS 501 SNAPSHOT_DEFERRED (D-RORG-03 B, ADD-RORG-002)
    if (subPath === '/snapshot') {
      await audit({ eventType: 'data.snapshot_deferred', outcome: 'deny', httpStatus: 501, taskId: grant.taskId, grantId: grant.grantId, canonicalRepoId: grant.canonicalRepoId, baseSha: grant.baseSha, errorCode: ERROR_CODES.SNAPSHOT_DEFERRED });
      return errorResponse({
        status: 501,
        code: ERROR_CODES.SNAPSHOT_DEFERRED,
        message: 'Repository snapshots are deferred in RORG v1 (D-RORG-03). Use /file or /tree.',
        requestId,
      });
    }

    // /info
    if (subPath === '/info') {
      await audit({ eventType: 'data.info.read', outcome: 'allow', httpStatus: 200, taskId: grant.taskId, grantId: grant.grantId, credentialId: grant.credentialId, canonicalRepoId: grant.canonicalRepoId, baseSha: grant.baseSha });
      return maybeHead(
        method,
        jsonResponse(
          {
            canonicalRepoId: grant.canonicalRepoId,
            ref: grant.ref,
            baseSha: grant.baseSha,
            allowedPaths: grant.allowedPaths,
            permissions: grant.permissions,
            expiresAt: grant.expiresAt,
            routeMode: grant.routeMode,
            contentTrust: 'untrusted',
          },
          { requestId, untrustedContent: true },
        ).response,
      );
    }

    // /branches (direct plane only per P1.2 §3.5)
    if (subPath === '/branches' && routeMode === 'direct') {
      const data = await provider.listBranches(repo, { pat });
      await audit({ eventType: 'data.branches.read', outcome: 'allow', httpStatus: 200, taskId: grant.taskId, grantId: grant.grantId, credentialId: grant.credentialId, canonicalRepoId: grant.canonicalRepoId, baseSha: grant.baseSha });
      return maybeHead(
        method,
        jsonResponse(
          { canonicalRepoId: grant.canonicalRepoId, pinnedBaseSha: grant.baseSha, ...data, contentTrust: 'untrusted' },
          { requestId, untrustedContent: true },
        ).response,
      );
    }

    // /commits/{sha} (direct plane only; pinned SHA only per P1.2 §3.5)
    const commitMatch = subPath.match(/^\/commits\/([^/]+)$/);
    if (commitMatch && routeMode === 'direct') {
      const requestedSha = commitMatch[1];
      if (!isValidCommitSha(requestedSha)) {
        return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'Commit SHA must be 40-char lowercase hex.', requestId });
      }
      if (!constantTimeEqual(requestedSha, grant.baseSha)) {
        await audit({ eventType: 'data.sha_mismatch', outcome: 'deny', httpStatus: 403, taskId: grant.taskId, grantId: grant.grantId, canonicalRepoId: grant.canonicalRepoId, baseSha: grant.baseSha, errorCode: ERROR_CODES.SHA_MISMATCH });
        return errorResponse({ status: 403, code: ERROR_CODES.SHA_MISMATCH, message: 'Requested commit SHA differs from the grant baseSha.', requestId });
      }
      const commit = await provider.resolveCommit(repo, grant.baseSha, { pat });
      await audit({ eventType: 'data.commit.read', outcome: 'allow', httpStatus: 200, taskId: grant.taskId, grantId: grant.grantId, credentialId: grant.credentialId, canonicalRepoId: grant.canonicalRepoId, baseSha: grant.baseSha });
      return maybeHead(
        method,
        jsonResponse(
          { canonicalRepoId: grant.canonicalRepoId, baseSha: grant.baseSha, ...commit, contentTrust: 'untrusted' },
          { requestId, untrustedContent: true },
        ).response,
      );
    }

    // /tree?path=&cursor=&limit=
    if (subPath === '/tree') {
      const rawPath = url.searchParams.get('path') ?? '';
      const norm = normalizeRepoPath(rawPath, { allowEmpty: true });
      if (!norm.ok) {
        return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: norm.reason, requestId });
      }
      if (!isDirNavigable(norm.path, grant.allowedPaths)) {
        await audit({ eventType: 'data.tree.denied', outcome: 'deny', httpStatus: 403, taskId: grant.taskId, grantId: grant.grantId, canonicalRepoId: grant.canonicalRepoId, baseSha: grant.baseSha, path: norm.path, errorCode: ERROR_CODES.PATH_FORBIDDEN });
        return errorResponse({ status: 403, code: ERROR_CODES.PATH_FORBIDDEN, message: 'Requested directory is outside grant allowedPaths.', requestId });
      }

      const rawEntries = await provider.listDirectory(repo, norm.path, grant.baseSha, { pat });
      // Filter entries strictly so sibling names outside allowedPaths are never leaked (P1.2 §4.4).
      const permitted = rawEntries.filter((e) =>
        isPathAllowed(e.path, grant.allowedPaths) ||
        (e.type === 'dir' && isDirNavigable(e.path, grant.allowedPaths)),
      );

      const limitParam = Number(url.searchParams.get('limit') ?? String(LIMITS.TREE_DEFAULT_LIMIT));
      const limit = Math.min(Math.max(1, Number.isFinite(limitParam) ? Math.floor(limitParam) : LIMITS.TREE_DEFAULT_LIMIT), LIMITS.TREE_MAX_LIMIT);
      const offsetParam = Number(url.searchParams.get('cursor') ?? '0');
      const offset = Number.isInteger(offsetParam) && offsetParam >= 0 ? offsetParam : 0;
      const slice = permitted.slice(offset, offset + limit);
      const nextCursor = offset + slice.length < permitted.length ? String(offset + slice.length) : null;

      await audit({ eventType: 'data.tree.read', outcome: 'allow', httpStatus: 200, taskId: grant.taskId, grantId: grant.grantId, credentialId: grant.credentialId, canonicalRepoId: grant.canonicalRepoId, baseSha: grant.baseSha, path: norm.path });
      return maybeHead(
        method,
        jsonResponse(
          {
            canonicalRepoId: grant.canonicalRepoId,
            baseSha: grant.baseSha,
            path: norm.path,
            entries: slice,
            nextCursor,
            truncated: nextCursor !== null,
            contentTrust: 'untrusted',
          },
          { requestId, untrustedContent: true },
        ).response,
      );
    }

    // /file?path=<canonical>&format=json|raw
    if (subPath === '/file') {
      const rawPath = url.searchParams.get('path') ?? '';
      const norm = normalizeRepoPath(rawPath, { allowEmpty: false });
      if (!norm.ok) {
        return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: norm.reason, requestId });
      }
      if (!isPathAllowed(norm.path, grant.allowedPaths)) {
        await audit({ eventType: 'data.file.denied', outcome: 'deny', httpStatus: 403, taskId: grant.taskId, grantId: grant.grantId, canonicalRepoId: grant.canonicalRepoId, baseSha: grant.baseSha, path: norm.path, errorCode: ERROR_CODES.PATH_FORBIDDEN });
        return errorResponse({ status: 403, code: ERROR_CODES.PATH_FORBIDDEN, message: 'Requested path is outside the grant\'s permitted scope.', requestId });
      }

      const format = url.searchParams.get('format') ?? 'json';
      if (format !== 'json' && format !== 'raw') {
        return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'format must be "json" or "raw".', requestId });
      }

      if (format === 'raw') {
        const streamed = await provider.getFileRawStream(repo, norm.path, grant.baseSha, { pat });
        await audit({ eventType: 'data.file.read', outcome: 'allow', httpStatus: 200, taskId: grant.taskId, grantId: grant.grantId, credentialId: grant.credentialId, canonicalRepoId: grant.canonicalRepoId, baseSha: grant.baseSha, path: norm.path });
        return bytesResponse(method, requestId, grant.baseSha, streamed.blobSha, streamed.body, streamed.sizeBytes);
      }

      const fileJson = await provider.getFileJson(repo, norm.path, grant.baseSha, { pat });
      await audit({ eventType: 'data.file.read', outcome: 'allow', httpStatus: 200, taskId: grant.taskId, grantId: grant.grantId, credentialId: grant.credentialId, canonicalRepoId: grant.canonicalRepoId, baseSha: grant.baseSha, path: norm.path });
      if (fileJson.binary) {
        return bytesResponse(method, requestId, grant.baseSha, fileJson.blobSha, fileJson.bytes, fileJson.bytes.byteLength);
      }
      return maybeHead(method, jsonResponse(fileJson, { requestId, untrustedContent: true }).response);
    }

    return errorResponse({ status: 404, code: ERROR_CODES.NOT_FOUND, message: 'Unknown data-plane endpoint.', requestId });
  } catch (err) {
    if (err instanceof ProviderError) {
      return errorResponse({
        status: err.status,
        code: err.code,
        message: err.message,
        requestId,
        retryable: err.retryable,
        extraHeaders: err.retryAfter ? { 'Retry-After': err.retryAfter } : {},
      });
    }
    return errorResponse({ status: 502, code: ERROR_CODES.UPSTREAM_ERROR, message: 'Upstream repository error.', requestId });
  }
}

function bytesResponse(method, requestId, baseSha, blobSha, body, sizeBytes) {
  const headers = baseSecurityHeaders(requestId, { untrustedContent: true });
  headers.set('Content-Type', 'application/octet-stream');
  headers.set('Content-Disposition', 'attachment');
  headers.set('X-RORG-Base-SHA', baseSha);
  headers.set('X-RORG-Blob-SHA', blobSha);
  if (sizeBytes !== null) headers.set('Content-Length', String(sizeBytes));
  return new Response(method === 'HEAD' ? null : body, { status: 200, headers });
}

function maybeHead(method, response) {
  if (method !== 'HEAD') return response;
  return new Response(null, { status: response.status, headers: response.headers });
}
