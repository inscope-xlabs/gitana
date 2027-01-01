import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import { createMemoryStore } from '../src/adapters/memory-store.mjs';
import {
  buildControlSignatureString,
  bytesToBase64Url,
  decryptPatEnvelope,
  encryptPatEnvelope,
  hmacSha256Hex,
  randomBase64Url,
  randomBytes,
  sha256Hex,
  signRegistrationResponse,
} from '../src/crypto.mjs';
import { createRorgGateway } from '../src/gateway.mjs';
import { createGitHubReadOnlyAdapter } from '../src/github-adapter.mjs';
import { canonicalPathWithSortedQuery, normalizeRepoPath, parseStrictJson } from '../src/validation.mjs';

const ORIGIN = 'https://rorg-test.example.workers.dev';
const BASE_SHA = '7f9960135d0108d4baa778fa38fdc174de702597';
const OTHER_SHA = '0123456789abcdef0123456789abcdef01234567';
const PAT_1 = `github_pat_${'A'.repeat(40)}`;
const PAT_2 = `github_pat_${'B'.repeat(40)}`;

async function createTestHarness({
  gatewayId = 'gw_test_1',
  patTransferVerifier = undefined,
  startNowMs = 1_760_000_000_000,
} = {}) {
  let nowMs = startNowMs;
  const kekBytes = randomBytes(32);
  const bootstrapToken = randomBase64Url(32);
  const bootstrapTokenHash = await sha256Hex(bootstrapToken);
  const expectedAccountHash = await sha256Hex('cf_account_123');
  const controlKeyBytes = randomBytes(32);
  const controlKeyMaterial = bytesToBase64Url(controlKeyBytes);
  const controlKeyId = 'ck_test_1';
  const store = createMemoryStore();
  const upstreamCalls = [];

  const mockFetch = async (urlStr, init) => {
    const auth = new Headers(init?.headers).get('Authorization');
    upstreamCalls.push({ url: urlStr, method: init?.method, auth });
    const u = new URL(urlStr);

    if (u.pathname === '/repos/inscopexlabs/gitana') {
      return new Response(JSON.stringify({ full_name: 'inscopexlabs/gitana', private: true, default_branch: 'main' }), { status: 200 });
    }
    if (u.pathname === '/repos/octocat/hello-world') {
      return new Response(JSON.stringify({ full_name: 'octocat/hello-world', private: false, default_branch: 'main' }), { status: 200 });
    }
    if (u.pathname === '/repos/inscopexlabs/gitana/branches') {
      return new Response(JSON.stringify([{ name: 'main', commit: { sha: BASE_SHA }, protected: true }]), { status: 200 });
    }
    if (u.pathname === `/repos/inscopexlabs/gitana/commits/${BASE_SHA}`) {
      return new Response(JSON.stringify({ sha: BASE_SHA, commit: { message: 'baseline', committer: { date: '2026-12-25T00:00:00Z' }, tree: { sha: OTHER_SHA } }, parents: [] }), { status: 200 });
    }
    if (u.pathname === '/repos/inscopexlabs/gitana/contents') {
      return new Response(JSON.stringify([
        { name: 'src', path: 'src', type: 'dir', sha: '111' },
        { name: 'src-old', path: 'src-old', type: 'dir', sha: '222' },
        { name: 'secret.env', path: 'secret.env', type: 'file', size: 10, sha: '333' },
      ]), { status: 200 });
    }
    if (u.pathname === '/repos/inscopexlabs/gitana/contents/src') {
      return new Response(JSON.stringify([
        { name: 'App.kt', path: 'src/App.kt', type: 'file', sha: 'blob_sha_123' },
        { name: 'link.kt', path: 'src/link.kt', type: 'symlink', sha: 'link_blob' },
        { name: 'logo.bin', path: 'src/logo.bin', type: 'file', sha: 'blob_bin' },
      ]), { status: 200 });
    }
    if (u.pathname === '/repos/inscopexlabs/gitana/contents/src/link.kt') {
      // What GitHub returns for a symlink: the target's blob and content.
      return new Response(JSON.stringify({ type: 'file', path: 'src/link.kt', sha: 'target_blob', size: 6, encoding: 'base64', content: btoa('SECRET') }), { status: 200 });
    }
    if (u.pathname === '/repos/inscopexlabs/gitana/contents/src/logo.bin') {
      return new Response(JSON.stringify({ type: 'file', path: 'src/logo.bin', sha: 'blob_bin', size: 4, encoding: 'base64', content: btoa(String.fromCharCode(137, 0, 255, 10)) }), { status: 200 });
    }
    if (u.pathname === '/repos/octocat/hello-world/contents') {
      return new Response(JSON.stringify([{ name: 'README.md', path: 'README.md', type: 'file', sha: 'blob_pub_1' }]), { status: 200 });
    }
    if (u.pathname === '/repos/inscopexlabs/gitana/contents/src/App.kt') {
      const content = btoa('fun main() = Unit');
      return new Response(JSON.stringify({ type: 'file', path: 'src/App.kt', sha: 'blob_sha_123', size: 17, encoding: 'base64', content }), { status: 200 });
    }
    if (u.pathname === '/repos/octocat/hello-world/contents/README.md') {
      const content = btoa('Hello public repo!');
      return new Response(JSON.stringify({ type: 'file', path: 'README.md', sha: 'blob_pub_1', size: 18, encoding: 'base64', content }), { status: 200 });
    }
    if (u.pathname === '/repos/inscopexlabs/gitana/git/blobs/blob_sha_123') {
      return new Response('fun main() = Unit', { status: 200, headers: { 'Content-Length': '17' } });
    }
    return new Response(JSON.stringify({ message: 'Not Found' }), { status: 404 });
  };

  const provider = createGitHubReadOnlyAdapter({ fetchImpl: mockFetch });
  const gateway = createRorgGateway({
    store,
    secrets: { gatewayId, kekBytes, kekVersion: 'v1', bootstrapTokenHash, expectedAccountHash },
    provider,
    clock: () => nowMs,
    ...(patTransferVerifier ? { patTransferVerifier } : {}),
  });

  async function register() {
    const registrationNonce = randomBase64Url(16);
    const body = JSON.stringify({
      gatewayId,
      controlKeyId,
      controlKeyMaterial,
      clientLabel: 'Test Android',
      registrationNonce,
    });
    const res = await gateway.fetch(new Request(`${ORIGIN}/v1/admin/register`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${bootstrapToken}`, 'Content-Type': 'application/json' },
      body,
    }));
    const rawBody = await res.text();
    return { res, rawBody, registrationNonce };
  }

  async function signedAdmin(method, pathAndQuery, bodyObj = undefined, { nonce = randomBase64Url(16), tsOffsetSec = 0, rawBodyOverride = undefined } = {}) {
    const rawBody = rawBodyOverride !== undefined ? rawBodyOverride : (bodyObj !== undefined ? JSON.stringify(bodyObj) : '');
    const url = new URL(`${ORIGIN}${pathAndQuery}`);
    const timestamp = String(Math.floor(nowMs / 1000) + tsOffsetSec);
    const canonical = await buildControlSignatureString({
      method,
      pathWithSortedQuery: canonicalPathWithSortedQuery(url),
      timestamp,
      nonce,
      rawBody,
    });
    const sig = `v1=${await hmacSha256Hex(controlKeyBytes, canonical)}`;
    return gateway.fetch(new Request(url.toString(), {
      method,
      headers: {
        'Content-Type': 'application/json',
        'X-RORG-Key-Id': controlKeyId,
        'X-RORG-Timestamp': timestamp,
        'X-RORG-Nonce': nonce,
        'X-RORG-Signature': sig,
      },
      ...(method === 'GET' || method === 'HEAD' ? {} : { body: rawBody }),
    }));
  }

  return {
    gateway,
    store,
    kekBytes,
    controlKeyBytes,
    controlKeyId,
    bootstrapToken,
    expectedAccountHash,
    upstreamCalls,
    advanceSeconds: (s) => { nowMs += s * 1000; },
    register,
    signedAdmin,
  };
}

describe('RORG Gateway Core v1 — transport & health', () => {
  it('rejects plain HTTP and serves minimal /v1/health with security headers', async () => {
    const h = await createTestHarness();
    const httpRes = await h.gateway.fetch(new Request('http://rorg-test.example.workers.dev/v1/health'));
    assert.equal(httpRes.status, 400);

    const res = await h.gateway.fetch(new Request(`${ORIGIN}/v1/health`));
    assert.equal(res.status, 200);
    assert.equal(res.headers.get('Cache-Control'), 'no-store');
    assert.equal(res.headers.get('Referrer-Policy'), 'no-referrer');
    assert.equal(res.headers.get('X-Content-Type-Options'), 'nosniff');
    const json = await res.json();
    assert.deepEqual(json, { status: 'ok', apiVersion: 'v1', snapshotsSupported: false });
  });
});

describe('RORG Gateway Core v1 — registration & HMAC control plane', () => {
  it('signs 201 registration response per P1.2 §2.2 and blocks re-registration', async () => {
    const h = await createTestHarness();
    const badAuth = await h.gateway.fetch(new Request(`${ORIGIN}/v1/admin/register`, {
      method: 'POST',
      headers: { Authorization: 'Bearer wrong-token' },
      body: '{}',
    }));
    assert.equal(badAuth.status, 401);

    const { res, rawBody, registrationNonce } = await h.register();
    assert.equal(res.status, 201);
    const expectedSig = await signRegistrationResponse({
      controlKeyBytes: h.controlKeyBytes,
      timestamp: Number(res.headers.get('X-RORG-Timestamp')),
      registrationNonce,
      rawResponseBody: rawBody,
    });
    assert.equal(res.headers.get('X-RORG-Signature'), expectedSig);
    assert.equal(res.headers.get('X-RORG-Key-Id'), h.controlKeyId);

    const second = await h.register();
    assert.equal(second.res.status, 409);
    assert.equal(JSON.parse(second.rawBody).error.code, 'ALREADY_REGISTERED');
  });

  it('rejects missing headers, clock skew, replay nonce, and duplicate JSON keys', async () => {
    const h = await createTestHarness();
    await h.register();

    const missing = await h.gateway.fetch(new Request(`${ORIGIN}/v1/admin/identity`));
    assert.equal(missing.status, 401);

    const skewed = await h.signedAdmin('GET', '/v1/admin/identity', undefined, { tsOffsetSec: 301 });
    assert.equal(skewed.status, 401);

    const nonce = randomBase64Url(16);
    const first = await h.signedAdmin('GET', '/v1/admin/identity', undefined, { nonce });
    assert.equal(first.status, 200);
    const idJson = await first.json();
    assert.equal(idJson.cloudflareAccountHash, h.expectedAccountHash);
    assert.equal(idJson.capabilities.snapshotsSupported, false);

    const replay = await h.signedAdmin('GET', '/v1/admin/identity', undefined, { nonce });
    assert.equal(replay.status, 401);

    const dupJson = await h.signedAdmin('POST', '/v1/admin/repos/validate', undefined, {
      rawBodyOverride: '{"canonicalRepoId":"github:a/b","canonicalRepoId":"github:c/d"}',
    });
    assert.equal(dupJson.status, 400);
    assert.equal((await dupJson.json()).error.code, 'INVALID_REQUEST');
  });
});

describe('RORG Gateway Core v1 — provisioning, RIR-006, and RIR-009', () => {
  it('blocks live PAT transfer fail-closed by default (D-RORG-10, RIR-006)', async () => {
    const h = await createTestHarness();
    await h.register();

    const res = await h.signedAdmin('POST', '/v1/admin/credentials', {
      credentialId: 'cred_1',
      canonicalRepoId: 'github:inscopexlabs/gitana',
      displayName: 'gitana-ro',
      tokenType: 'fine_grained_pat',
      patValue: PAT_1,
      expectedPermissions: ['contents:read'],
      transferId: 'tx_1',
    });
    assert.equal(res.status, 403);
    assert.equal((await res.json()).error.code, 'PAT_VALIDATION_FAILED');
  });

  it('rejects classic PATs and enforces idempotency, immutability, version bump, and envelope AAD', async () => {
    const h = await createTestHarness({
      patTransferVerifier: async () => ({ ok: true, probeStatus: 'PASSED_PROBES' }),
    });
    await h.register();

    const classic = await h.signedAdmin('POST', '/v1/admin/credentials', {
      credentialId: 'cred_c',
      canonicalRepoId: 'github:inscopexlabs/gitana',
      displayName: 'classic',
      tokenType: 'fine_grained_pat',
      patValue: `ghp_${'x'.repeat(36)}`,
      expectedPermissions: ['contents:read'],
      transferId: 'tx_c',
    });
    assert.equal(classic.status, 400);
    assert.equal((await classic.json()).error.code, 'CLASSIC_PAT_REJECTED');

    const created = await h.signedAdmin('POST', '/v1/admin/credentials', {
      credentialId: 'cred_1',
      canonicalRepoId: 'github:inscopexlabs/gitana',
      displayName: 'gitana-ro',
      tokenType: 'fine_grained_pat',
      patValue: PAT_1,
      expectedPermissions: ['contents:read'],
      transferId: 'tx_1',
    });
    assert.equal(created.status, 201);
    const body = await created.json();
    assert.equal(body.credentialVersion, 1);
    assert.ok(!JSON.stringify(body).includes(PAT_1));

    // Stored envelope must be encrypted (not plaintext)
    const rawStored = await h.store.getCredential('cred_1');
    assert.ok(!rawStored.patCiphertext.includes(PAT_1));

    // Swapping canonicalRepoId on decrypt MUST fail AAD authentication
    await assert.rejects(() =>
      decryptPatEnvelope({
        kekBytes: h.kekBytes,
        kekVersion: rawStored.kekVersion,
        gatewayId: 'gw_test_1',
        credentialId: 'cred_1',
        canonicalRepoId: 'github:other/repo',
        wrappedDek: rawStored.wrappedDek,
        dekIv: rawStored.dekIv,
        patCiphertext: rawStored.patCiphertext,
        patIv: rawStored.patIv,
      }),
    );

    // Retry same transferId -> idempotent 201
    const retry = await h.signedAdmin('POST', '/v1/admin/credentials', {
      credentialId: 'cred_1',
      canonicalRepoId: 'github:inscopexlabs/gitana',
      displayName: 'gitana-ro',
      tokenType: 'fine_grained_pat',
      patValue: PAT_1,
      expectedPermissions: ['contents:read'],
      transferId: 'tx_1',
    });
    assert.equal(retry.status, 201);

    // Existing credentialId with NEW transferId -> 409 CREDENTIAL_EXISTS
    const dup = await h.signedAdmin('POST', '/v1/admin/credentials', {
      credentialId: 'cred_1',
      canonicalRepoId: 'github:inscopexlabs/gitana',
      displayName: 'gitana-ro',
      tokenType: 'fine_grained_pat',
      patValue: PAT_2,
      expectedPermissions: ['contents:read'],
      transferId: 'tx_2',
    });
    assert.equal(dup.status, 409);
    assert.equal((await dup.json()).error.code, 'CREDENTIAL_EXISTS');

    // PUT with different repo -> 409 REPO_MISMATCH
    const badPut = await h.signedAdmin('PUT', '/v1/admin/credentials/cred_1', {
      canonicalRepoId: 'github:evil/other',
      tokenType: 'fine_grained_pat',
      patValue: PAT_2,
    });
    assert.equal(badPut.status, 409);
    assert.equal((await badPut.json()).error.code, 'REPO_MISMATCH');

    // RIR-009: ungranted private read refused even after PAT is provisioned
    const ungranted = await h.gateway.fetch(new Request(`${ORIGIN}/v1/repo/file?path=src/App.kt`));
    assert.equal(ungranted.status, 401);
    assert.equal((await ungranted.json()).error.code, 'GRANT_MISSING');
  });
});

describe('RORG Gateway Core v1 — grants, data plane, and security invariants', () => {
  it('enforces grant validation, D-RORG-07, D-RORG-12, ambiguity, rotation, and revocation', async () => {
    const h = await createTestHarness({
      patTransferVerifier: async () => ({ ok: true, probeStatus: 'PASSED_PROBES' }),
    });
    await h.register();

    await h.signedAdmin('POST', '/v1/admin/credentials', {
      credentialId: 'cred_1',
      canonicalRepoId: 'github:inscopexlabs/gitana',
      displayName: 'p1',
      tokenType: 'fine_grained_pat',
      patValue: PAT_1,
      expectedPermissions: ['contents:read'],
      transferId: 'tx_1',
    });
    await h.signedAdmin('POST', '/v1/admin/credentials', {
      credentialId: 'cred_2',
      canonicalRepoId: 'github:inscopexlabs/gitana',
      displayName: 'p2',
      tokenType: 'fine_grained_pat',
      patValue: PAT_2,
      expectedPermissions: ['contents:read'],
      transferId: 'tx_2',
    });

    // Reject agentIdentity binding (D-RORG-07)
    const withAgent = await h.signedAdmin('POST', '/v1/admin/grants', {
      taskId: 'task_1',
      agentIdentity: 'agent_x',
      repository: { provider: 'github', owner: 'inscopexlabs', repo: 'gitana' },
      visibility: 'private',
      credentialSelection: { mode: 'explicit', credentialId: 'cred_1' },
      baseSha: BASE_SHA,
      allowedPaths: ['src'],
      routeMode: 'direct',
    });
    assert.equal(withAgent.status, 400);

    // Reject write permission
    const withWrite = await h.signedAdmin('POST', '/v1/admin/grants', {
      taskId: 'task_1',
      repository: { provider: 'github', owner: 'inscopexlabs', repo: 'gitana' },
      visibility: 'private',
      credentialSelection: { mode: 'explicit', credentialId: 'cred_1' },
      baseSha: BASE_SHA,
      allowedPaths: ['src'],
      routeMode: 'direct',
      permissions: ['write'],
    });
    assert.equal(withWrite.status, 400);
    assert.equal((await withWrite.json()).error.code, 'WRITE_NOT_PERMITTED');

    // Reject Class B link TTL > 24 h (D-RORG-12, ADD-RORG-003)
    const longLink = await h.signedAdmin('POST', '/v1/admin/grants', {
      taskId: 'task_1',
      repository: { provider: 'github', owner: 'inscopexlabs', repo: 'gitana' },
      visibility: 'private',
      credentialSelection: { mode: 'explicit', credentialId: 'cred_1' },
      baseSha: BASE_SHA,
      allowedPaths: ['src'],
      routeMode: 'link',
      ttlSeconds: 86_401,
    });
    assert.equal(longLink.status, 400);

    // Ambiguous inherit -> 409 CREDENTIAL_AMBIGUOUS
    const amb = await h.signedAdmin('POST', '/v1/admin/grants', {
      taskId: 'task_1',
      repository: { provider: 'github', owner: 'inscopexlabs', repo: 'gitana' },
      visibility: 'private',
      credentialSelection: { mode: 'inherit' },
      baseSha: BASE_SHA,
      allowedPaths: ['src'],
      routeMode: 'direct',
    });
    assert.equal(amb.status, 409);
    assert.equal((await amb.json()).error.code, 'CREDENTIAL_AMBIGUOUS');

    // Create valid direct grant bound to cred_1 v1
    const gRes = await h.signedAdmin('POST', '/v1/admin/grants', {
      taskId: 'task_1',
      repository: { provider: 'github', owner: 'inscopexlabs', repo: 'gitana' },
      visibility: 'private',
      credentialSelection: { mode: 'explicit', credentialId: 'cred_1' },
      baseSha: BASE_SHA,
      allowedPaths: ['src'],
      routeMode: 'direct',
      ttlSeconds: 600,
    });
    assert.equal(gRes.status, 201);
    const grant = await gRes.json();

    // Mutation method and override header -> 405
    const postRes = await h.gateway.fetch(new Request(`${ORIGIN}/v1/repo/file?path=src/App.kt`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${grant.grantToken}` },
    }));
    assert.equal(postRes.status, 405);
    const overrideRes = await h.gateway.fetch(new Request(`${ORIGIN}/v1/repo/file?path=src/App.kt`, {
      method: 'GET',
      headers: { Authorization: `Bearer ${grant.grantToken}`, 'X-HTTP-Method-Override': 'DELETE' },
    }));
    assert.equal(overrideRes.status, 405);

    // Path scope & traversal protection (src must NOT match src-old)
    for (const badPath of ['src-old/App.kt', '../etc/passwd', 'src/%2e%2e/secret.env', 'src\\App.kt', 'secret.env']) {
      const r = await h.gateway.fetch(new Request(`${ORIGIN}/v1/repo/file?path=${badPath}`, {
        headers: { Authorization: `Bearer ${grant.grantToken}` },
      }));
      assert.ok(r.status === 400 || r.status === 403, `Expected 400/403 for ${badPath}, got ${r.status}`);
    }

    // Tree listing must not leak sibling src-old or secret.env
    const treeRes = await h.gateway.fetch(new Request(`${ORIGIN}/v1/repo/tree`, {
      headers: { Authorization: `Bearer ${grant.grantToken}` },
    }));
    assert.equal(treeRes.status, 200);
    const treeJson = await treeRes.json();
    assert.deepEqual(treeJson.entries.map((e) => e.name), ['src']);

    // Commit SHA mismatch -> 403; exact match -> 200
    const badShaRes = await h.gateway.fetch(new Request(`${ORIGIN}/v1/repo/commits/${OTHER_SHA}`, {
      headers: { Authorization: `Bearer ${grant.grantToken}` },
    }));
    assert.equal(badShaRes.status, 403);
    const okShaRes = await h.gateway.fetch(new Request(`${ORIGIN}/v1/repo/commits/${BASE_SHA}`, {
      headers: { Authorization: `Bearer ${grant.grantToken}` },
    }));
    assert.equal(okShaRes.status, 200);

    // JSON file read with content-trust headers & sha256
    const fileRes = await h.gateway.fetch(new Request(`${ORIGIN}/v1/repo/file?path=src/App.kt`, {
      headers: { Authorization: `Bearer ${grant.grantToken}` },
    }));
    assert.equal(fileRes.status, 200);
    assert.equal(fileRes.headers.get('X-RORG-Content-Trust'), 'untrusted');
    const fileJson = await fileRes.json();
    assert.equal(fileJson.content, 'fun main() = Unit');
    assert.equal(fileJson.contentTrust, 'untrusted');
    assert.equal(fileJson.sha256, await sha256Hex('fun main() = Unit'));

    // Raw file stream with X-RORG-Blob-SHA and attachment disposition
    const rawRes = await h.gateway.fetch(new Request(`${ORIGIN}/v1/repo/file?path=src/App.kt&format=raw`, {
      headers: { Authorization: `Bearer ${grant.grantToken}` },
    }));
    assert.equal(rawRes.status, 200);
    assert.equal(rawRes.headers.get('X-RORG-Blob-SHA'), 'blob_sha_123');
    assert.equal(rawRes.headers.get('X-RORG-Base-SHA'), BASE_SHA);
    assert.equal(rawRes.headers.get('Content-Disposition'), 'attachment');
    assert.equal(await rawRes.text(), 'fun main() = Unit');

    // Snapshot deferred -> 501
    const snapRes = await h.gateway.fetch(new Request(`${ORIGIN}/v1/repo/snapshot`, {
      headers: { Authorization: `Bearer ${grant.grantToken}` },
    }));
    assert.equal(snapRes.status, 501);
    assert.equal((await snapRes.json()).error.code, 'SNAPSHOT_DEFERRED');

    // Direct token on /v1/l/* -> 403 ROUTE_MISMATCH
    const crossRoute = await h.gateway.fetch(new Request(`${ORIGIN}/v1/l/${grant.grantToken}/info`));
    assert.equal(crossRoute.status, 403);
    assert.equal((await crossRoute.json()).error.code, 'ROUTE_MISMATCH');

    // Suspend -> 403 GRANT_SUSPENDED, Resume -> 200
    assert.equal((await h.signedAdmin('POST', `/v1/admin/grants/${grant.grantId}/suspend`)).status, 200);
    const suspendedRead = await h.gateway.fetch(new Request(`${ORIGIN}/v1/repo/info`, {
      headers: { Authorization: `Bearer ${grant.grantToken}` },
    }));
    assert.equal(suspendedRead.status, 403);
    assert.equal((await suspendedRead.json()).error.code, 'GRANT_SUSPENDED');
    assert.equal((await h.signedAdmin('POST', `/v1/admin/grants/${grant.grantId}/resume`)).status, 200);

    // Rotating cred_1 increments version & revokes old grant
    const rotRes = await h.signedAdmin('PUT', '/v1/admin/credentials/cred_1', {
      canonicalRepoId: 'github:inscopexlabs/gitana',
      tokenType: 'fine_grained_pat',
      patValue: PAT_2,
    });
    assert.equal(rotRes.status, 200);
    const rotJson = await rotRes.json();
    assert.equal(rotJson.credentialVersion, 2);
    assert.equal(rotJson.revokedGrants, 1);

    const postRotRead = await h.gateway.fetch(new Request(`${ORIGIN}/v1/repo/info`, {
      headers: { Authorization: `Bearer ${grant.grantToken}` },
    }));
    assert.equal(postRotRead.status, 403);
    assert.equal((await postRotRead.json()).error.code, 'GRANT_REVOKED');

    // Revoke cred_1 wipes ciphertext
    const revRes = await h.signedAdmin('POST', '/v1/admin/credentials/cred_1/revoke');
    assert.equal(revRes.status, 200);
    const tombstone = await h.store.getCredential('cred_1');
    assert.equal(tombstone.patCiphertext, null);
    assert.equal(tombstone.wrappedDek, null);

    // Zero secrets in audit events
    const auditDump = JSON.stringify(h.store.auditEvents);
    assert.ok(!auditDump.includes(PAT_1));
    assert.ok(!auditDump.includes(PAT_2));
    assert.ok(!auditDump.includes(grant.grantToken));
  });

  it('serves public repos anonymously and enforces RORG-LINK expiry & log redaction', async () => {
    const h = await createTestHarness();
    await h.register();

    const gRes = await h.signedAdmin('POST', '/v1/admin/grants', {
      taskId: 'task_pub',
      repository: { provider: 'github', owner: 'octocat', repo: 'hello-world' },
      visibility: 'public',
      credentialSelection: { mode: 'none' },
      baseSha: BASE_SHA,
      allowedPaths: ['README.md'],
      routeMode: 'link',
      ttlSeconds: 900,
    });
    assert.equal(gRes.status, 201);
    const grant = await gRes.json();
    const linkToken = grant.linkBaseUrl.split('/v1/l/')[1];
    assert.equal(grant.grantToken, undefined);

    // Authorization header forbidden on RORG-LINK
    const mixed = await h.gateway.fetch(new Request(`${grant.linkBaseUrl}/info`, {
      headers: { Authorization: 'Bearer anything' },
    }));
    assert.equal(mixed.status, 401);

    // Read public file anonymously (upstream Authorization must be null)
    const fileRes = await h.gateway.fetch(new Request(`${grant.linkBaseUrl}/file?path=README.md`));
    assert.equal(fileRes.status, 200);
    assert.equal((await fileRes.json()).content, 'Hello public repo!');
    const pubCall = h.upstreamCalls.find((c) => c.url.includes('octocat/hello-world'));
    assert.equal(pubCall.auth, null);

    // Link token MUST never appear in audit logs
    const auditDump = JSON.stringify(h.store.auditEvents);
    assert.ok(!auditDump.includes(linkToken));

    // Expire at t+901s
    h.advanceSeconds(901);
    const expired = await h.gateway.fetch(new Request(`${grant.linkBaseUrl}/info`));
    assert.equal(expired.status, 403);
    assert.equal((await expired.json()).error.code, 'GRANT_EXPIRED');
  });

  it('rejects double-encoded traversal and duplicate JSON keys directly', () => {
    assert.equal(normalizeRepoPath('%252e%252e/secret').ok, false);
    assert.equal(normalizeRepoPath('a/b/../../c').ok, false);
    assert.equal(normalizeRepoPath('dir/\u0000file').ok, false);
    assert.equal(parseStrictJson('{"a":1,"a":2}').ok, false);
    assert.equal(parseStrictJson('{"a":{"b":1,"b":2}}').ok, false);
    assert.equal(parseStrictJson('{"a":1,"b":2}').ok, true);
  });

  it('round-trips envelope encryption and fails on cross-gateway replay', async () => {
    const kekBytes = randomBytes(32);
    const env = await encryptPatEnvelope({
      kekBytes,
      kekVersion: 'v1',
      gatewayId: 'gw_a',
      credentialId: 'cred_1',
      canonicalRepoId: 'github:owner/repo',
      patPlaintext: PAT_1,
    });
    const decrypted = await decryptPatEnvelope({
      kekBytes,
      gatewayId: 'gw_a',
      credentialId: 'cred_1',
      canonicalRepoId: 'github:owner/repo',
      ...env,
    });
    assert.equal(decrypted, PAT_1);

    await assert.rejects(() =>
      decryptPatEnvelope({
        kekBytes,
        gatewayId: 'gw_b',
        credentialId: 'cred_1',
        canonicalRepoId: 'github:owner/repo',
        ...env,
      }),
    );
  });
});

describe('RORG Gateway Core v1 — M1 close-out regressions', () => {
  const credentialBody = {
    credentialId: 'cred_a',
    canonicalRepoId: 'github:inscopexlabs/gitana',
    tokenType: 'fine_grained_pat',
    patValue: PAT_1,
    transferId: 'tx_a',
  };

  async function setup(verifier) {
    const h = await createTestHarness({ patTransferVerifier: verifier });
    await h.register();
    assert.equal((await h.signedAdmin('POST', '/v1/admin/credentials', credentialBody)).status, 201);
    const res = await h.signedAdmin('POST', '/v1/admin/grants', {
      taskId: 'task_1',
      repository: { provider: 'github', owner: 'inscopexlabs', repo: 'gitana' },
      visibility: 'private',
      credentialSelection: { mode: 'explicit', credentialId: 'cred_a' },
      baseSha: BASE_SHA,
      allowedPaths: ['src'],
      routeMode: 'direct',
    });
    assert.equal(res.status, 201);
    const { grantToken } = await res.json();
    const read = (query) => h.gateway.fetch(new Request(`${ORIGIN}/v1/repo/file?${query}`, {
      headers: { Authorization: `Bearer ${grantToken}` },
    }));
    return { h, read };
  }

  const pass = async () => ({ ok: true, probeStatus: 'PASSED_PROBES' });

  it('refuses symlinks in both formats', async () => {
    const { read } = await setup(pass);
    for (const query of ['path=src/link.kt', 'path=src/link.kt&format=raw']) {
      const res = await read(query);
      assert.equal(res.status, 403);
      const body = await res.text();
      assert.match(body, /PATH_FORBIDDEN/);
      assert.doesNotMatch(body, /SECRET/);
    }
  });

  it('returns binary files as unaltered bytes', async () => {
    const { read } = await setup(pass);
    const res = await read('path=src/logo.bin');
    assert.equal(res.status, 200);
    assert.equal(res.headers.get('Content-Type'), 'application/octet-stream');
    assert.equal(res.headers.get('X-RORG-Blob-SHA'), 'blob_bin');
    assert.deepEqual([...new Uint8Array(await res.arrayBuffer())], [137, 0, 255, 10]);
  });

  it('re-runs the gate on validate and revokes grants when it fails', async () => {
    let ok = true;
    const { h, read } = await setup(async () => ({ ok }));
    assert.equal((await read('path=src/App.kt')).status, 200);
    ok = false;
    const refused = await h.signedAdmin('POST', '/v1/admin/credentials/cred_a/validate', {});
    assert.equal(refused.status, 403);
    assert.equal((await read('path=src/App.kt')).status, 403);
    ok = true;
    const restored = await h.signedAdmin('POST', '/v1/admin/credentials/cred_a/validate', {});
    assert.equal(restored.status, 200);
    // Restoring the credential does not restore revoked grants.
    assert.equal((await read('path=src/App.kt')).status, 403);
  });

  it('deduplicates retried PUT credential rotations by transferId', async () => {
    const { h } = await setup(pass);
    const first = await h.signedAdmin('PUT', '/v1/admin/credentials/cred_a', {
      canonicalRepoId: 'github:inscopexlabs/gitana',
      tokenType: 'fine_grained_pat',
      patValue: PAT_2,
      transferId: 'tx_rot_1',
    });
    assert.equal(first.status, 200);
    const firstBody = await first.json();
    assert.equal(firstBody.credentialVersion, 2);

    const retry = await h.signedAdmin('PUT', '/v1/admin/credentials/cred_a', {
      canonicalRepoId: 'github:inscopexlabs/gitana',
      tokenType: 'fine_grained_pat',
      patValue: PAT_2,
      transferId: 'tx_rot_1',
    });
    assert.equal(retry.status, 200);
    const retryBody = await retry.json();
    assert.equal(retryBody.credentialVersion, 2);
    assert.deepEqual(retryBody, firstBody);

    const list = await h.signedAdmin('GET', '/v1/admin/credentials');
    assert.equal(list.status, 200);
    const creds = (await list.json()).credentials;
    assert.equal(creds.find((c) => c.credentialId === 'cred_a').credentialVersion, 2);
  });

  it('Issue 8: refuses PUT reactivation of a revoked credential', async () => {
    const { h } = await setup(pass);
    const rev = await h.signedAdmin('POST', '/v1/admin/credentials/cred_a/revoke', {});
    assert.equal(rev.status, 200);

    const reactivate = await h.signedAdmin('PUT', '/v1/admin/credentials/cred_a', {
      canonicalRepoId: 'github:inscopexlabs/gitana',
      tokenType: 'fine_grained_pat',
      patValue: PAT_2,
      transferId: 'tx_reactivate',
    });
    assert.equal(reactivate.status, 403);
    assert.equal((await reactivate.json()).error.code, 'GRANT_REVOKED');

    const stored = await h.store.getCredential('cred_a');
    assert.equal(stored.status, 'REVOKED');
    assert.equal(stored.patCiphertext, null);
  });

  it('Issue 13: unauthenticated floods are rate-limited without exhausting authenticated admin quota', async () => {
    const h = await createTestHarness();
    await h.register();

    let saw429 = false;
    for (let i = 0; i < 35; i++) {
      const r = await h.gateway.fetch(new Request(`${ORIGIN}/v1/admin/identity`, {
        method: 'GET',
        headers: {
          'CF-Connecting-IP': '203.0.113.10',
          'X-RORG-Key-Id': 'ck_attacker',
          'X-RORG-Timestamp': String(Math.floor(1_760_000_000_000 / 1000)),
          'X-RORG-Nonce': `attacker_nonce_${String(i).padStart(8, '0')}`,
          'X-RORG-Signature': 'v1=' + '0'.repeat(64),
        },
      }));
      if (r.status === 429) saw429 = true;
    }
    assert.equal(saw429, true, 'Unauthenticated flood must still hit rate limit');

    // Authenticated owner request must NOT be blocked by attacker's flood.
    const ownerRes = await h.signedAdmin('GET', '/v1/admin/identity');
    assert.equal(ownerRes.status, 200);
  });
});

describe('RORG Gateway Core v1 — Phase 6 task-scoped authorization', () => {
  const pass = async () => ({ ok: true, probeStatus: 'PASSED_PROBES' });

  it('rejects expired credentials on grant creation (explicit & inherit) and resume', async () => {
    const h = await createTestHarness({ patTransferVerifier: pass });
    await h.register();

    const soonExpiry = new Date(1_760_000_000_000 + 60_000).toISOString();
    const prov = await h.signedAdmin('POST', '/v1/admin/credentials', {
      credentialId: 'cred_exp',
      canonicalRepoId: 'github:inscopexlabs/gitana',
      tokenType: 'fine_grained_pat',
      patValue: PAT_1,
      expiresAt: soonExpiry,
      transferId: 'tx_exp',
    });
    assert.equal(prov.status, 201);

    const gRes = await h.signedAdmin('POST', '/v1/admin/grants', {
      taskId: 'task_exp',
      repository: { provider: 'github', owner: 'inscopexlabs', repo: 'gitana' },
      visibility: 'private',
      credentialSelection: { mode: 'explicit', credentialId: 'cred_exp' },
      baseSha: BASE_SHA,
      allowedPaths: ['src'],
      routeMode: 'direct',
      ttlSeconds: 3600,
    });
    assert.equal(gRes.status, 201);
    const grant = await gRes.json();
    assert.equal((await h.signedAdmin('POST', `/v1/admin/grants/${grant.grantId}/suspend`)).status, 200);

    // Advance past credential expiry (61 s), grant itself still has ~3539 s left.
    h.advanceSeconds(61);

    const resumeRes = await h.signedAdmin('POST', `/v1/admin/grants/${grant.grantId}/resume`);
    assert.equal(resumeRes.status, 403);
    assert.equal((await resumeRes.json()).error.code, 'GRANT_REVOKED');

    for (const sel of [{ mode: 'explicit', credentialId: 'cred_exp' }, { mode: 'inherit' }]) {
      const denied = await h.signedAdmin('POST', '/v1/admin/grants', {
        taskId: 'task_exp_2',
        repository: { provider: 'github', owner: 'inscopexlabs', repo: 'gitana' },
        visibility: 'private',
        credentialSelection: sel,
        baseSha: BASE_SHA,
        allowedPaths: ['src'],
        routeMode: 'direct',
      });
      assert.equal(denied.status, 403);
      assert.equal((await denied.json()).error.code, 'PAT_VALIDATION_FAILED');
    }
  });

  it('enforces D-RORG-07 (no agentIdentity), D-RORG-12 (<=900s link), and taskId list filtering', async () => {
    const h = await createTestHarness();
    await h.register();

    const withAgent = await h.signedAdmin('POST', '/v1/admin/grants', {
      taskId: 'task_a',
      agentIdentity: 'agent-123',
      repository: { provider: 'github', owner: 'octocat', repo: 'hello-world' },
      visibility: 'public',
      credentialSelection: { mode: 'none' },
      baseSha: BASE_SHA,
      allowedPaths: ['README.md'],
      routeMode: 'direct',
    });
    assert.equal(withAgent.status, 400);

    const badLinkTtl = await h.signedAdmin('POST', '/v1/admin/grants', {
      taskId: 'task_a',
      repository: { provider: 'github', owner: 'octocat', repo: 'hello-world' },
      visibility: 'public',
      credentialSelection: { mode: 'none' },
      baseSha: BASE_SHA,
      allowedPaths: ['README.md'],
      routeMode: 'link',
      ttlSeconds: 86_401,
    });
    assert.equal(badLinkTtl.status, 400);

    const g1 = await h.signedAdmin('POST', '/v1/admin/grants', {
      taskId: 'task_alpha',
      repository: { provider: 'github', owner: 'octocat', repo: 'hello-world' },
      visibility: 'public',
      credentialSelection: { mode: 'none' },
      baseSha: BASE_SHA,
      allowedPaths: ['README.md'],
      routeMode: 'direct',
    });
    assert.equal(g1.status, 201);
    const g2 = await h.signedAdmin('POST', '/v1/admin/grants', {
      taskId: 'task_beta',
      repository: { provider: 'github', owner: 'octocat', repo: 'hello-world' },
      visibility: 'public',
      credentialSelection: { mode: 'none' },
      baseSha: BASE_SHA,
      allowedPaths: ['README.md'],
      routeMode: 'link',
      ttlSeconds: 300,
    });
    assert.equal(g2.status, 201);

    const alphaOnly = await h.signedAdmin('GET', '/v1/admin/grants?taskId=task_alpha');
    assert.equal(alphaOnly.status, 200);
    const grants = (await alphaOnly.json()).grants;
    assert.equal(grants.length, 1);
    assert.equal(grants[0].taskId, 'task_alpha');
    assert.equal(grants[0].grantToken, undefined);
  });

  it('idempotently revokes grants and blocks resume after revoke', async () => {
    const h = await createTestHarness();
    await h.register();

    const gRes = await h.signedAdmin('POST', '/v1/admin/grants', {
      taskId: 'task_rev',
      repository: { provider: 'github', owner: 'octocat', repo: 'hello-world' },
      visibility: 'public',
      credentialSelection: { mode: 'none' },
      baseSha: BASE_SHA,
      allowedPaths: ['README.md'],
      routeMode: 'direct',
    });
    assert.equal(gRes.status, 201);
    const grant = await gRes.json();

    assert.equal((await h.signedAdmin('POST', `/v1/admin/grants/${grant.grantId}/revoke`)).status, 200);
    const secondRevoke = await h.signedAdmin('POST', `/v1/admin/grants/${grant.grantId}/revoke`);
    assert.equal(secondRevoke.status, 200);
    assert.equal((await secondRevoke.json()).status, 'revoked');

    const resumeRes = await h.signedAdmin('POST', `/v1/admin/grants/${grant.grantId}/resume`);
    assert.equal(resumeRes.status, 403);
    assert.equal((await resumeRes.json()).error.code, 'GRANT_REVOKED');

    const validateRes = await h.signedAdmin('POST', `/v1/admin/grants/${grant.grantId}/validate`);
    assert.equal(validateRes.status, 200);
    assert.equal((await validateRes.json()).valid, false);
  });

  it('never lets a concurrent resume undo a revoke, and filters lists on effective status', async () => {
    const h = await createTestHarness();
    await h.register();
    const gRes = await h.signedAdmin('POST', '/v1/admin/grants', {
      taskId: 'task_race',
      repository: { provider: 'github', owner: 'octocat', repo: 'hello-world' },
      visibility: 'public',
      credentialSelection: { mode: 'none' },
      baseSha: BASE_SHA,
      allowedPaths: ['README.md'],
      routeMode: 'direct',
    });
    const { grantId } = await gRes.json();
    await h.signedAdmin('POST', `/v1/admin/grants/${grantId}/suspend`);

    // Revoke lands between the resume's read and its write.
    const original = h.store.transitionGrantStatus.bind(h.store);
    h.store.transitionGrantStatus = async (...args) => {
      const g = await h.store.getGrantById(grantId);
      await h.store.saveGrant({ ...g, status: 'REVOKED' });
      return original(...args);
    };
    const resumed = await h.signedAdmin('POST', `/v1/admin/grants/${grantId}/resume`);
    assert.equal(resumed.status, 403);
    assert.equal((await h.store.getGrantById(grantId)).status, 'REVOKED');

    const listed = await (await h.signedAdmin('GET', '/v1/admin/grants?status=revoked')).json();
    assert.equal(listed.grants.length, 1);
    const g = await h.store.getGrantById(grantId);
    await h.store.saveGrant({ ...g, status: 'ACTIVE', expiresAt: '2000-01-01T00:00:00Z' });
    const active = await (await h.signedAdmin('GET', '/v1/admin/grants?status=active')).json();
    assert.equal(active.grants.length, 0);
    const expired = await (await h.signedAdmin('GET', '/v1/admin/grants?status=expired')).json();
    assert.equal(expired.grants.length, 1);
  });
});

describe('RORG Gateway Core v1 — Phase 8 agent access parity', () => {
  it('enforces SNAPSHOT_DEFERRED, untrusted headers, cross-route denial, and link redaction on RORG-LINK', async () => {
    const h = await createTestHarness();
    await h.register();

    const gRes = await h.signedAdmin('POST', '/v1/admin/grants', {
      taskId: 'task_p8_link',
      repository: { provider: 'github', owner: 'octocat', repo: 'hello-world' },
      visibility: 'public',
      credentialSelection: { mode: 'none' },
      baseSha: BASE_SHA,
      allowedPaths: ['README.md'],
      routeMode: 'link',
      ttlSeconds: 600,
    });
    assert.equal(gRes.status, 201);
    const grant = await gRes.json();
    const linkToken = grant.linkBaseUrl.split('/v1/l/')[1];

    // Link token rejected on /v1/repo/* direct plane (ROUTE_MISMATCH)
    const crossRoute = await h.gateway.fetch(new Request(`${ORIGIN}/v1/repo/info`, {
      headers: { Authorization: `Bearer ${linkToken}` },
    }));
    assert.equal(crossRoute.status, 403);
    assert.equal((await crossRoute.json()).error.code, 'ROUTE_MISMATCH');

    // /v1/l/{token}/info, /tree, /file carry X-RORG-Content-Trust: untrusted
    for (const suffix of ['/info', '/tree', '/file?path=README.md']) {
      const r = await h.gateway.fetch(new Request(`${grant.linkBaseUrl}${suffix}`));
      assert.equal(r.status, 200, `Expected 200 for ${suffix}, got ${r.status}`);
      assert.equal(r.headers.get('X-RORG-Content-Trust'), 'untrusted');
      const body = await r.json();
      assert.equal(body.contentTrust, 'untrusted');
    }

    // /v1/l/{token}/snapshot -> 501 SNAPSHOT_DEFERRED (P8.3, D-RORG-03 B)
    const snap = await h.gateway.fetch(new Request(`${grant.linkBaseUrl}/snapshot`));
    assert.equal(snap.status, 501);
    assert.equal((await snap.json()).error.code, 'SNAPSHOT_DEFERRED');

    // Denied path and invalid token on link route must redact /v1/l/<REDACTED>/ in audit log
    const invalidLink = await h.gateway.fetch(new Request(`${ORIGIN}/v1/l/rorg_l_bogus_secret_999/info`));
    assert.equal(invalidLink.status, 401);
    const deniedPath = await h.gateway.fetch(new Request(`${grant.linkBaseUrl}/file?path=secret.env`));
    assert.equal(deniedPath.status, 403);

    const auditDump = JSON.stringify(h.store.auditEvents);
    assert.ok(!auditDump.includes(linkToken));
    assert.ok(!auditDump.includes('rorg_l_bogus_secret_999'));
    assert.ok(auditDump.includes('/v1/l/<REDACTED>/'));
  });
});

