/**
 * RORG Control Plane (`/v1/admin/*`) — registration, credential provisioning,
 * repository pre-grant metadata resolution, and task grant lifecycle.
 *
 * Strictly enforces:
 *  - P1.2 §2.1 HMAC-SHA256 authentication, ±300 s skew, 10-min nonce replay cache
 *  - P1.2 §2.2 Signed 201 response to `/v1/admin/register`
 *  - P1.3 §3.1 Envelope encryption with RORG_KEK_V1 + AAD
 *  - P1.3 §3.2 transferId idempotency, 409 CREDENTIAL_EXISTS, credentialVersion bump on PUT
 *  - P1.3 §4   Fail-closed PAT gate (`D-RORG-10`, `RIR-006`)
 *  - P1.3 §5   No agentIdentity binding (`D-RORG-07`), <=900 s link TTL (`D-RORG-12`)
 */

import {
  base64UrlToBytes,
  buildControlSignatureString,
  constantTimeEqual,
  createUuid,
  decryptPatEnvelope,
  encryptPatEnvelope,
  hmacSha256Hex,
  randomBase64Url,
  sha256Hex,
  signRegistrationResponse,
  unwrapControlKey,
  wrapControlKey,
} from './crypto.mjs';
import { buildAuditEvent, errorResponse, jsonResponse } from './response.mjs';
import { CREDENTIAL_STATUS, ERROR_CODES, GRANT_STATUS, LIMITS } from './types.mjs';
import {
  canonicalPathWithSortedQuery,
  classifyPatFormat,
  findUnknownFields,
  isSafeId,
  isSafeRef,
  isValidCommitSha,
  parseCanonicalRepo,
  parseStrictJson,
  validateAllowedPaths,
} from './validation.mjs';
import { ProviderError } from './github-adapter.mjs';

export function publicCredentialView(record) {
  return {
    credentialId: record.credentialId,
    credentialVersion: record.credentialVersion,
    canonicalRepoId: record.canonicalRepoId,
    displayName: record.displayName,
    tokenType: record.tokenType,
    expectedPermissions: record.expectedPermissions,
    status: record.status,
    probeStatus: record.probeStatus,
    createdAt: record.createdAt,
    updatedAt: record.updatedAt,
    lastValidatedAt: record.lastValidatedAt,
    expiresAt: record.expiresAt,
  };
}

export function publicGrantView(grant, nowMs) {
  const effectiveStatus =
    (grant.status === GRANT_STATUS.ACTIVE || grant.status === GRANT_STATUS.SUSPENDED) &&
    nowMs >= Date.parse(grant.expiresAt)
      ? GRANT_STATUS.EXPIRED
      : grant.status;
  return {
    grantId: grant.grantId,
    gatewayId: grant.gatewayId,
    taskId: grant.taskId,
    canonicalRepoId: grant.canonicalRepoId,
    visibility: grant.visibility,
    credentialId: grant.credentialId,
    credentialVersion: grant.credentialVersion,
    ref: grant.ref,
    baseSha: grant.baseSha,
    allowedPaths: grant.allowedPaths,
    permissions: grant.permissions,
    routeMode: grant.routeMode,
    status: effectiveStatus.toLowerCase(),
    createdAt: grant.createdAt,
    expiresAt: grant.expiresAt,
  };
}

async function readBoundedBody(request, requestId) {
  const contentLength = Number(request.headers.get('Content-Length') ?? '0');
  if (Number.isFinite(contentLength) && contentLength > LIMITS.MAX_CONTROL_BODY_BYTES) {
    return {
      ok: false,
      response: errorResponse({
        status: 413,
        code: ERROR_CODES.PAYLOAD_TOO_LARGE,
        message: 'Control-plane request body exceeds 64 KiB limit.',
        requestId,
      }),
    };
  }
  const rawBody = await request.text();
  if (new TextEncoder().encode(rawBody).length > LIMITS.MAX_CONTROL_BODY_BYTES) {
    return {
      ok: false,
      response: errorResponse({
        status: 413,
        code: ERROR_CODES.PAYLOAD_TOO_LARGE,
        message: 'Control-plane request body exceeds 64 KiB limit.',
        requestId,
      }),
    };
  }
  return { ok: true, rawBody };
}

/**
 * Default fail-closed PAT verifier (`D-RORG-10`, `RIR-006`).
 * Rejects live PAT provisioning until real-token write probes and repo-scope
 * checks are verified and wired via the `patTransferVerifier` port.
 */
export async function defaultFailClosedPatVerifier() {
  return {
    ok: false,
    probeStatus: 'AMBIGUOUS_REFUSED',
    reason: 'Live PAT transfer is blocked fail-closed until RIR-006 real-token probes and repo-scope checks pass.',
  };
}

export async function handleControlPlane({
  request,
  url,
  requestId,
  store,
  secrets,
  provider,
  clock,
  patTransferVerifier,
  gatewayOrigin,
}) {
  const nowMs = clock();
  const nowSec = Math.floor(nowMs / 1000);
  const path = url.pathname;
  const method = request.method.toUpperCase();
  const gatewayId = secrets.gatewayId;
  const kekBytes = secrets.kekBytes;
  const kekVersion = secrets.kekVersion ?? 'v1';

  const audit = async (event) => {
    await store.recordAudit(buildAuditEvent({ nowMs, requestId, gatewayId, ...event }));
  };

  // Helper: unauthenticated flood limiter keyed by hashed caller IP (never stores raw IP in D1).
  const enforceUnauthFloodLimit = async () => {
    const rawIp = request.headers.get('CF-Connecting-IP')
      ?? request.headers.get('X-Forwarded-For')?.split(',')[0]?.trim()
      ?? 'unknown';
    const ipHash = (await sha256Hex(`rorg_ip:${rawIp}`)).slice(0, 24);
    const unauthRate = await store.checkRateLimit(
      `admin_unauth:${ipHash}`,
      LIMITS.ADMIN_UNAUTH_RATE_LIMIT_PER_MIN,
      nowMs,
      LIMITS.RATE_WINDOW_MS,
    );
    if (!unauthRate.allowed) {
      await audit({ eventType: 'admin.unauth_rate_limited', outcome: 'deny', httpStatus: 429, path, errorCode: ERROR_CODES.RATE_LIMITED });
      return errorResponse({
        status: 429,
        code: ERROR_CODES.RATE_LIMITED,
        message: 'Too many unauthenticated control-plane requests.',
        requestId,
        retryable: true,
        extraHeaders: { 'Retry-After': unauthRate.retryAfterSeconds },
      });
    }
    return null;
  };

  // --- Bootstrap one-time registration: POST /v1/admin/register ---
  if (path === '/v1/admin/register') {
    if (method !== 'POST') {
      return errorResponse({
        status: 405,
        code: ERROR_CODES.METHOD_NOT_ALLOWED,
        message: 'Only POST is allowed on /v1/admin/register.',
        requestId,
      });
    }
    const floodDenied = await enforceUnauthFloodLimit();
    if (floodDenied) return floodDenied;
    return handleRegister({ request, requestId, store, secrets, gatewayId, kekBytes, nowMs, nowSec, audit });
  }

  // --- All other /v1/admin/* endpoints require HMAC-SHA256 signature ---
  const bodyRead = await readBoundedBody(request, requestId);
  if (!bodyRead.ok) return bodyRead.response;
  const rawBody = bodyRead.rawBody;

  const meta = await store.getGatewayMeta();
  if (!meta) {
    const floodDenied = await enforceUnauthFloodLimit();
    if (floodDenied) return floodDenied;
    await audit({ eventType: 'admin.auth_failed', outcome: 'deny', httpStatus: 401, path, errorCode: ERROR_CODES.AUTH_MISSING });
    return errorResponse({
      status: 401,
      code: ERROR_CODES.AUTH_MISSING,
      message: 'Gateway is not registered yet.',
      requestId,
    });
  }

  const keyId = request.headers.get('X-RORG-Key-Id');
  const tsHeader = request.headers.get('X-RORG-Timestamp');
  const nonce = request.headers.get('X-RORG-Nonce');
  const sigHeader = request.headers.get('X-RORG-Signature');
  if (!keyId || !tsHeader || !nonce || !sigHeader) {
    const floodDenied = await enforceUnauthFloodLimit();
    if (floodDenied) return floodDenied;
    await audit({ eventType: 'admin.auth_failed', outcome: 'deny', httpStatus: 401, path, errorCode: ERROR_CODES.AUTH_MISSING });
    return errorResponse({
      status: 401,
      code: ERROR_CODES.AUTH_MISSING,
      message: 'Missing required control-plane authentication headers.',
      requestId,
    });
  }
  if (!constantTimeEqual(keyId, meta.controlKeyId)) {
    const floodDenied = await enforceUnauthFloodLimit();
    if (floodDenied) return floodDenied;
    await audit({ eventType: 'admin.auth_failed', outcome: 'deny', httpStatus: 401, path, errorCode: ERROR_CODES.AUTH_INVALID });
    return errorResponse({
      status: 401,
      code: ERROR_CODES.AUTH_INVALID,
      message: 'Unknown control key identifier.',
      requestId,
    });
  }
  if (!/^\d+$/.test(tsHeader)) {
    const floodDenied = await enforceUnauthFloodLimit();
    if (floodDenied) return floodDenied;
    return errorResponse({ status: 401, code: ERROR_CODES.AUTH_INVALID, message: 'Invalid timestamp header.', requestId });
  }
  const tsSec = Number(tsHeader);
  if (Math.abs(nowSec - tsSec) > LIMITS.CONTROL_SKEW_SECONDS) {
    const floodDenied = await enforceUnauthFloodLimit();
    if (floodDenied) return floodDenied;
    await audit({ eventType: 'admin.auth_failed', outcome: 'deny', httpStatus: 401, path, errorCode: ERROR_CODES.AUTH_INVALID });
    return errorResponse({
      status: 401,
      code: ERROR_CODES.AUTH_INVALID,
      message: 'Request timestamp outside allowed ±300 s window.',
      requestId,
    });
  }
  if (!sigHeader.startsWith('v1=') || nonce.length < 16 || nonce.length > 128) {
    const floodDenied = await enforceUnauthFloodLimit();
    if (floodDenied) return floodDenied;
    return errorResponse({ status: 401, code: ERROR_CODES.AUTH_INVALID, message: 'Invalid signature or nonce format.', requestId });
  }

  let controlKeyBytes;
  try {
    controlKeyBytes = await unwrapControlKey({
      kekBytes,
      gatewayId,
      controlKeyId: meta.controlKeyId,
      wrappedControlKey: meta.wrappedControlKey,
      controlKeyIv: meta.controlKeyIv,
    });
  } catch {
    return errorResponse({ status: 401, code: ERROR_CODES.AUTH_INVALID, message: 'Control key unavailable.', requestId });
  }

  const canonical = await buildControlSignatureString({
    method,
    pathWithSortedQuery: canonicalPathWithSortedQuery(url),
    timestamp: tsHeader,
    nonce,
    rawBody,
  });
  const expectedSig = `v1=${await hmacSha256Hex(controlKeyBytes, canonical)}`;
  if (!constantTimeEqual(sigHeader, expectedSig)) {
    const floodDenied = await enforceUnauthFloodLimit();
    if (floodDenied) return floodDenied;
    await audit({ eventType: 'admin.auth_failed', outcome: 'deny', httpStatus: 401, path, errorCode: ERROR_CODES.AUTH_INVALID });
    return errorResponse({
      status: 401,
      code: ERROR_CODES.AUTH_INVALID,
      message: 'Invalid control-plane signature.',
      requestId,
    });
  }

  const nonceFresh = await store.consumeNonce(nonce, nowMs, LIMITS.CONTROL_NONCE_WINDOW_MS);
  if (!nonceFresh) {
    const floodDenied = await enforceUnauthFloodLimit();
    if (floodDenied) return floodDenied;
    await audit({ eventType: 'admin.replay_rejected', outcome: 'deny', httpStatus: 401, path, errorCode: ERROR_CODES.AUTH_INVALID });
    return errorResponse({
      status: 401,
      code: ERROR_CODES.AUTH_INVALID,
      message: 'Replayed control-plane nonce rejected.',
      requestId,
    });
  }

  // --- Authenticated rate limit per gateway (30 req/min) — runs AFTER HMAC verification ---
  const rate = await store.checkRateLimit(
    `admin:${gatewayId}`,
    LIMITS.ADMIN_RATE_LIMIT_PER_MIN,
    nowMs,
    LIMITS.RATE_WINDOW_MS,
  );
  if (!rate.allowed) {
    await audit({ eventType: 'admin.rate_limited', outcome: 'deny', httpStatus: 429, path, errorCode: ERROR_CODES.RATE_LIMITED });
    return errorResponse({
      status: 429,
      code: ERROR_CODES.RATE_LIMITED,
      message: 'Control-plane rate limit exceeded.',
      requestId,
      retryable: true,
      extraHeaders: { 'Retry-After': rate.retryAfterSeconds },
    });
  }

  // --- Helper: parse strict JSON for write endpoints ---
  const parseBody = () => {
    const parsed = parseStrictJson(rawBody);
    if (!parsed.ok) {
      return {
        ok: false,
        response: errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: parsed.reason, requestId }),
      };
    }
    return parsed;
  };

  // --- Helper: decrypt stored PAT transiently ---
  const decryptStoredPat = async (credRecord, { allowFailed = false } = {}) => {
    const usable = credRecord?.status === CREDENTIAL_STATUS.ACTIVE
      || (allowFailed && credRecord?.status === CREDENTIAL_STATUS.VALIDATION_FAILED);
    if (!usable || !credRecord.patCiphertext) {
      return null;
    }
    return decryptPatEnvelope({
      kekBytes,
      kekVersion: credRecord.kekVersion,
      gatewayId,
      credentialId: credRecord.credentialId,
      canonicalRepoId: credRecord.canonicalRepoId,
      wrappedDek: credRecord.wrappedDek,
      dekIv: credRecord.dekIv,
      patCiphertext: credRecord.patCiphertext,
      patIv: credRecord.patIv,
    });
  };

  try {
    // GET /v1/admin/identity
    if (path === '/v1/admin/identity' && method === 'GET') {
      return jsonResponse(
        {
          gatewayId,
          apiVersion: 'v1',
          cloudflareAccountHash: secrets.expectedAccountHash ?? null,
          keyVersion: kekVersion,
          controlKeyId: meta.controlKeyId,
          capabilities: {
            readOnly: true,
            snapshotsSupported: false,
            routes: ['direct', 'link'],
          },
          serverTime: new Date(nowMs).toISOString(),
        },
        { status: 200, requestId },
      ).response;
    }

    // POST /v1/admin/credentials
    if (path === '/v1/admin/credentials' && method === 'POST') {
      const parsed = parseBody();
      if (!parsed.ok) return parsed.response;
      return await handleProvisionCredential({
        body: parsed.value,
        requestId,
        store,
        gatewayId,
        kekBytes,
        kekVersion,
        nowMs,
        patTransferVerifier,
        audit,
      });
    }

    // GET /v1/admin/credentials
    if (path === '/v1/admin/credentials' && method === 'GET') {
      const all = await store.listCredentials();
      return jsonResponse({ credentials: all.map(publicCredentialView), nextCursor: null }, { requestId }).response;
    }

    // PUT /v1/admin/credentials/{credentialId}
    const credMatch = path.match(/^\/v1\/admin\/credentials\/([^/]+)$/);
    if (credMatch && method === 'PUT') {
      const credentialId = decodeURIComponent(credMatch[1]);
      if (!isSafeId(credentialId)) {
        return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'Invalid credentialId.', requestId });
      }
      const parsed = parseBody();
      if (!parsed.ok) return parsed.response;
      return await handleReplaceCredential({
        credentialId,
        body: parsed.value,
        requestId,
        store,
        gatewayId,
        kekBytes,
        kekVersion,
        nowMs,
        patTransferVerifier,
        audit,
      });
    }

    // POST /v1/admin/credentials/{credentialId}/validate
    const credValidateMatch = path.match(/^\/v1\/admin\/credentials\/([^/]+)\/validate$/);
    if (credValidateMatch && method === 'POST') {
      const credentialId = decodeURIComponent(credValidateMatch[1]);
      const record = await store.getCredential(credentialId);
      if (!record) {
        return errorResponse({ status: 404, code: ERROR_CODES.NOT_FOUND, message: 'Credential not found.', requestId });
      }
      if (record.status === CREDENTIAL_STATUS.REVOKED) {
        return errorResponse({ status: 403, code: ERROR_CODES.GRANT_REVOKED, message: 'Credential is revoked.', requestId });
      }
      const pat = await decryptStoredPat(record, { allowFailed: true });
      if (!pat) {
        return errorResponse({ status: 403, code: ERROR_CODES.PAT_VALIDATION_FAILED, message: 'Credential material unavailable.', requestId });
      }
      const repo = parseCanonicalRepo(record.canonicalRepoId);
      await provider.getRepo(repo, { pat });
      // Re-run the same fail-closed gate used at provisioning (P1.2 §3.2, D-RORG-10).
      const verification = await patTransferVerifier({ patValue: pat, repo });
      if (!verification?.ok) {
        await store.saveCredential({
          ...record,
          status: CREDENTIAL_STATUS.VALIDATION_FAILED,
          probeStatus: verification?.probeStatus ?? 'AMBIGUOUS_REFUSED',
          lastValidatedAt: new Date(nowMs).toISOString(),
          updatedAt: new Date(nowMs).toISOString(),
        });
        await store.revokeGrantsByCredential(credentialId);
        await audit({ eventType: 'credential.validation_failed', outcome: 'deny', httpStatus: 403, credentialId, canonicalRepoId: record.canonicalRepoId, errorCode: ERROR_CODES.PAT_VALIDATION_FAILED });
        return errorResponse({ status: 403, code: ERROR_CODES.PAT_VALIDATION_FAILED, message: verification?.reason ?? 'PAT failed fail-closed validation gate.', requestId });
      }
      const updated = {
        ...record,
        probeStatus: verification.probeStatus ?? 'PASSED_PROBES',
        status: CREDENTIAL_STATUS.ACTIVE,
        lastValidatedAt: new Date(nowMs).toISOString(),
        updatedAt: new Date(nowMs).toISOString(),
      };
      await store.saveCredential(updated);
      await audit({ eventType: 'credential.validated', outcome: 'allow', httpStatus: 200, credentialId, canonicalRepoId: record.canonicalRepoId });
      return jsonResponse(publicCredentialView(updated), { requestId }).response;
    }

    // POST /v1/admin/credentials/{credentialId}/revoke
    const credRevokeMatch = path.match(/^\/v1\/admin\/credentials\/([^/]+)\/revoke$/);
    if (credRevokeMatch && method === 'POST') {
      const credentialId = decodeURIComponent(credRevokeMatch[1]);
      const record = await store.getCredential(credentialId);
      if (!record) {
        return errorResponse({ status: 404, code: ERROR_CODES.NOT_FOUND, message: 'Credential not found.', requestId });
      }
      const tombstone = {
        ...record,
        wrappedDek: null,
        dekIv: null,
        patCiphertext: null,
        patIv: null,
        status: CREDENTIAL_STATUS.REVOKED,
        updatedAt: new Date(nowMs).toISOString(),
      };
      await store.saveCredential(tombstone);
      const revokedGrants = await store.revokeGrantsByCredential(credentialId);
      await audit({ eventType: 'credential.revoked', outcome: 'allow', httpStatus: 200, credentialId, canonicalRepoId: record.canonicalRepoId });
      return jsonResponse({ ...publicCredentialView(tombstone), revokedGrants }, { requestId }).response;
    }

    // POST /v1/admin/repos/validate
    if (path === '/v1/admin/repos/validate' && method === 'POST') {
      const parsed = parseBody();
      if (!parsed.ok) return parsed.response;
      const body = parsed.value;
      const unknown = findUnknownFields(body, ['canonicalRepoId', 'credentialId']);
      if (unknown.length > 0) {
        return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: `Unknown fields: ${unknown.join(', ')}`, requestId });
      }
      const repo = parseCanonicalRepo(body.canonicalRepoId);
      if (!repo) {
        return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'Invalid canonicalRepoId.', requestId });
      }
      let pat = null;
      if (body.credentialId) {
        const cred = await store.getCredential(body.credentialId);
        if (!cred) return errorResponse({ status: 404, code: ERROR_CODES.NOT_FOUND, message: 'Credential not found.', requestId });
        if (cred.canonicalRepoId !== repo.canonicalId) {
          return errorResponse({ status: 403, code: ERROR_CODES.REPO_MISMATCH, message: 'Credential bound to different repository.', requestId });
        }
        pat = await decryptStoredPat(cred);
        if (!pat) return errorResponse({ status: 403, code: ERROR_CODES.PAT_VALIDATION_FAILED, message: 'Credential is not active.', requestId });
      }
      const info = await provider.getRepo(repo, { pat });
      return jsonResponse(info, { requestId }).response;
    }

    // GET /v1/admin/repos/{owner}/{repo}/branches
    const branchesMatch = path.match(/^\/v1\/admin\/repos\/([^/]+)\/([^/]+)\/branches$/);
    if (branchesMatch && method === 'GET') {
      const repo = parseCanonicalRepo(`${branchesMatch[1]}/${branchesMatch[2]}`);
      if (!repo) {
        return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'Invalid repository path.', requestId });
      }
      const credentialId = url.searchParams.get('credentialId');
      let pat = null;
      if (credentialId) {
        const cred = await store.getCredential(credentialId);
        if (!cred || cred.canonicalRepoId !== repo.canonicalId) {
          return errorResponse({ status: 403, code: ERROR_CODES.REPO_MISMATCH, message: 'Credential not valid for repository.', requestId });
        }
        pat = await decryptStoredPat(cred);
        if (!pat) return errorResponse({ status: 403, code: ERROR_CODES.PAT_VALIDATION_FAILED, message: 'Credential not active.', requestId });
      }
      const page = Number(url.searchParams.get('page') ?? '1');
      const perPage = Number(url.searchParams.get('perPage') ?? String(LIMITS.TREE_DEFAULT_LIMIT));
      const data = await provider.listBranches(repo, { pat, page: Number.isFinite(page) ? page : 1, perPage: Number.isFinite(perPage) ? perPage : LIMITS.TREE_DEFAULT_LIMIT });
      return jsonResponse({ canonicalRepoId: repo.canonicalId, ...data }, { requestId }).response;
    }

    // GET /v1/admin/repos/{owner}/{repo}/commits/{ref}
    const commitMatch = path.match(/^\/v1\/admin\/repos\/([^/]+)\/([^/]+)\/commits\/(.+)$/);
    if (commitMatch && method === 'GET') {
      const repo = parseCanonicalRepo(`${commitMatch[1]}/${commitMatch[2]}`);
      const ref = decodeURIComponent(commitMatch[3]);
      if (!repo || !isSafeRef(ref)) {
        return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'Invalid repository or ref.', requestId });
      }
      const credentialId = url.searchParams.get('credentialId');
      let pat = null;
      if (credentialId) {
        const cred = await store.getCredential(credentialId);
        if (!cred || cred.canonicalRepoId !== repo.canonicalId) {
          return errorResponse({ status: 403, code: ERROR_CODES.REPO_MISMATCH, message: 'Credential not valid for repository.', requestId });
        }
        pat = await decryptStoredPat(cred);
        if (!pat) return errorResponse({ status: 403, code: ERROR_CODES.PAT_VALIDATION_FAILED, message: 'Credential not active.', requestId });
      }
      const commit = await provider.resolveCommit(repo, ref, { pat });
      return jsonResponse({ canonicalRepoId: repo.canonicalId, ref, ...commit }, { requestId }).response;
    }

    // POST /v1/admin/grants
    if (path === '/v1/admin/grants' && method === 'POST') {
      const parsed = parseBody();
      if (!parsed.ok) return parsed.response;
      return await handleCreateGrant({
        body: parsed.value,
        requestId,
        store,
        gatewayId,
        gatewayOrigin,
        nowMs,
        audit,
      });
    }

    // GET /v1/admin/grants
    if (path === '/v1/admin/grants' && method === 'GET') {
      const taskId = url.searchParams.get('taskId');
      const status = url.searchParams.get('status')?.toUpperCase() || null;
      // Filter on the effective status: stored rows never change to EXPIRED.
      const list = await store.listGrants({ taskId });
      const views = list
        .map((g) => publicGrantView(g, nowMs))
        .filter((v) => !status || v.status === status.toLowerCase());
      return jsonResponse({ grants: views, nextCursor: null }, { requestId }).response;
    }

    // GET /v1/admin/grants/{grantId}
    const grantMatch = path.match(/^\/v1\/admin\/grants\/([^/]+)$/);
    if (grantMatch && method === 'GET') {
      const grantId = decodeURIComponent(grantMatch[1]);
      const grant = await store.getGrantById(grantId);
      if (!grant) return errorResponse({ status: 404, code: ERROR_CODES.NOT_FOUND, message: 'Grant not found.', requestId });
      return jsonResponse(publicGrantView(grant, nowMs), { requestId }).response;
    }

    // POST /v1/admin/grants/{grantId}/{action}
    const grantActionMatch = path.match(/^\/v1\/admin\/grants\/([^/]+)\/(validate|suspend|resume|revoke)$/);
    if (grantActionMatch && method === 'POST') {
      const grantId = decodeURIComponent(grantActionMatch[1]);
      const action = grantActionMatch[2];
      return await handleGrantAction({ grantId, action, requestId, store, nowMs, audit });
    }

    return errorResponse({ status: 404, code: ERROR_CODES.NOT_FOUND, message: 'Unknown control-plane endpoint.', requestId });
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
    return errorResponse({ status: 500, code: ERROR_CODES.UPSTREAM_ERROR, message: 'Internal gateway error.', requestId });
  }
}

async function handleRegister({ request, requestId, store, secrets, gatewayId, kekBytes, nowMs, nowSec, audit }) {
  const existing = await store.getGatewayMeta();
  if (existing) {
    await audit({ eventType: 'gateway.register', outcome: 'deny', httpStatus: 409, errorCode: ERROR_CODES.ALREADY_REGISTERED });
    return errorResponse({ status: 409, code: ERROR_CODES.ALREADY_REGISTERED, message: 'Gateway is already registered.', requestId });
  }

  const authHeader = request.headers.get('Authorization') ?? '';
  if (!authHeader.startsWith('Bearer ')) {
    return errorResponse({ status: 401, code: ERROR_CODES.AUTH_MISSING, message: 'Missing bootstrap bearer token.', requestId });
  }
  const bootstrapToken = authHeader.slice('Bearer '.length).trim();
  const providedHash = await sha256Hex(bootstrapToken);
  if (!secrets.bootstrapTokenHash || !constantTimeEqual(providedHash, secrets.bootstrapTokenHash.toLowerCase())) {
    await audit({ eventType: 'gateway.register', outcome: 'deny', httpStatus: 401, errorCode: ERROR_CODES.AUTH_INVALID });
    return errorResponse({ status: 401, code: ERROR_CODES.AUTH_INVALID, message: 'Invalid bootstrap token.', requestId });
  }

  const bodyRead = await readBoundedBody(request, requestId);
  if (!bodyRead.ok) return bodyRead.response;
  const parsed = parseStrictJson(bodyRead.rawBody);
  if (!parsed.ok) {
    return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: parsed.reason, requestId });
  }
  const body = parsed.value;
  const unknown = findUnknownFields(body, [
    'gatewayId',
    'controlKeyId',
    'controlKeyMaterial',
    'clientLabel',
    'registrationNonce',
  ]);
  if (unknown.length > 0) {
    return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: `Unknown fields: ${unknown.join(', ')}`, requestId });
  }
  if (!constantTimeEqual(String(body.gatewayId ?? ''), gatewayId)) {
    return errorResponse({ status: 403, code: ERROR_CODES.AUTH_INVALID, message: 'gatewayId does not match deployed Worker secret.', requestId });
  }
  if (!isSafeId(body.controlKeyId) || typeof body.registrationNonce !== 'string' || body.registrationNonce.length < 16) {
    return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'Invalid controlKeyId or registrationNonce.', requestId });
  }
  const controlKeyBytes = base64UrlToBytes(body.controlKeyMaterial);
  if (!controlKeyBytes || controlKeyBytes.byteLength !== 32) {
    return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'controlKeyMaterial must be 256-bit base64url.', requestId });
  }

  const wrapped = await wrapControlKey({
    kekBytes,
    gatewayId,
    controlKeyId: body.controlKeyId,
    controlKeyBytes,
  });

  await store.setGatewayMeta({
    gatewayId,
    controlKeyId: body.controlKeyId,
    wrappedControlKey: wrapped.wrappedControlKey,
    controlKeyIv: wrapped.controlKeyIv,
    clientLabel: typeof body.clientLabel === 'string' ? body.clientLabel.slice(0, 64) : 'Gitana Android',
    registeredAt: new Date(nowMs).toISOString(),
  });

  const payload = {
    gatewayId,
    controlKeyId: body.controlKeyId,
    apiVersion: 'v1',
    registeredAt: new Date(nowMs).toISOString(),
  };
  const { rawBody: responseRaw } = jsonResponse(payload, { status: 201, requestId });
  const responseSig = await signRegistrationResponse({
    controlKeyBytes,
    timestamp: nowSec,
    registrationNonce: body.registrationNonce,
    rawResponseBody: responseRaw,
  });

  await audit({ eventType: 'gateway.registered', outcome: 'allow', httpStatus: 201 });
  return jsonResponse(payload, {
    status: 201,
    requestId,
    extraHeaders: {
      'X-RORG-Key-Id': body.controlKeyId,
      'X-RORG-Timestamp': String(nowSec),
      'X-RORG-Signature': responseSig,
    },
  }).response;
}

async function handleProvisionCredential({
  body,
  requestId,
  store,
  gatewayId,
  kekBytes,
  kekVersion,
  nowMs,
  patTransferVerifier,
  audit,
}) {
  const unknown = findUnknownFields(body, [
    'credentialId',
    'canonicalRepoId',
    'displayName',
    'tokenType',
    'patValue',
    'expectedPermissions',
    'expiresAt',
    'transferId',
  ]);
  if (unknown.length > 0) {
    return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: `Unknown fields: ${unknown.join(', ')}`, requestId });
  }
  if (!isSafeId(body.credentialId) || !isSafeId(body.transferId)) {
    return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'Invalid credentialId or transferId.', requestId });
  }

  // Idempotency by transferId (P1.3 §3.2)
  const priorTransfer = await store.getTransfer(body.transferId);
  if (priorTransfer) {
    return jsonResponse(priorTransfer.body, { status: priorTransfer.status, requestId }).response;
  }

  const repo = parseCanonicalRepo(body.canonicalRepoId);
  if (!repo) {
    return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'Invalid canonicalRepoId.', requestId });
  }

  // Reject classic PATs (D-RORG-02)
  if (body.tokenType !== 'fine_grained_pat') {
    return errorResponse({ status: 400, code: ERROR_CODES.CLASSIC_PAT_REJECTED, message: 'Only fine_grained_pat tokens are accepted.', requestId });
  }
  const format = classifyPatFormat(body.patValue);
  if (format === 'classic') {
    return errorResponse({ status: 400, code: ERROR_CODES.CLASSIC_PAT_REJECTED, message: 'Classic GitHub PATs are rejected.', requestId });
  }
  if (format !== 'ok') {
    return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'Malformed fine-grained PAT.', requestId });
  }

  // Prevent POST from overwriting an existing credentialId (P1.3 §3.2)
  const existing = await store.getCredential(body.credentialId);
  if (existing) {
    if (existing.canonicalRepoId !== repo.canonicalId) {
      return errorResponse({ status: 409, code: ERROR_CODES.REPO_MISMATCH, message: 'credentialId already bound to a different repository.', requestId });
    }
    return errorResponse({ status: 409, code: ERROR_CODES.CREDENTIAL_EXISTS, message: 'credentialId already exists; use PUT to replace token.', requestId });
  }

  // Mandatory fail-closed independent PAT verification (D-RORG-10, RIR-006)
  const verification = await patTransferVerifier({ patValue: body.patValue.trim(), repo });
  if (!verification || !verification.ok) {
    await audit({
      eventType: 'credential.provision_refused',
      outcome: 'deny',
      httpStatus: 403,
      credentialId: body.credentialId,
      canonicalRepoId: repo.canonicalId,
      errorCode: ERROR_CODES.PAT_VALIDATION_FAILED,
    });
    return errorResponse({
      status: 403,
      code: ERROR_CODES.PAT_VALIDATION_FAILED,
      message: verification?.reason ?? 'PAT failed fail-closed validation gate.',
      requestId,
    });
  }

  const envelope = await encryptPatEnvelope({
    kekBytes,
    kekVersion,
    gatewayId,
    credentialId: body.credentialId,
    canonicalRepoId: repo.canonicalId,
    patPlaintext: body.patValue.trim(),
  });
  const nowIso = new Date(nowMs).toISOString();
  const record = {
    credentialId: body.credentialId,
    credentialVersion: 1,
    canonicalRepoId: repo.canonicalId,
    displayName: typeof body.displayName === 'string' && body.displayName.trim() ? body.displayName.trim().slice(0, 64) : repo.slug,
    tokenType: 'fine_grained_pat',
    expectedPermissions: Array.isArray(body.expectedPermissions) ? body.expectedPermissions : ['contents:read'],
    ...envelope,
    status: CREDENTIAL_STATUS.ACTIVE,
    probeStatus: verification.probeStatus ?? 'PASSED_PROBES',
    createdAt: nowIso,
    updatedAt: nowIso,
    lastValidatedAt: nowIso,
    expiresAt: typeof body.expiresAt === 'string' ? body.expiresAt : null,
  };
  await store.saveCredential(record);

  const view = publicCredentialView(record);
  await store.saveTransfer(body.transferId, { status: 201, body: view });
  await audit({ eventType: 'credential.provisioned', outcome: 'allow', httpStatus: 201, credentialId: record.credentialId, canonicalRepoId: repo.canonicalId });
  return jsonResponse(view, { status: 201, requestId }).response;
}

async function handleReplaceCredential({
  credentialId,
  body,
  requestId,
  store,
  gatewayId,
  kekBytes,
  kekVersion,
  nowMs,
  patTransferVerifier,
  audit,
}) {
  const existing = await store.getCredential(credentialId);
  if (!existing) {
    return errorResponse({ status: 404, code: ERROR_CODES.NOT_FOUND, message: 'Credential not found.', requestId });
  }
  if (existing.status === CREDENTIAL_STATUS.REVOKED) {
    await audit({
      eventType: 'credential.replace_refused',
      outcome: 'deny',
      httpStatus: 403,
      credentialId,
      canonicalRepoId: existing.canonicalRepoId,
      errorCode: ERROR_CODES.GRANT_REVOKED,
    });
    return errorResponse({
      status: 403,
      code: ERROR_CODES.GRANT_REVOKED,
      message: 'Revoked credentials cannot be reactivated via PUT.',
      requestId,
    });
  }
  const unknown = findUnknownFields(body, [
    'canonicalRepoId',
    'displayName',
    'tokenType',
    'patValue',
    'expectedPermissions',
    'expiresAt',
    'transferId',
  ]);
  if (unknown.length > 0) {
    return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: `Unknown fields: ${unknown.join(', ')}`, requestId });
  }
  if (body.transferId !== undefined) {
    if (!isSafeId(body.transferId)) {
      return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'Invalid transferId.', requestId });
    }
    const priorTransfer = await store.getTransfer(body.transferId);
    if (priorTransfer) {
      return jsonResponse(priorTransfer.body, { status: priorTransfer.status, requestId }).response;
    }
  }
  const repo = parseCanonicalRepo(body.canonicalRepoId);
  if (!repo || repo.canonicalId !== existing.canonicalRepoId) {
    return errorResponse({ status: 409, code: ERROR_CODES.REPO_MISMATCH, message: 'Cannot change canonicalRepoId on existing credential.', requestId });
  }
  if (body.tokenType !== 'fine_grained_pat' || classifyPatFormat(body.patValue) !== 'ok') {
    const code = classifyPatFormat(body.patValue) === 'classic' ? ERROR_CODES.CLASSIC_PAT_REJECTED : ERROR_CODES.INVALID_REQUEST;
    return errorResponse({ status: 400, code, message: 'Valid fine-grained PAT required.', requestId });
  }

  // Independent fail-closed verification BEFORE replacing existing token
  const verification = await patTransferVerifier({ patValue: body.patValue.trim(), repo });
  if (!verification || !verification.ok) {
    await audit({
      eventType: 'credential.replace_refused',
      outcome: 'deny',
      httpStatus: 403,
      credentialId,
      canonicalRepoId: repo.canonicalId,
      errorCode: ERROR_CODES.PAT_VALIDATION_FAILED,
    });
    return errorResponse({
      status: 403,
      code: ERROR_CODES.PAT_VALIDATION_FAILED,
      message: verification?.reason ?? 'Replacement PAT failed fail-closed validation gate.',
      requestId,
    });
  }

  const envelope = await encryptPatEnvelope({
    kekBytes,
    kekVersion,
    gatewayId,
    credentialId,
    canonicalRepoId: repo.canonicalId,
    patPlaintext: body.patValue.trim(),
  });
  const nowIso = new Date(nowMs).toISOString();
  const nextVersion = existing.credentialVersion + 1;
  const updated = {
    ...existing,
    credentialVersion: nextVersion,
    displayName: typeof body.displayName === 'string' && body.displayName.trim() ? body.displayName.trim().slice(0, 64) : existing.displayName,
    expectedPermissions: Array.isArray(body.expectedPermissions) ? body.expectedPermissions : existing.expectedPermissions,
    ...envelope,
    status: CREDENTIAL_STATUS.ACTIVE,
    probeStatus: verification.probeStatus ?? 'PASSED_PROBES',
    updatedAt: nowIso,
    lastValidatedAt: nowIso,
    expiresAt: typeof body.expiresAt === 'string' ? body.expiresAt : existing.expiresAt,
  };
  await store.saveCredential(updated);
  const revokedGrants = await store.revokeGrantsByCredential(credentialId, { onlyBelowVersion: nextVersion });
  const responseBody = { ...publicCredentialView(updated), revokedGrants };
  if (body.transferId !== undefined) {
    await store.saveTransfer(body.transferId, { status: 200, body: responseBody });
  }
  await audit({ eventType: 'credential.replaced', outcome: 'allow', httpStatus: 200, credentialId, canonicalRepoId: repo.canonicalId });
  return jsonResponse(responseBody, { requestId }).response;
}

async function handleCreateGrant({ body, requestId, store, gatewayId, gatewayOrigin, nowMs, audit }) {
  const unknown = findUnknownFields(body, [
    'taskId',
    'repository',
    'visibility',
    'credentialSelection',
    'ref',
    'baseSha',
    'allowedPaths',
    'routeMode',
    'ttlSeconds',
    'permissions',
  ]);
  if (unknown.length > 0) {
    return errorResponse({
      status: 400,
      code: ERROR_CODES.INVALID_REQUEST,
      message: `Unknown or prohibited fields (agentIdentity not allowed): ${unknown.join(', ')}`,
      requestId,
    });
  }

  // Only read permissions may ever be requested (P1.2 §4.1)
  if (body.permissions !== undefined) {
    if (!Array.isArray(body.permissions) || body.permissions.length !== 1 || body.permissions[0] !== 'read') {
      return errorResponse({
        status: 400,
        code: ERROR_CODES.WRITE_NOT_PERMITTED,
        message: 'Only ["read"] permissions are permitted on RORG grants.',
        requestId,
      });
    }
  }

  if (!isSafeId(body.taskId)) {
    return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'Invalid taskId.', requestId });
  }
  const repo = parseCanonicalRepo(body.repository);
  if (!repo) {
    return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'Invalid repository object.', requestId });
  }
  if (body.visibility !== 'public' && body.visibility !== 'private') {
    return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'visibility must be "public" or "private".', requestId });
  }
  if (!isValidCommitSha(body.baseSha)) {
    return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'baseSha must be a 40-char lowercase hex commit SHA.', requestId });
  }
  const pathCheck = validateAllowedPaths(body.allowedPaths);
  if (!pathCheck.ok) {
    return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: pathCheck.reason, requestId });
  }
  const routeMode = body.routeMode;
  if (routeMode !== 'direct' && routeMode !== 'link') {
    return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'routeMode must be "direct" or "link".', requestId });
  }

  const ttlSeconds = body.ttlSeconds ?? (routeMode === 'link' ? LIMITS.LINK_TTL_DEFAULT_SECONDS : LIMITS.DIRECT_TTL_DEFAULT_SECONDS);
  const maxTtl = routeMode === 'link' ? LIMITS.LINK_TTL_MAX_SECONDS : LIMITS.DIRECT_TTL_MAX_SECONDS;
  if (!Number.isInteger(ttlSeconds) || ttlSeconds < 1 || ttlSeconds > maxTtl) {
    return errorResponse({
      status: 400,
      code: ERROR_CODES.INVALID_REQUEST,
      message: `ttlSeconds for routeMode "${routeMode}" must be an integer between 1 and ${maxTtl}.`,
      requestId,
    });
  }

  // Credential selection (P1.3 §5.3)
  let boundCredentialId = null;
  let boundCredentialVersion = null;
  const sel = body.credentialSelection ?? { mode: body.visibility === 'public' ? 'none' : 'inherit' };
  if (body.visibility === 'public') {
    if (sel.mode !== 'none') {
      return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'Public repos use credentialSelection.mode = "none".', requestId });
    }
  } else {
    const isCredActiveAndUnexpired = (c) =>
      c && c.status === CREDENTIAL_STATUS.ACTIVE && (!c.expiresAt || nowMs < Date.parse(c.expiresAt));
    if (sel.mode === 'explicit') {
      if (!isSafeId(sel.credentialId)) {
        return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'credentialId required for explicit mode.', requestId });
      }
      const cred = await store.getCredential(sel.credentialId);
      if (!isCredActiveAndUnexpired(cred)) {
        return errorResponse({ status: 403, code: ERROR_CODES.PAT_VALIDATION_FAILED, message: 'Selected credential is unavailable, expired, or revoked.', requestId });
      }
      if (cred.canonicalRepoId !== repo.canonicalId) {
        return errorResponse({ status: 403, code: ERROR_CODES.REPO_MISMATCH, message: 'Selected credential belongs to a different repository.', requestId });
      }
      boundCredentialId = cred.credentialId;
      boundCredentialVersion = cred.credentialVersion;
    } else if (sel.mode === 'inherit') {
      const matching = (await store.listCredentials()).filter(
        (c) => c.canonicalRepoId === repo.canonicalId && isCredActiveAndUnexpired(c),
      );
      if (matching.length === 0) {
        return errorResponse({ status: 403, code: ERROR_CODES.PAT_VALIDATION_FAILED, message: 'No active unexpired credential provisioned for this repository.', requestId });
      }
      if (matching.length > 1) {
        return errorResponse({ status: 409, code: ERROR_CODES.CREDENTIAL_AMBIGUOUS, message: 'Multiple active credentials match this repository; specify credentialId explicitly.', requestId });
      }
      boundCredentialId = matching[0].credentialId;
      boundCredentialVersion = matching[0].credentialVersion;
    } else {
      return errorResponse({ status: 400, code: ERROR_CODES.INVALID_REQUEST, message: 'Private repos require credentialSelection mode "explicit" or "inherit".', requestId });
    }
  }

  const grantId = `gr_${createUuid().replace(/-/g, '')}`;
  const rawToken = `rorg_${routeMode === 'link' ? 'l' : 'g'}_${randomBase64Url(32)}`;
  const tokenHash = await sha256Hex(rawToken);
  const createdAt = new Date(nowMs).toISOString();
  const expiresAt = new Date(nowMs + ttlSeconds * 1000).toISOString();

  const record = {
    grantId,
    taskId: body.taskId,
    gatewayId,
    canonicalRepoId: repo.canonicalId,
    visibility: body.visibility,
    credentialId: boundCredentialId,
    credentialVersion: boundCredentialVersion,
    ref: typeof body.ref === 'string' && isSafeRef(body.ref) ? body.ref : null,
    baseSha: body.baseSha,
    allowedPaths: pathCheck.paths,
    permissions: ['read'],
    routeMode,
    tokenHash,
    createdAt,
    expiresAt,
    ttlSeconds,
    status: GRANT_STATUS.ACTIVE,
  };
  await store.saveGrant(record);

  await audit({
    eventType: 'grant.created',
    outcome: 'allow',
    httpStatus: 201,
    taskId: record.taskId,
    grantId: record.grantId,
    credentialId: record.credentialId,
    canonicalRepoId: record.canonicalRepoId,
    baseSha: record.baseSha,
    routeMode,
  });

  const view = publicGrantView(record, nowMs);
  return jsonResponse(
    {
      ...view,
      grantToken: routeMode === 'direct' ? rawToken : undefined,
      linkBaseUrl: routeMode === 'link' ? `${gatewayOrigin}/v1/l/${rawToken}` : null,
    },
    { status: 201, requestId },
  ).response;
}

function grantChangedResponse(requestId) {
  return errorResponse({ status: 403, code: ERROR_CODES.GRANT_REVOKED, message: 'Grant status changed concurrently.', requestId });
}

async function handleGrantAction({ grantId, action, requestId, store, nowMs, audit }) {
  const grant = await store.getGrantById(grantId);
  if (!grant) {
    return errorResponse({ status: 404, code: ERROR_CODES.NOT_FOUND, message: 'Grant not found.', requestId });
  }
  const expired = nowMs >= Date.parse(grant.expiresAt);

  if (action === 'validate') {
    const view = publicGrantView(grant, nowMs);
    return jsonResponse({ ...view, valid: view.status === 'active' }, { requestId }).response;
  }

  if (action === 'revoke') {
    const updated = { ...grant, status: GRANT_STATUS.REVOKED };
    await store.saveGrant(updated);
    await audit({ eventType: 'grant.revoked', outcome: 'allow', httpStatus: 200, taskId: grant.taskId, grantId, canonicalRepoId: grant.canonicalRepoId, routeMode: grant.routeMode });
    return jsonResponse(publicGrantView(updated, nowMs), { requestId }).response;
  }

  if (action === 'suspend') {
    if (grant.status !== GRANT_STATUS.ACTIVE || expired) {
      return errorResponse({ status: 403, code: expired ? ERROR_CODES.GRANT_EXPIRED : ERROR_CODES.GRANT_REVOKED, message: 'Only active non-expired grants can be suspended.', requestId });
    }
    const updated = { ...grant, status: GRANT_STATUS.SUSPENDED };
    if (!(await store.transitionGrantStatus(grantId, GRANT_STATUS.ACTIVE, GRANT_STATUS.SUSPENDED))) {
      return grantChangedResponse(requestId);
    }
    await audit({ eventType: 'grant.suspended', outcome: 'allow', httpStatus: 200, taskId: grant.taskId, grantId, canonicalRepoId: grant.canonicalRepoId, routeMode: grant.routeMode });
    return jsonResponse(publicGrantView(updated, nowMs), { requestId }).response;
  }

  // resume
  if (grant.status !== GRANT_STATUS.SUSPENDED) {
    return errorResponse({ status: 403, code: ERROR_CODES.GRANT_REVOKED, message: 'Only suspended grants can be resumed.', requestId });
  }
  if (expired) {
    return errorResponse({ status: 403, code: ERROR_CODES.GRANT_EXPIRED, message: 'Grant has expired and cannot be resumed.', requestId });
  }
  if (grant.visibility === 'private') {
    const cred = await store.getCredential(grant.credentialId);
    const credExpired = cred?.expiresAt && nowMs >= Date.parse(cred.expiresAt);
    if (!cred || cred.status !== CREDENTIAL_STATUS.ACTIVE || credExpired || cred.credentialVersion !== grant.credentialVersion) {
      return errorResponse({ status: 403, code: ERROR_CODES.GRANT_REVOKED, message: 'Bound credential is no longer active and unexpired at the grant version.', requestId });
    }
  }
  const updated = { ...grant, status: GRANT_STATUS.ACTIVE };
  if (!(await store.transitionGrantStatus(grantId, GRANT_STATUS.SUSPENDED, GRANT_STATUS.ACTIVE))) {
    return grantChangedResponse(requestId);
  }
  await audit({ eventType: 'grant.resumed', outcome: 'allow', httpStatus: 200, taskId: grant.taskId, grantId, canonicalRepoId: grant.canonicalRepoId, routeMode: grant.routeMode });
  return jsonResponse(publicGrantView(updated, nowMs), { requestId }).response;
}
