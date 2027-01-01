import { describe, it } from 'node:test';
import assert from 'node:assert/strict';

import { sha256Hex } from '../src/crypto.mjs';
import { createRorgGateway } from '../src/gateway.mjs';
import { createGitHubReadOnlyAdapter } from '../src/github-adapter.mjs';

const SHA = 'a'.repeat(40);
const ORIGIN = 'https://gw.example';
const LINK = `${ORIGIN}/v1/l/tok`;
const BIG = Array.from({ length: 3000 }, (_, i) => `line ${i + 1} ${'x'.repeat(20)}`).join('\n') + '\n';
const FILES = { 'docs/big.txt': BIG, 'docs/a b.md': 'hello\n' };

async function harness({ token = 'gateway-token', isPrivate = false, failures = [] } = {}) {
  const calls = [];
  const fetchImpl = async (u, init) => {
    const { pathname } = new URL(u);
    calls.push({ pathname, auth: init.headers.get('Authorization') });
    if (failures.length) return new Response('', { status: failures.shift() });
    if (pathname === '/repos/o/r') return Response.json({ full_name: 'o/r', private: isPrivate });
    const path = decodeURIComponent(pathname.split('/contents')[1] ?? '').replace(/^\//, '');
    const entry = (p) => ({ name: p.split('/').pop(), path: p, type: 'file', sha: `sha-${p}`, size: FILES[p].length });
    if (path === 'docs') return Response.json(Object.keys(FILES).map(entry));
    if (FILES[path]) return Response.json({ ...entry(path), encoding: 'base64', content: btoa(FILES[path]) });
    return new Response('', { status: 404 });
  };
  const tokenHash = await sha256Hex('tok');
  const audits = [];
  const store = {
    getGrantByTokenHash: async (h) => (h === tokenHash ? {
      tokenHash, gatewayId: 'gw', routeMode: 'link', ttlSeconds: 900, status: 'ACTIVE',
      expiresAt: '2999-01-01T00:00:00Z', visibility: 'public', canonicalRepoId: 'github:o/r',
      baseSha: SHA, allowedPaths: ['docs'], permissions: ['read'], grantId: 'g', taskId: 't',
    } : null),
    checkRateLimit: async () => ({ allowed: true }),
    recordAudit: async (e) => audits.push(e),
  };
  const provider = createGitHubReadOnlyAdapter({ fetchImpl, gatewayToken: token, requireToken: true });
  const gateway = createRorgGateway({ store, secrets: { gatewayId: 'gw' }, provider });
  const get = (url, init) => gateway.fetch(new Request(url, init));
  return { get, calls, audits };
}

describe('gateway read token', () => {
  it('authenticates every GitHub call for a public repository', async () => {
    const h = await harness();
    assert.equal((await h.get(`${LINK}/file?path=docs/a%20b.md`)).status, 200);
    assert.ok(h.calls.length >= 3);
    assert.ok(h.calls.every((c) => c.auth === 'Bearer gateway-token'));
  });

  it('never reads a private repository with the gateway token', async () => {
    const h = await harness({ isPrivate: true });
    const res = await h.get(`${LINK}/file?path=docs/a%20b.md`);
    assert.equal(res.status, 404);
    assert.deepEqual(h.calls.map((c) => c.pathname), ['/repos/o/r']);
  });

  it('fails closed, with a readable reason, when the token is not set', async () => {
    const h = await harness({ token: null });
    const res = await h.get(`${LINK}/tree`);
    assert.equal(res.status, 503);
    assert.equal((await res.json()).error.code, 'GATEWAY_TOKEN_UNAVAILABLE');
    assert.equal(h.calls.length, 0);
  });

  it('reports a rejected token as a gateway fault', async () => {
    const h = await harness({ failures: [401] });
    const res = await h.get(`${LINK}/tree`);
    assert.equal((await res.json()).error.code, 'GATEWAY_TOKEN_UNAVAILABLE');
  });
});

describe('agent ease of use', () => {
  it('pages a large file so the pages rebuild it exactly', async () => {
    const h = await harness();
    let url = `${LINK}/file?path=docs/big.txt`;
    let text = '';
    let pages = 0;
    while (url) {
      const page = await (await h.get(url)).json();
      assert.ok(page.content.length <= 20_000);
      assert.equal(page.truncated, page.next !== null);
      assert.equal(page.sha256, await sha256Hex(new TextEncoder().encode(BIG)));
      text += page.content;
      url = page.next;
      pages += 1;
    }
    assert.ok(pages > 1);
    assert.equal(text, BIG);
  });

  it('supports start_line, max_chars=all and format=text', async () => {
    const h = await harness();
    const from = await (await h.get(`${LINK}/file?path=docs/big.txt&start_line=100`)).json();
    assert.equal(from.startLine, 100);
    assert.ok(from.content.startsWith('line 100 '));
    const all = await (await h.get(`${LINK}/file?path=docs/big.txt&max_chars=all`)).json();
    assert.equal(all.content, BIG);
    const text = await (await h.get(`${LINK}/file?path=docs/big.txt&format=text`)).text();
    assert.match(text.split('\n')[0], /lines 1-\d+ of 3000 \| NEXT: https:/);
  });

  it('serves usage help at the bare link and tolerates path variants', async () => {
    const h = await harness();
    for (const url of [LINK, `${LINK}/`, `${LINK}/help`]) {
      const res = await h.get(url, { headers: { Authorization: 'Bearer tool-added' } });
      assert.equal(res.status, 200);
      assert.ok((await res.text()).includes(`${LINK}/file?path=docs`));
    }
    for (const url of [`${LINK}/tree?path=.`, `${LINK}/tree?path=docs/`, `${LINK}/file?path=./docs/a%20b.md`, `${LINK}/file?path=docs`]) {
      assert.equal((await h.get(url)).status, 200, url);
    }
    assert.equal((await h.get(`${LINK}/file?path=docs/../secret`)).status, 400);
  });

  it('returns readable errors when asked, and audits upstream failures', async () => {
    const h = await harness();
    const res = await h.get(`${LINK}/file?path=docs/none.md&soft_errors=1`);
    assert.equal(res.status, 200);
    const { error } = await res.json();
    assert.equal(error.code, 'NOT_FOUND');
    assert.equal(error.details.httpStatus, 404);
    assert.ok(h.audits.some((a) => a.eventType === 'data.upstream_error'));
  });

  it('retries one transient GitHub failure', async () => {
    const h = await harness({ failures: [502] });
    assert.equal((await h.get(`${LINK}/tree?path=docs`)).status, 200);
  });
});
