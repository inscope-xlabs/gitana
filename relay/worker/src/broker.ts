/**
 * The trusted push broker of the relay.
 *
 * A GitHub token is scoped to a repository and not to a branch, so the branch scope of a
 * response cannot be enforced by the token itself. The broker is what enforces it: the
 * grant of a response names the one branch that the response may update and the roots
 * that it may write in, and the broker refuses every write that leaves the grant.
 *
 * The broker never trusts the request for the scope of the write. The scope comes from
 * the grant that the broker holds itself, and the request only proves that it carries
 * the credential of the grant. Every decision fails closed: a write that cannot be
 * decided is refused.
 *
 * Phase 2 of POC v3.1 (addendum section 4.3, V31-OI-03).
 */

import { noStoreHeaders, relayErrorResponse } from './errors';
import { emitLog } from './logger';
import { base64UrlDecode, base64UrlEncode, constantTimeEquals, hmacSha256 } from './mac';
import { capabilityHash, lookupCapability } from './registry';
import type { Env } from './types';

const TEXT_ENCODER = new TextEncoder();

/** The authorisation grant of one response, as the broker holds it. */
export interface BrokerGrant {
  /** The identifier of the credential. */
  credential_id: string;
  /** The agent that the credential speaks for. */
  agent_id: string;
  /** The assignment that the credential carries out. */
  assignment_id: string;
  /** The device that issued the grant. */
  device_id: string;
  /** The repository in the owner/name form. */
  repository: string;
  /** The only branch that the credential may update. */
  branch: string;
  /** The only roots that the credential may write in. */
  write_roots: string[];
  /** The secret of the credential, in base64url. */
  secret: string;
  /** When the credential was issued, as an RFC 3339 timestamp. */
  issued_at: string;
  /** When the credential expires, as an RFC 3339 timestamp. */
  expires_at: string;
  /** Whether the credential has been revoked. */
  revoked?: boolean;
}

/** One write that a response asks the broker to perform. */
export interface BrokerWrite {
  /** The repository in the owner/name form. */
  repository: string;
  /** The reference that the write targets. */
  ref: string;
  /** The revision that the reference points at. */
  base_sha: string;
  /** The paths that the write changes. */
  paths: string[];
  /** Whether the write replaces the history of the reference. */
  force?: boolean;
  /** Whether the write deletes the reference. */
  delete?: boolean;
  /** The files that the write carries. */
  files?: { path: string; content_base64: string }[];
}

/** The decision of the broker. */
export type BrokerDecision = { allowed: true } | { allowed: false; reason: string };

/** The key under which the broker keeps the grant of a credential. */
function grantKey(credentialId: string): string {
  return `grant:${credentialId}`;
}

/**
 * Decides whether a write may go through.
 *
 * The rules are the controls of section 4.3 of the addendum: the credential must be live,
 * it must speak for the repository, it must not delete a reference, it must not replace a
 * history, it may only update its own branch, and it may only write in its own roots.
 *
 * @param grant the grant that the broker holds.
 * @param write the write that the response asks for.
 * @param now the moment of the decision, as an RFC 3339 timestamp in UTC.
 */
export function decideWrite(grant: BrokerGrant, write: BrokerWrite, now: string): BrokerDecision {
  if (grant.revoked === true) {
    return { allowed: false, reason: 'The credential of the response has been revoked.' };
  }
  if (now >= grant.expires_at) {
    return { allowed: false, reason: 'The credential of the response has expired.' };
  }
  if (write.repository !== grant.repository) {
    return { allowed: false, reason: 'The credential does not speak for the repository.' };
  }
  if (write.delete === true) {
    return { allowed: false, reason: 'A response may not delete a reference.' };
  }
  if (write.force === true) {
    return { allowed: false, reason: 'A response may not replace the history of a reference.' };
  }
  if (write.ref !== grant.branch) {
    return { allowed: false, reason: 'The credential may only update its own response branch.' };
  }
  for (const path of write.paths) {
    if (typeof path !== 'string' || !isInsideRoots(path, grant.write_roots)) {
      return { allowed: false, reason: 'The path lies outside the roots of the grant.' };
    }
  }
  // The push writes the files that the request carries, not the paths that it names, so the
  // files are what has to stay inside the roots. A write whose files differ from the signed
  // paths is refused, so a response cannot name a harmless path and carry another file.
  const files: unknown = write.files ?? [];
  if (!Array.isArray(files)) {
    return { allowed: false, reason: 'The files of the write are malformed.' };
  }
  const filePaths: string[] = [];
  for (const file of files as unknown[]) {
    const candidate = file as { path?: unknown; content_base64?: unknown } | null;
    if (
      typeof candidate !== 'object' ||
      candidate === null ||
      typeof candidate.path !== 'string' ||
      typeof candidate.content_base64 !== 'string'
    ) {
      return { allowed: false, reason: 'The files of the write are malformed.' };
    }
    if (!isInsideRoots(candidate.path, grant.write_roots)) {
      return { allowed: false, reason: 'A file lies outside the roots of the grant.' };
    }
    filePaths.push(candidate.path);
  }
  if (JSON.stringify([...filePaths].sort()) !== JSON.stringify([...write.paths].sort())) {
    return { allowed: false, reason: 'The files of the write are not the paths that were signed.' };
  }
  return { allowed: true };
}

/**
 * Reports whether a path lies inside one of the roots.
 *
 * The comparison is by segments, so that a path cannot escape a root by naming it in
 * another shape.
 */
export function isInsideRoots(path: string, roots: string[]): boolean {
  if (path.startsWith('/')) return false;
  const segments = path.split('/').filter((segment) => segment.length > 0);
  if (segments.length === 0) return false;
  // A path that names a parent or a current directory cannot be checked by segments
  // alone, so it is refused before the comparison.
  if (segments.some((segment) => segment === '.' || segment === '..')) return false;
  return roots.some((root) => {
    const target = root.split('/').filter((segment) => segment.length > 0);
    if (target.length === 0) return false;
    if (segments.length < target.length) return false;
    return target.every((segment, index) => segments[index] === segment);
  });
}

/** The bytes that a write signature covers. */
function signatureBytes(write: BrokerWrite): Uint8Array {
  const canonical = JSON.stringify({
    repository: write.repository,
    ref: write.ref,
    base_sha: write.base_sha,
    paths: [...write.paths].sort(),
    force: write.force === true,
    delete: write.delete === true,
  });
  return TEXT_ENCODER.encode(canonical);
}

/**
 * Signs a write with the secret of a credential.
 *
 * @param secret the secret of the credential, in base64url.
 * @param write the write that is signed.
 */
export async function signWrite(secret: string, write: BrokerWrite): Promise<string> {
  const keyBytes = base64UrlDecode(secret);
  if (keyBytes === null) throw new Error('The secret of the credential is malformed.');
  return base64UrlEncode(await hmacSha256(keyBytes, signatureBytes(write)));
}

/**
 * Checks the signature of a write.
 *
 * The comparison is constant in time, so that a wrong signature does not leak the bytes
 * of the right one.
 */
export async function verifyWriteSignature(
  secret: string,
  write: BrokerWrite,
  signature: string,
): Promise<boolean> {
  const expected = await signWrite(secret, write);
  const left = base64UrlDecode(expected);
  const right = base64UrlDecode(signature);
  if (left === null || right === null) return false;
  if (left.length !== right.length) return false;
  return constantTimeEquals(left, right);
}

/**
 * Stores the grant of a credential.
 *
 * The grant is the broker's own record: the request that carries it proves nothing about
 * the scope of the write.
 */
export async function registerGrant(env: Env, grant: BrokerGrant): Promise<void> {
  await env.GRANT_REGISTRY.put(grantKey(grant.credential_id), JSON.stringify(grant), {
    expirationTtl: grantTtlSeconds(grant),
  });
}

/** Looks the grant of a credential up. */
export async function lookupGrant(env: Env, credentialId: string): Promise<BrokerGrant | null> {
  const raw = await env.GRANT_REGISTRY.get(grantKey(credentialId));
  if (raw === null || raw.length === 0) return null;
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    return null;
  }
  if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) return null;
  const grant = parsed as Partial<BrokerGrant>;
  if (typeof grant.credential_id !== 'string') return null;
  if (typeof grant.branch !== 'string') return null;
  if (typeof grant.repository !== 'string') return null;
  if (!Array.isArray(grant.write_roots)) return null;
  if (typeof grant.secret !== 'string') return null;
  return grant as BrokerGrant;
}

/** The longest lifetime that the registry accepts, in seconds (thirty days). */
const MAX_GRANT_TTL_SECONDS = 2_592_000;

/** The lifetime of a grant in the registry, in seconds. */
function grantTtlSeconds(grant: BrokerGrant): number {
  const expiresAt = Date.parse(grant.expires_at);
  if (!Number.isFinite(expiresAt)) return 60;
  const seconds = Math.floor((expiresAt - Date.now()) / 1000);
  if (seconds <= 60) return 60;
  return seconds > MAX_GRANT_TTL_SECONDS ? MAX_GRANT_TTL_SECONDS : seconds;
}

/**
 * The route that registers the grant of a response.
 *
 * The device that issues the response registers the grant with the broker, and the
 * broker keeps it. The route authenticates the device with its capability.
 */
export async function handleBrokerGrant(request: Request, env: Env): Promise<Response> {
  if (request.method !== 'POST') {
    return relayErrorResponse('METHOD_NOT_ALLOWED', 'Only POST is allowed on this route', { allow: 'POST' });
  }
  const capability = (request.headers.get('authorization') ?? '').replace(/^Bearer /, '').trim();
  if (capability.length === 0) {
    emitLog({ event: 'broker_grant_unauthenticated', method: request.method, status: 401, errorCode: 'RELAY_AUTH_FAILED' });
    return relayErrorResponse('RELAY_AUTH_FAILED', 'The device did not authenticate');
  }
  const hash = await capabilityHash(capability);
  const record = await lookupCapability(env, hash);
  if (record === null) {
    emitLog({ event: 'broker_grant_unauthenticated', method: request.method, status: 401, errorCode: 'RELAY_AUTH_FAILED' });
    return relayErrorResponse('RELAY_AUTH_FAILED', 'The device did not authenticate');
  }
  let body: unknown;
  try {
    body = await request.json();
  } catch {
    return relayErrorResponse('VALIDATION_FAILED', 'The body of the request is not a document');
  }
  if (typeof body !== 'object' || body === null || Array.isArray(body)) {
    return relayErrorResponse('VALIDATION_FAILED', 'The body of the request is not a document');
  }
  const grant = (body as { grant?: unknown }).grant;
  if (typeof grant !== 'object' || grant === null || Array.isArray(grant)) {
    return relayErrorResponse('VALIDATION_FAILED', 'The request carries no grant');
  }
  const candidate = grant as Partial<BrokerGrant>;
  if (candidate.device_id !== record.deviceId) {
    return relayErrorResponse('RELAY_FORBIDDEN', 'The grant belongs to another device');
  }
  if (
    typeof candidate.credential_id !== 'string' ||
    typeof candidate.branch !== 'string' ||
    typeof candidate.repository !== 'string' ||
    typeof candidate.secret !== 'string' ||
    !Array.isArray(candidate.write_roots)
  ) {
    return relayErrorResponse('VALIDATION_FAILED', 'The grant is not complete');
  }
  await registerGrant(env, candidate as BrokerGrant);
  emitLog({ event: 'broker_grant_registered', method: request.method, status: 200, deviceId: record.deviceId });
  return new Response(JSON.stringify({ status: 'registered' }), {
    status: 200,
    headers: noStoreHeaders({ 'content-type': 'application/json; charset=utf-8' }),
  });
}

/**
 * The route that performs a write for a response.
 *
 * The broker decides the write against the grant that it holds, and it pushes with its
 * own token. The response never holds a token that could write to the repository.
 */
export async function handleBrokerWrite(request: Request, env: Env): Promise<Response> {
  if (request.method !== 'POST') {
    return relayErrorResponse('METHOD_NOT_ALLOWED', 'Only POST is allowed on this route', { allow: 'POST' });
  }
  let body: unknown;
  try {
    body = await request.json();
  } catch {
    return relayErrorResponse('VALIDATION_FAILED', 'The body of the request is not a document');
  }
  if (typeof body !== 'object' || body === null || Array.isArray(body)) {
    return relayErrorResponse('VALIDATION_FAILED', 'The body of the request is not a document');
  }
  const payload = body as { credential_id?: unknown; write?: unknown; signature?: unknown };
  if (typeof payload.credential_id !== 'string' || typeof payload.signature !== 'string') {
    return relayErrorResponse('VALIDATION_FAILED', 'The request carries no credential');
  }
  const grant = await lookupGrant(env, payload.credential_id);
  if (grant === null) {
    emitLog({ event: 'broker_write_unknown_credential', method: request.method, status: 403, errorCode: 'RELAY_FORBIDDEN' });
    return relayErrorResponse('RELAY_FORBIDDEN', 'The credential is unknown to the broker');
  }
  const write = payload.write as BrokerWrite | undefined;
  if (typeof write !== 'object' || write === null || Array.isArray(write)) {
    return relayErrorResponse('VALIDATION_FAILED', 'The request carries no write');
  }
  if (typeof write.repository !== 'string' || typeof write.ref !== 'string' || !Array.isArray(write.paths)) {
    return relayErrorResponse('VALIDATION_FAILED', 'The write is not complete');
  }
  const signatureOk = await verifyWriteSignature(grant.secret, write, payload.signature);
  if (!signatureOk) {
    emitLog({ event: 'broker_write_bad_signature', method: request.method, status: 403, errorCode: 'RELAY_FORBIDDEN' });
    return relayErrorResponse('RELAY_FORBIDDEN', 'The write is not signed by the credential');
  }
  const decision = decideWrite(grant, write, new Date().toISOString());
  if (!decision.allowed) {
    emitLog({ event: 'broker_write_refused', method: request.method, status: 403, errorCode: 'RELAY_FORBIDDEN', reason: decision.reason });
    return relayErrorResponse('RELAY_FORBIDDEN', decision.reason);
  }
  const token = env.GITHUB_TOKEN;
  if (typeof token !== 'string' || token.length === 0) {
    emitLog({ event: 'broker_write_no_token', method: request.method, status: 503, errorCode: 'OUTCOME_UNKNOWN' });
    return relayErrorResponse('OUTCOME_UNKNOWN', 'The broker holds no token for the repository');
  }
  let commit: string;
  try {
    commit = await pushToGitHub(env, write, token);
  } catch {
    emitLog({ event: 'broker_write_provider_failed', method: request.method, status: 502, errorCode: 'OUTCOME_UNKNOWN' });
    return relayErrorResponse('OUTCOME_UNKNOWN', 'The provider did not accept the write');
  }
  emitLog({ event: 'broker_write_allowed', method: request.method, status: 200 });
  return new Response(JSON.stringify({ status: 'written', commit_sha: commit }), {
    status: 200,
    headers: noStoreHeaders({ 'content-type': 'application/json; charset=utf-8' }),
  });
}

/**
 * Pushes the files of a write to the repository, with the token of the broker.
 *
 * The push is the Git Data API: a blob per file, one tree, one commit and one update of
 * the reference. The update never forces, so the history of the branch is never replaced.
 */
export async function pushToGitHub(env: Env, write: BrokerWrite, token: string): Promise<string> {
  const [owner, name] = write.repository.split('/');
  const headers = {
    authorization: `Bearer ${token}`,
    'content-type': 'application/json; charset=utf-8',
    'user-agent': 'gitana-broker/1',
  };
  const base = `https://api.github.com/repos/${owner}/${name}`;

  const commit = await githubJson<{ tree: { sha: string } }>(
    `${base}/git/commits/${write.base_sha}`,
    { method: 'GET', headers },
  );
  const tree = await githubJson<{ sha: string }>(`${base}/git/trees`, {
    method: 'POST',
    headers,
    body: JSON.stringify({
      base_tree: commit.tree.sha,
      tree: await Promise.all(
        (write.files ?? []).map(async (file) => {
          const blob = await githubJson<{ sha: string }>(`${base}/git/blobs`, {
            method: 'POST',
            headers,
            body: JSON.stringify({ content: file.content_base64, encoding: 'base64' }),
          });
          return { path: file.path, mode: '100644', type: 'blob', sha: blob.sha };
        }),
      ),
    }),
  });
  const created = await githubJson<{ sha: string }>(`${base}/git/commits`, {
    method: 'POST',
    headers,
    body: JSON.stringify({
      message: 'The response of a task',
      tree: tree.sha,
      parents: [write.base_sha],
    }),
  });
  const branch = write.ref.replace(/^refs\/heads\//, '');
  await githubJson<unknown>(`${base}/git/refs/heads/${branch}`, {
    method: 'PATCH',
    headers,
    body: JSON.stringify({ sha: created.sha, force: false }),
  });
  return created.sha;
}

/** Calls the GitHub API and reads the answer. */
async function githubJson<T>(url: string, init: RequestInit): Promise<T> {
  const response = await fetch(url, init);
  if (!response.ok) {
    throw new Error('The provider refused the write.');
  }
  return (await response.json()) as T;
}
