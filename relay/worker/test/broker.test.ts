/**
 * The trusted push broker of the relay — POC v3.1 phase 2.
 *
 * The broker is what enforces the branch scope of a response, because a GitHub token
 * cannot enforce it. These tests prove the rules of section 4.3 of the addendum and
 * prove that a refused write never reaches the provider.
 */
import { SELF } from 'cloudflare:test';
import { afterEach, describe, expect, it, vi } from 'vitest';

import {
  decideWrite,
  isInsideRoots,
  pushToGitHub,
  registerGrant,
  signWrite,
  verifyWriteSignature,
  type BrokerGrant,
  type BrokerWrite,
} from '../src/broker';
import { ROUTES } from '../src/limits';
import { relayEnv } from './helpers';

/** A secret in base64url, the form that the broker keeps. */
const SECRET = 'c2VjcmV0LXNlY3JldC1vZi10aGUtY3JlZGVudGlhbC1vZi10aGUtcmVzcG9uc2U';

const BRANCH = 'response/task-k9m2p4q7x1/resp-0001-7f3a9c2e';
const DELIVERABLE = '.build-branch/response/deliverables/fix.patch';

function grant(overrides: Partial<BrokerGrant> = {}): BrokerGrant {
  return {
    credential_id: 'cred-8d4e2f1a9c0b',
    agent_id: 'claude-code-cli',
    assignment_id: 'asgn-8d4e2f1a9c',
    device_id: 'dev_broker',
    repository: 'inscope-xlabs/gitana',
    branch: BRANCH,
    write_roots: ['.build-branch/response/deliverables/', '.build-branch/response/reports/'],
    secret: SECRET,
    issued_at: '2026-12-08T13:00:00Z',
    expires_at: '2099-12-08T14:00:00Z',
    ...overrides,
  };
}

function write(overrides: Partial<BrokerWrite> = {}): BrokerWrite {
  return {
    repository: 'inscope-xlabs/gitana',
    ref: BRANCH,
    base_sha: 'a52053232509f76c875eb3d2733c639f3e340319',
    paths: [DELIVERABLE],
    files: [{ path: DELIVERABLE, content_base64: 'ZGlmZgo=' }],
    ...overrides,
  };
}

const NOW = '2026-12-08T13:30:00Z';

describe('broker — the rules of the grant', () => {
  it('allows a write to the branch of the response', () => {
    expect(decideWrite(grant(), write(), NOW)).toEqual({ allowed: true });
  });

  it('refuses a write to another response branch', () => {
    const decision = decideWrite(
      grant(),
      write({ ref: 'response/task-k9m2p4q7x1/resp-0002-1a2b3c4d' }),
      NOW,
    );
    expect(decision.allowed).toBe(false);
  });

  it('refuses a write to the task branch, the delivery branch and the main branch', () => {
    for (const ref of ['task/task-k9m2p4q7x1', 'delivery/task-k9m2p4q7x1', 'refs/heads/main']) {
      expect(decideWrite(grant(), write({ ref }), NOW).allowed).toBe(false);
    }
  });

  it('refuses a force push and a deletion', () => {
    expect(decideWrite(grant(), write({ force: true }), NOW).allowed).toBe(false);
    expect(decideWrite(grant(), write({ delete: true }), NOW).allowed).toBe(false);
  });

  it('refuses an expired and a revoked credential', () => {
    expect(decideWrite(grant({ expires_at: '2026-12-08T13:00:00Z' }), write(), NOW).allowed).toBe(false);
    expect(decideWrite(grant({ revoked: true }), write(), NOW).allowed).toBe(false);
  });

  it('refuses a write that leaves the roots of the grant', () => {
    expect(decideWrite(grant(), write({ paths: ['bbranch/src/main/kotlin/Gate.kt'] }), NOW).allowed).toBe(false);
  });

  it('refuses a path that tries to escape a root', () => {
    expect(
      decideWrite(
        grant(),
        write({ paths: ['.build-branch/response/deliverables/../../dossier/contract.yaml'] }),
        NOW,
      ).allowed,
    ).toBe(false);
  });

  it('refuses a write for another repository', () => {
    expect(decideWrite(grant(), write({ repository: 'someone/else' }), NOW).allowed).toBe(false);
  });

  it('refuses a write whose files lie outside the roots although the signed paths do not', () => {
    const evil = write({
      files: [{ path: '.build-branch/dossier/contract.yaml', content_base64: 'ZXZpbAo=' }],
    });
    const decision = decideWrite(grant(), evil, NOW);
    expect(decision.allowed).toBe(false);
  });

  it('refuses a write that carries a file that was not signed as a path', () => {
    const extra = write({
      files: [
        { path: DELIVERABLE, content_base64: 'ZGlmZgo=' },
        { path: '.build-branch/response/deliverables/other.patch', content_base64: 'ZGlmZgo=' },
      ],
    });
    expect(decideWrite(grant(), extra, NOW).allowed).toBe(false);
  });

  it('refuses malformed files', () => {
    const bad = write({ files: [{ path: 7 as unknown as string, content_base64: 'x' }] });
    expect(decideWrite(grant(), bad, NOW).allowed).toBe(false);
  });

  it('compares the roots by segments', () => {
    expect(
      isInsideRoots('.build-branch/response/deliverables/fix.patch', ['.build-branch/response/deliverables/']),
    ).toBe(true);
    expect(
      isInsideRoots('.build-branch/response-evil/fix.patch', ['.build-branch/response/deliverables/']),
    ).toBe(false);
  });
});

describe('broker — the signature of a write', () => {
  it('accepts a write that carries the signature of the credential', async () => {
    const signed = await signWrite(SECRET, write());
    expect(await verifyWriteSignature(SECRET, write(), signed)).toBe(true);
  });

  it('refuses a write whose content was changed after the signature', async () => {
    const signed = await signWrite(SECRET, write());
    expect(await verifyWriteSignature(SECRET, write({ paths: [DELIVERABLE, 'other'] }), signed)).toBe(false);
  });

  it('refuses a write that carries a malformed signature', async () => {
    expect(await verifyWriteSignature(SECRET, write(), 'not-a-signature')).toBe(false);
  });
});

describe('broker — the routes', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  async function post(path: string, body: unknown): Promise<Response> {
    return SELF.fetch(`https://relay.local${path}`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(body),
    });
  }

  it('refuses a write of an unknown credential', async () => {
    const response = await post(ROUTES.BROKER_WRITE, {
      credential_id: 'cred-unknown',
      write: write(),
      signature: 'x',
    });
    expect(response.status).toBe(403);
  });

  it('refuses a write that is not signed by the credential', async () => {
    await registerGrant(relayEnv, grant());
    const response = await post(ROUTES.BROKER_WRITE, {
      credential_id: grant().credential_id,
      write: write(),
      signature: 'not-the-signature',
    });
    expect(response.status).toBe(403);
  });

  it('refuses a write to another branch and never reaches the provider', async () => {
    await registerGrant(relayEnv, grant());
    const refused = write({ ref: 'task/task-k9m2p4q7x1' });
    const signature = await signWrite(SECRET, refused);
    const provider = vi.fn();
    vi.stubGlobal('fetch', provider);
    const response = await post(ROUTES.BROKER_WRITE, {
      credential_id: grant().credential_id,
      write: refused,
      signature,
    });
    expect(response.status).toBe(403);
    expect(provider).not.toHaveBeenCalled();
  });

  it('refuses a write that leaves the roots and never reaches the provider', async () => {
    await registerGrant(relayEnv, grant());
    const refused = write({ paths: ['bbranch/src/main/kotlin/Gate.kt'] });
    const signature = await signWrite(SECRET, refused);
    const provider = vi.fn();
    vi.stubGlobal('fetch', provider);
    const response = await post(ROUTES.BROKER_WRITE, {
      credential_id: grant().credential_id,
      write: refused,
      signature,
    });
    expect(response.status).toBe(403);
    expect(provider).not.toHaveBeenCalled();
  });
});

describe('broker — the push', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('writes a blob, a tree, a commit and the reference, and never forces', async () => {
    const calls: string[] = [];
    const provider = vi.fn(async (url: string, init?: RequestInit) => {
      calls.push(`${init?.method ?? 'GET'} ${url}`);
      const body = JSON.stringify({ sha: 'sha-of-the-call', tree: { sha: 'tree-of-the-base' } });
      return new Response(body, { status: 200, headers: { 'content-type': 'application/json' } });
    });
    vi.stubGlobal('fetch', provider);

    const commit = await pushToGitHub(relayEnv, write(), 'test-token');

    expect(commit).toBe('sha-of-the-call');
    expect(calls[0]).toContain('/git/commits/');
    expect(calls[1]).toContain('/git/blobs');
    expect(calls[2]).toContain('/git/trees');
    expect(calls[3]).toContain('/git/commits');
    expect(calls[4]).toContain('/git/refs/heads/response/task-k9m2p4q7x1/resp-0001-7f3a9c2e');

    const referenceCall = provider.mock.calls[4];
    const body = JSON.parse(String(referenceCall?.[1]?.body ?? '{}'));
    expect(body.force).toBe(false);
    expect(body.sha).toBe('sha-of-the-call');
  });
});
