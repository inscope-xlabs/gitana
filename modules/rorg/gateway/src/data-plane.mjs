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
import { clampInt, pageText, tidyPath, usageText } from './data-plane-text.mjs';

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
    // Fetch tools may add their own headers. The link token is the only
    // credential on this plane; an Authorization header is ignored.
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
    return errorResponse({ status: 403, code: ERROR_CODES.GRANT_EXPIRED, message: 'Link grant exceeds the maximum TTL.', requestId });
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

  // Base that agents can open as-is. Link URLs go only to the holder of the link.
  const base = routeMode === 'link' ? `${url.origin}/v1/l/${rawToken}` : `${url.origin}/v1/repo`;
  const urlFor = (endpoint, params = {}) => {
    const query = Object.entries(params)
      .filter(([, v]) => v !== undefined && v !== null && v !== '')
      .map(([k, v]) => `${k}=${encodeURIComponent(v).replace(/%2F/g, '/')}`)
      .join('&');
    return `${base}/${endpoint}${query ? `?${query}` : ''}`;
  };
  // Some fetch tools hide the body of a non-2xx response. `soft_errors=1`
  // returns the same error envelope with HTTP 200 so the agent can read it.
  const softErrors = url.searchParams.get('soft_errors') === '1';
  const carried = softErrors ? { soft_errors: '1' } : {};
  const fail = ({ status, code, message, retryable = false, hint, extraHeaders }) =>
    errorResponse({
      status: softErrors ? 200 : status,
      code,
      message,
      requestId,
      retryable,
      details: { httpStatus: status, ...(hint ? { hint } : {}) },
      extraHeaders,
    });
  const scope = {
    taskId: grant.taskId,
    grantId: grant.grantId,
    credentialId: grant.credentialId,
    canonicalRepoId: grant.canonicalRepoId,
    baseSha: grant.baseSha,
  };

  async function serveTree(dirPath) {
    if (!isDirNavigable(dirPath, grant.allowedPaths)) {
      await audit({ ...scope, eventType: 'data.tree.denied', outcome: 'deny', httpStatus: 403, path: dirPath, errorCode: ERROR_CODES.PATH_FORBIDDEN });
      return fail({ status: 403, code: ERROR_CODES.PATH_FORBIDDEN, message: 'Requested directory is outside grant allowedPaths.', hint: `Readable paths: ${grant.allowedPaths.join(', ')}` });
    }

    const rawEntries = await provider.listDirectory(repo, dirPath, grant.baseSha, { pat });
    // Filter entries strictly so sibling names outside allowedPaths are never leaked (P1.2 §4.4).
    const permitted = rawEntries.filter((e) =>
      isPathAllowed(e.path, grant.allowedPaths) ||
      (e.type === 'dir' && isDirNavigable(e.path, grant.allowedPaths)),
    );

    const defaultLimit = routeMode === 'link' ? LIMITS.TREE_MAX_LIMIT : LIMITS.TREE_DEFAULT_LIMIT;
    const limit = clampInt(url.searchParams.get('limit'), defaultLimit, 1, LIMITS.TREE_MAX_LIMIT);
    const offset = clampInt(url.searchParams.get('cursor'), 0, 0, Number.MAX_SAFE_INTEGER);
    const slice = permitted.slice(offset, offset + limit);
    const nextCursor = offset + slice.length < permitted.length ? String(offset + slice.length) : null;

    await audit({ ...scope, eventType: 'data.tree.read', outcome: 'allow', httpStatus: 200, path: dirPath });
    return jsonResponse(
      {
        canonicalRepoId: grant.canonicalRepoId,
        baseSha: grant.baseSha,
        type: 'directory',
        path: dirPath,
        entries: slice,
        nextCursor,
        truncated: nextCursor !== null,
        next: nextCursor === null ? null : urlFor('tree', { path: dirPath, cursor: nextCursor, limit, ...carried }),
        contentTrust: 'untrusted',
      },
      { requestId, untrustedContent: true },
    ).response;
  }

  async function serveFile(filePath) {
    const format = url.searchParams.get('format') ?? 'json';
    if (!['json', 'raw', 'text'].includes(format)) {
      return fail({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'format must be "json", "text" or "raw".' });
    }

    if (format === 'raw') {
      const streamed = await provider.getFileRawStream(repo, filePath, grant.baseSha, { pat });
      await audit({ ...scope, eventType: 'data.file.read', outcome: 'allow', httpStatus: 200, path: filePath });
      return bytesResponse(method, requestId, grant.baseSha, streamed.blobSha, streamed.body, streamed.sizeBytes);
    }

    // Link reads are paged by default; direct reads only when asked.
    const maxParam = url.searchParams.get('max_chars');
    const paged = maxParam !== 'all' && (routeMode === 'link' || format === 'text'
      || ['max_chars', 'offset', 'start_line'].some((p) => url.searchParams.has(p)));
    const fileJson = await provider.getFileJson(repo, filePath, grant.baseSha, {
      pat,
      maxBytes: paged ? LIMITS.MAX_FILE_RAW_BYTES : LIMITS.MAX_FILE_JSON_BYTES,
    });
    await audit({ ...scope, eventType: 'data.file.read', outcome: 'allow', httpStatus: 200, path: filePath });
    if (fileJson.binary) {
      return bytesResponse(method, requestId, grant.baseSha, fileJson.blobSha, fileJson.bytes, fileJson.bytes.byteLength);
    }
    if (!paged) return jsonResponse(fileJson, { requestId, untrustedContent: true }).response;

    const maxChars = clampInt(maxParam, LIMITS.PAGE_DEFAULT_CHARS, LIMITS.PAGE_MIN_CHARS, LIMITS.PAGE_MAX_CHARS);
    const page = pageText(fileJson.content, {
      maxChars,
      offset: url.searchParams.get('offset'),
      startLine: url.searchParams.get('start_line'),
    });
    const next = page.nextOffset === null ? null : urlFor('file', {
      path: filePath,
      offset: page.nextOffset,
      max_chars: maxParam === null ? null : maxChars,
      format: format === 'json' ? null : format,
      ...carried,
    });

    if (format === 'text') {
      const headers = baseSecurityHeaders(requestId, { untrustedContent: true });
      headers.set('Content-Type', 'text/plain; charset=utf-8');
      const banner = `[RORG ${filePath} | lines ${page.startLine}-${page.endLine} of ${page.totalLines} | ${next ? `NEXT: ${next}` : 'END OF FILE'}]`;
      return new Response(`${banner}\n${page.content}`, { status: 200, headers });
    }
    return jsonResponse({ ...fileJson, ...page, truncated: next !== null, next }, { requestId, untrustedContent: true }).response;
  }

  try {
    // /snapshot -> ALWAYS 501 SNAPSHOT_DEFERRED (D-RORG-03 B, ADD-RORG-002)
    if (subPath === '/snapshot') {
      await audit({ ...scope, eventType: 'data.snapshot_deferred', outcome: 'deny', httpStatus: 501, errorCode: ERROR_CODES.SNAPSHOT_DEFERRED });
      return maybeHead(method, fail({ status: 501, code: ERROR_CODES.SNAPSHOT_DEFERRED, message: 'Repository snapshots are deferred in RORG v1 (D-RORG-03). Use /file or /tree.' }));
    }

    // Usage page: the link itself, or /help
    if (subPath === '/' || subPath === '/help') {
      await audit({ ...scope, eventType: 'data.help.read', outcome: 'allow', httpStatus: 200 });
      const headers = baseSecurityHeaders(requestId);
      headers.set('Content-Type', 'text/plain; charset=utf-8');
      return maybeHead(method, new Response(usageText({ grant, routeMode, urlFor }), { status: 200, headers }));
    }

    // /info
    if (subPath === '/info') {
      await audit({ ...scope, eventType: 'data.info.read', outcome: 'allow', httpStatus: 200 });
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
            help: urlFor('help'),
            contentTrust: 'untrusted',
          },
          { requestId, untrustedContent: true },
        ).response,
      );
    }

    // /branches (direct plane only per P1.2 §3.5)
    if (subPath === '/branches' && routeMode === 'direct') {
      const data = await provider.listBranches(repo, { pat });
      await audit({ ...scope, eventType: 'data.branches.read', outcome: 'allow', httpStatus: 200 });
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
        return fail({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'Commit SHA must be 40-char lowercase hex.' });
      }
      if (!constantTimeEqual(requestedSha, grant.baseSha)) {
        await audit({ ...scope, eventType: 'data.sha_mismatch', outcome: 'deny', httpStatus: 403, errorCode: ERROR_CODES.SHA_MISMATCH });
        return fail({ status: 403, code: ERROR_CODES.SHA_MISMATCH, message: 'Requested commit SHA differs from the grant baseSha.' });
      }
      const commit = await provider.resolveCommit(repo, grant.baseSha, { pat });
      await audit({ ...scope, eventType: 'data.commit.read', outcome: 'allow', httpStatus: 200 });
      return maybeHead(
        method,
        jsonResponse(
          { canonicalRepoId: grant.canonicalRepoId, baseSha: grant.baseSha, ...commit, contentTrust: 'untrusted' },
          { requestId, untrustedContent: true },
        ).response,
      );
    }

    // /tree?path=&cursor=&limit=  and  /file?path=&format=&offset=&start_line=&max_chars=
    if (subPath === '/tree' || subPath === '/file') {
      const isTree = subPath === '/tree';
      const norm = normalizeRepoPath(tidyPath(url.searchParams.get('path') ?? ''), { allowEmpty: isTree });
      if (!norm.ok) {
        return maybeHead(method, fail({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: norm.reason, hint: `See ${urlFor('help')}` }));
      }
      if (isTree) return maybeHead(method, await serveTree(norm.path));

      if (!isPathAllowed(norm.path, grant.allowedPaths)) {
        await audit({ ...scope, eventType: 'data.file.denied', outcome: 'deny', httpStatus: 403, path: norm.path, errorCode: ERROR_CODES.PATH_FORBIDDEN });
        return maybeHead(method, fail({ status: 403, code: ERROR_CODES.PATH_FORBIDDEN, message: 'Requested path is outside the grant\'s permitted scope.', hint: `Readable paths: ${grant.allowedPaths.join(', ')}` }));
      }
      try {
        return maybeHead(method, await serveFile(norm.path));
      } catch (err) {
        // A folder opened as a file: a link reader gets the listing it wanted.
        if (err?.isDirectory && routeMode === 'link') return maybeHead(method, await serveTree(norm.path));
        throw err;
      }
    }

    return maybeHead(method, fail({ status: 404, code: ERROR_CODES.NOT_FOUND, message: 'Unknown data-plane endpoint.', hint: `See ${urlFor('help')}` }));
  } catch (err) {
    const known = err instanceof ProviderError;
    const status = known ? err.status : 502;
    const code = known ? err.code : ERROR_CODES.UPSTREAM_ERROR;
    await audit({ ...scope, eventType: 'data.upstream_error', outcome: 'deny', httpStatus: status, errorCode: code });
    return maybeHead(method, fail({
      status,
      code,
      message: known ? err.message : 'Upstream repository error.',
      retryable: known ? err.retryable : true,
      extraHeaders: known && err.retryAfter ? { 'Retry-After': err.retryAfter } : {},
    }));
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
