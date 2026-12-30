import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import { createMemoryStore } from '../src/adapters/memory-store.mjs';
import {
  buildControlSignatureString,
  bytesToBase64Url,
  encryptPatEnvelope,
  hmacSha256Hex,
  randomBase64Url,
  randomBytes,
  sha256Hex,
  signRegistrationResponse,
} from '../src/crypto.mjs';
import { createRorgGateway } from '../src/gateway.mjs';
import { createGitHubReadOnlyAdapter } from '../src/github-adapter.mjs';
import { createGitHubPatVerifier } from '../src/pat-verifier.mjs';
import { canonicalPathWithSortedQuery } from '../src/validation.mjs';

const ORIGIN_A = 'https://rorg-a.example.workers.dev';
const ORIGIN_B = 'https://rorg-b.example.workers.dev';
const BASE_SHA = '7f9960135d0108d4baa778fa38fdc174de702597';
const PAT_1 = `github_pat_${'C'.repeat(40)}`;
const PAT_2 = `github_pat_${'D'.repeat(40)}`;

async function createHarness({
  origin = ORIGIN_A,
  gatewayId = 'gw_sec_a',
  store = createMemoryStore(),
  patTransferVerifier = async () => ({ ok: true, probeStatus: 'PASSED_PROBES' }),
  startNowMs = 1_760_000_000_000,
} = {}) {
  let nowMs = startNowMs;
  const kekBytes = randomBytes(32);
  const bootstrapToken = randomBase64Url(32);
  const bootstrapTokenHash = await sha256Hex(bootstrapToken);
  const expectedAccountHash = await sha256Hex('cf_account_sec');
  const controlKeyBytes = randomBytes(32);
  const controlKeyMaterial = bytesToBase64Url(controlKeyBytes);
  const controlKeyId = `ck_${gatewayId}`;

  const mockFetch = async (urlStr) => {
    const u = new URL(urlStr);
    if (u.pathname === '/repos/inscopexlabs/private-sec') {
      return Response.json({ full_name: 'inscopexlabs/private-sec', private: true, default_branch: 'main' });
    }
    if (u.pathname === '/repos/octocat/hello-world') {
      return Response.json({ full_name: 'octocat/hello-world', private: false, default_branch: 'main' });
    }
    if (u.pathname === '/repos/inscopexlabs/private-sec/contents') {
      return Response.json([
        { name: 'src', path: 'src', type: 'dir', sha: '111' },
        { name: 'src-old', path: 'src-old', type: 'dir', sha: '222' },
        { name: 'secret.env', path: 'secret.env', type: 'file', size: 12, sha: '333' },
      ]);
    }
    if (u.pathname === '/repos/inscopexlabs/private-sec/contents/src') {
      return Response.json([
        { name: 'Main.kt', path: 'src/Main.kt', type: 'file', sha: 'blob_main' },
      ]);
    }
    if (u.pathname === '/repos/inscopexlabs/private-sec/contents/src/Main.kt') {
      return Response.json({
        type: 'file',
        path: 'src/Main.kt',
        sha: 'blob_main',
        size: 16,
        encoding: 'base64',
        content: btoa('fun main() = 1\n'),
      });
    }
    if (u.pathname === '/repos/inscopexlabs/private-sec/git/blobs/blob_main') {
      return new Response('fun main() = 1\n', { status: 200, headers: { 'Content-Length': '15' } });
    }
    return Response.json({ message: 'Not Found' }, { status: 404 });
  };

  const gateway = createRorgGateway({
    store,
    secrets: { gatewayId, kekBytes, kekVersion: 'v1', bootstrapTokenHash, expectedAccountHash },
    provider: createGitHubReadOnlyAdapter({ fetchImpl: mockFetch }),
    clock: () => nowMs,
    patTransferVerifier,
  });

  async function register() {
    const registrationNonce = randomBase64Url(16);
    const res = await gateway.fetch(new Request(`${origin}/v1/admin/register`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${bootstrapToken}`, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        gatewayId,
        controlKeyId,
        controlKeyMaterial,
        clientLabel: 'Phase9 Security Suite',
        registrationNonce,
      }),
    }));
    const rawBody = await res.text();
    return { res, rawBody, registrationNonce };
  }

  async function signedAdmin(method, pathAndQuery, bodyObj = undefined, {
    nonce = randomBase64Url(16),
    tsOffsetSec = 0,
    bodyOverride = undefined,
    signBodyOverride = undefined,
  } = {}) {
    const rawBody = bodyOverride !== undefined
      ? bodyOverride
      : (bodyObj !== undefined ? JSON.stringify(bodyObj) : '');
    const signBody = signBodyOverride !== undefined ? signBodyOverride : rawBody;
    const url = new URL(`${origin}${pathAndQuery}`);
    const timestamp = String(Math.floor(nowMs / 1000) + tsOffsetSec);
    const canonical = await buildControlSignatureString({
      method,
      pathWithSortedQuery: canonicalPathWithSortedQuery(url),
      timestamp,
      nonce,
      rawBody: signBody,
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

  async function provisionPrivateCred(credentialId = 'cred_sec_1', patValue = PAT_1) {
    const res = await signedAdmin('POST', '/v1/admin/credentials', {
      credentialId,
      canonicalRepoId: 'github:inscopexlabs/private-sec',
      displayName: 'sec-ro',
      tokenType: 'fine_grained_pat',
      patValue,
      expectedPermissions: ['contents:read'],
      transferId: `tx_${credentialId}_${randomBase64Url(6)}`,
    });
    assert.equal(res.status, 201);
    return res.json();
  }

  async function createGrant({ routeMode = 'direct', ttlSeconds = 600, allowedPaths = ['src'] } = {}) {
    const res = await signedAdmin('POST', '/v1/admin/grants', {
      taskId: `task_${randomBase64Url(6)}`,
      repository: { provider: 'github', owner: 'inscopexlabs', repo: 'private-sec' },
      visibility: 'private',
      credentialSelection: { mode: 'explicit', credentialId: 'cred_sec_1' },
      baseSha: BASE_SHA,
      allowedPaths,
      routeMode,
      ttlSeconds,
    });
    assert.equal(res.status, 201);
    return res.json();
  }

  return {
    gateway,
    store,
    kekBytes,
    bootstrapToken,
    controlKeyBytes,
    advanceSeconds: (s) => { nowMs += s * 1000; },
    register,
    signedAdmin,
    provisionPrivateCred,
    createGrant,
  };
}

function assertSecurityHeaders(res, { expectUntrusted = false } = {}) {
  assert.equal(res.headers.get('Cache-Control'), 'no-store');
  assert.equal(res.headers.get('Referrer-Policy'), 'no-referrer');
  assert.equal(res.headers.get('X-Content-Type-Options'), 'nosniff');
  assert.ok(res.headers.get('X-RORG-Request-Id'));
  if (expectUntrusted) {
    assert.equal(res.headers.get('X-RORG-Content-Trust'), 'untrusted');
  }
}

describe('Phase 9 Gate C — read-only, traversal, headers, and isolation matrix', () => {
  it('blocks HTTP mutations and X-HTTP-Method-Override on every direct and link data-plane route', async () => {
    const h = await createHarness();
    await h.register();
    await h.provisionPrivateCred();
    const direct = await h.createGrant({ routeMode: 'direct' });
    const link = await h.createGrant({ routeMode: 'link', ttlSeconds: 300 });

    const routes = [
      '/info',
      '/branches',
      `/commits/${BASE_SHA}`,
      '/tree',
      '/file?path=src/Main.kt',
      '/snapshot',
    ];
    for (const suffix of routes) {
      for (const method of ['POST', 'PUT', 'PATCH', 'DELETE']) {
        const dr = await h.gateway.fetch(new Request(`${ORIGIN_A}/v1/repo${suffix}`, {
          method,
          headers: { Authorization: `Bearer ${direct.grantToken}` },
        }));
        assert.equal(dr.status, 405, `Expected 405 for direct ${method} ${suffix}`);
        assertSecurityHeaders(dr);

        const lr = await h.gateway.fetch(new Request(`${link.linkBaseUrl}${suffix}`, { method }));
        assert.equal(lr.status, 405, `Expected 405 for link ${method} ${suffix}`);
        assertSecurityHeaders(lr);
      }

      for (const override of ['POST', 'PUT', 'PATCH', 'DELETE']) {
        const dr = await h.gateway.fetch(new Request(`${ORIGIN_A}/v1/repo${suffix}`, {
          method: 'GET',
          headers: {
            Authorization: `Bearer ${direct.grantToken}`,
            'X-HTTP-Method-Override': override,
          },
        }));
        assert.equal(dr.status, 405, `Expected 405 for direct override ${override} on ${suffix}`);
        assertSecurityHeaders(dr);
      }
    }
  });

  it('rejects the full path-traversal and prefix-confusion matrix over HTTP', async () => {
    const h = await createHarness();
    await h.register();
    await h.provisionPrivateCred();
    const grant = await h.createGrant({ routeMode: 'direct', allowedPaths: ['src'] });

    const attacks = [
      '../secret.env',
      'src/../secret.env',
      'a/b/../../secret.env',
      '%2e%2e%2fsecret.env',
      '%252e%252e/secret.env',
      'src\\Main.kt',
      'src/%00Main.kt',
      '/src/Main.kt',
      'src/Main.kt/',
      'src-old/Main.kt',
      'secret.env',
    ];
    for (const badPath of attacks) {
      const res = await h.gateway.fetch(new Request(`${ORIGIN_A}/v1/repo/file?path=${badPath}`, {
        headers: { Authorization: `Bearer ${grant.grantToken}` },
      }));
      assert.ok(res.status === 400 || res.status === 403, `Expected 400/403 for ${badPath}, got ${res.status}`);
      assertSecurityHeaders(res);
    }
  });

  it('enforces security and untrusted-content headers across JSON, raw, error, and link responses', async () => {
    const h = await createHarness();
    await h.register();
    await h.provisionPrivateCred();
    const direct = await h.createGrant({ routeMode: 'direct' });
    const link = await h.createGrant({ routeMode: 'link', ttlSeconds: 300 });

    const jsonOk = await h.gateway.fetch(new Request(`${ORIGIN_A}/v1/repo/file?path=src/Main.kt`, {
      headers: { Authorization: `Bearer ${direct.grantToken}` },
    }));
    assert.equal(jsonOk.status, 200);
    assertSecurityHeaders(jsonOk, { expectUntrusted: true });

    const rawOk = await h.gateway.fetch(new Request(`${ORIGIN_A}/v1/repo/file?path=src/Main.kt&format=raw`, {
      headers: { Authorization: `Bearer ${direct.grantToken}` },
    }));
    assert.equal(rawOk.status, 200);
    assertSecurityHeaders(rawOk, { expectUntrusted: true });
    assert.equal(rawOk.headers.get('Content-Disposition'), 'attachment');

    const linkOk = await h.gateway.fetch(new Request(`${link.linkBaseUrl}/info`));
    assert.equal(linkOk.status, 200);
    assertSecurityHeaders(linkOk, { expectUntrusted: true });

    const errResp = await h.gateway.fetch(new Request(`${ORIGIN_A}/v1/repo/file?path=secret.env`, {
      headers: { Authorization: `Bearer ${direct.grantToken}` },
    }));
    assert.equal(errResp.status, 403);
    assertSecurityHeaders(errResp);
  });

  it('blocks ungranted private reads across every data-plane route even after PAT provisioning (RIR-009)', async () => {
    const h = await createHarness();
    await h.register();
    await h.provisionPrivateCred();

    for (const path of ['/v1/repo/info', '/v1/repo/branches', `/v1/repo/commits/${BASE_SHA}`, '/v1/repo/tree', '/v1/repo/file?path=src/Main.kt', '/v1/l/rorg_l_missing/info']) {
      const res = await h.gateway.fetch(new Request(`${ORIGIN_A}${path}`));
      assert.equal(res.status, 401, `Expected 401 for ungranted ${path}`);
      assert.equal((await res.json()).error.code, path.startsWith('/v1/repo/') ? 'GRANT_MISSING' : 'GRANT_INVALID');
      assertSecurityHeaders(res);
    }
  });

  it('blocks cross-gateway grant replay even if a grant row is copied between gateway databases', async () => {
    const hA = await createHarness({ origin: ORIGIN_A, gatewayId: 'gw_sec_a' });
    const hB = await createHarness({ origin: ORIGIN_B, gatewayId: 'gw_sec_b' });
    await hA.register();
    await hB.register();
    await hA.provisionPrivateCred('cred_sec_1', PAT_1);
    const grantA = await hA.createGrant({ routeMode: 'direct' });

    // Unknown token on Gateway B -> 401
    const unknownRes = await hB.gateway.fetch(new Request(`${ORIGIN_B}/v1/repo/info`, {
      headers: { Authorization: `Bearer ${grantA.grantToken}` },
    }));
    assert.equal(unknownRes.status, 401);

    // Even if the raw grant row from Gateway A were copied into Gateway B's DB -> 403 gateway mismatch
    const copiedRow = await hA.store.getGrantById(grantA.grantId);
    await hB.store.saveGrant(copiedRow);
    const copiedRes = await hB.gateway.fetch(new Request(`${ORIGIN_B}/v1/repo/info`, {
      headers: { Authorization: `Bearer ${grantA.grantToken}` },
    }));
    assert.equal(copiedRes.status, 403);
    assert.equal((await copiedRes.json()).error.code, 'GRANT_INVALID');
  });

  it('rejects negative clock skew (-301s), tampered signed body, and detects registration signature tampering', async () => {
    const h = await createHarness();
    const { res, rawBody, registrationNonce } = await h.register();
    assert.equal(res.status, 201);
    const actualSig = res.headers.get('X-RORG-Signature');
    const ts = Number(res.headers.get('X-RORG-Timestamp'));

    const wrongNonceSig = await signRegistrationResponse({
      controlKeyBytes: h.controlKeyBytes,
      timestamp: ts,
      registrationNonce: 'wrong_nonce_value_123',
      rawResponseBody: rawBody,
    });
    const wrongTsSig = await signRegistrationResponse({
      controlKeyBytes: h.controlKeyBytes,
      timestamp: ts + 1,
      registrationNonce,
      rawResponseBody: rawBody,
    });
    const wrongBodySig = await signRegistrationResponse({
      controlKeyBytes: h.controlKeyBytes,
      timestamp: ts,
      registrationNonce,
      rawResponseBody: `${rawBody} `,
    });
    assert.notEqual(actualSig, wrongNonceSig);
    assert.notEqual(actualSig, wrongTsSig);
    assert.notEqual(actualSig, wrongBodySig);

    const negSkew = await h.signedAdmin('GET', '/v1/admin/identity', undefined, { tsOffsetSec: -301 });
    assert.equal(negSkew.status, 401);

    const tamperedBody = await h.signedAdmin('POST', '/v1/admin/repos/validate', undefined, {
      signBodyOverride: JSON.stringify({ canonicalRepoId: 'github:octocat/hello-world' }),
      bodyOverride: JSON.stringify({ canonicalRepoId: 'github:inscopexlabs/private-sec' }),
    });
    assert.equal(tamperedBody.status, 401);
  });

  it('rejects swapping patCiphertext between two credential records for different repos', async () => {
    const kekBytes = randomBytes(32);
    const envA = await encryptPatEnvelope({
      kekBytes,
      kekVersion: 'v1',
      gatewayId: 'gw_sec_a',
      credentialId: 'cred_a',
      canonicalRepoId: 'github:acme/repo-a',
      patPlaintext: PAT_1,
    });
    const envB = await encryptPatEnvelope({
      kekBytes,
      kekVersion: 'v1',
      gatewayId: 'gw_sec_a',
      credentialId: 'cred_b',
      canonicalRepoId: 'github:acme/repo-b',
      patPlaintext: PAT_2,
    });
    const { decryptPatEnvelope } = await import('../src/crypto.mjs');
    await assert.rejects(() =>
      decryptPatEnvelope({
        kekBytes,
        kekVersion: envB.kekVersion,
        gatewayId: 'gw_sec_a',
        credentialId: 'cred_b',
        canonicalRepoId: 'github:acme/repo-b',
        wrappedDek: envB.wrappedDek,
        dekIv: envB.dekIv,
        patCiphertext: envA.patCiphertext,
        patIv: envA.patIv,
      }),
    );
  });

  it('leaks zero secrets across audit records and error payloads on failure paths', async () => {
    const h = await createHarness();
    await h.register();
    await h.provisionPrivateCred('cred_sec_1', PAT_1);
    const direct = await h.createGrant({ routeMode: 'direct' });
    const link = await h.createGrant({ routeMode: 'link', ttlSeconds: 300 });
    const linkToken = link.linkBaseUrl.split('/v1/l/')[1];

    const errorTexts = [];
    // Trigger multiple error paths
    errorTexts.push(await (await h.signedAdmin('POST', '/v1/admin/credentials', {
      credentialId: 'cred_sec_1',
      canonicalRepoId: 'github:inscopexlabs/private-sec',
      tokenType: 'fine_grained_pat',
      patValue: PAT_2,
      transferId: 'tx_dup_err',
    })).text());
    errorTexts.push(await (await h.gateway.fetch(new Request(`${ORIGIN_A}/v1/l/${direct.grantToken}/info`))).text());
    errorTexts.push(await (await h.gateway.fetch(new Request(`${link.linkBaseUrl}/file?path=secret.env`))).text());
    errorTexts.push(await (await h.gateway.fetch(new Request(`${ORIGIN_A}/v1/repo/file?path=src/Main.kt`, {
      method: 'DELETE',
      headers: { Authorization: `Bearer ${direct.grantToken}` },
    }))).text());

    const combined = `${JSON.stringify(h.store.auditEvents)}\n${errorTexts.join('\n')}`;
    for (const secret of [PAT_1, PAT_2, direct.grantToken, linkToken, h.bootstrapToken]) {
      assert.equal(combined.includes(secret), false, 'Secret leaked into audit log or error payload');
    }
  });
});

describe('Phase 9 Gate C — PAT verifier ambiguous/error/write-capable refusal matrix', () => {
  const repo = { slug: 'acme/private-repo' };

  function makeVerifier(probeFn) {
    return createGitHubPatVerifier({
      fetchImpl: async (url, init) => {
        if (init.method === 'POST') return probeFn(url);
        if (url.includes('/user/repos')) {
          return Response.json([{ full_name: 'acme/private-repo', private: true }]);
        }
        return Response.json({ full_name: 'acme/private-repo', private: true });
      },
    });
  }

  it('refuses 500, 429, 410, and network throws fail-closed as AMBIGUOUS_REFUSED', async () => {
    for (const fn of [
      () => Response.json({ message: 'boom' }, { status: 500 }),
      () => Response.json({ message: 'rate limited' }, { status: 429, headers: { 'Retry-After': '60' } }),
      () => Response.json({ message: 'Issues disabled' }, { status: 410 }),
      () => Promise.reject(new Error('timeout')),
    ]) {
      const verify = makeVerifier(fn);
      const out = await verify({ patValue: PAT_1, repo });
      assert.equal(out.ok, false);
      assert.equal(out.probeStatus, 'AMBIGUOUS_REFUSED');
    }
  });

  it('marks 201 Created responses on a probe as FAILED_WRITE_CAPABLE and stops immediately', async () => {
    let calls = 0;
    const verify = makeVerifier(() => {
      calls += 1;
      return Response.json({ created: true }, { status: 201 });
    });
    const out = await verify({ patValue: PAT_1, repo });
    assert.equal(out.ok, false);
    assert.equal(out.probeStatus, 'FAILED_WRITE_CAPABLE');
    assert.equal(calls, 1);
  });
});
