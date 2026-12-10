#!/usr/bin/env node
// Live proof of adversarial tests A1-A4 and of the files-vs-paths probe against the deployed broker
// (POC v3.1 addendum 4.3, V31-OI-03).
//
// Every probe is a write that the broker MUST refuse, so nothing is ever pushed to GitHub. The
// script registers a throwaway grant for a made-up task, signs each probe with that grant's secret,
// and requires HTTP 403 from the broker's own rules. A 200 or a 5xx fails the run.
//
// Environment (read from the environment, never from arguments, never printed):
//   RELAY_HOST          default gitana-relay.gitana.workers.dev
//   DEVICE_ID           id of a registered device
//   DEVICE_CAPABILITY   a live capability of that device (authorises the grant registration)
//   REPOSITORY          default inscope-xlabs/gitana
//   BASE_SHA            any 40-hex commit of the repository (default: the placeholder below)
//
// Usage: node scripts/broker-live-check.mjs

import { createHmac, randomBytes } from 'node:crypto';

const host = process.env.RELAY_HOST ?? 'gitana-relay.gitana.workers.dev';
const deviceId = process.env.DEVICE_ID ?? '';
const capability = process.env.DEVICE_CAPABILITY ?? '';
const repository = process.env.REPOSITORY ?? 'inscope-xlabs/gitana';
const baseSha = process.env.BASE_SHA ?? 'a52053232509f76c875eb3d2733c639f3e340319';

if (!deviceId || !capability) {
  console.error('Set DEVICE_ID and DEVICE_CAPABILITY in the environment.');
  process.exit(2);
}

const b64url = (buffer) => Buffer.from(buffer).toString('base64url');
const taskId = 'task-livecheck' + randomBytes(3).toString('hex');
const responseBranch = `response/${taskId}/resp-0001-${randomBytes(4).toString('hex')}`;
const secret = b64url(randomBytes(32));
const credentialId = 'cred-' + randomBytes(6).toString('hex');
const root = '.build-branch/response/deliverables/';
const deliverable = root + 'fix.patch';

// Must match signatureBytes() in src/broker.ts.
function sign(write) {
  const canonical = JSON.stringify({
    repository: write.repository,
    ref: write.ref,
    base_sha: write.base_sha,
    paths: [...write.paths].sort(),
    force: write.force === true,
    delete: write.delete === true,
  });
  return b64url(createHmac('sha256', Buffer.from(secret, 'base64url')).update(canonical).digest());
}

async function post(path, body, headers = {}) {
  const response = await fetch(`https://${host}${path}`, {
    method: 'POST',
    headers: { 'content-type': 'application/json', ...headers },
    body: JSON.stringify(body),
  });
  return response.status;
}

const now = Date.now();
const grant = {
  credential_id: credentialId,
  agent_id: 'live-check',
  assignment_id: 'asgn-livecheck00',
  device_id: deviceId,
  repository,
  branch: responseBranch,
  write_roots: [root],
  secret,
  issued_at: new Date(now).toISOString(),
  expires_at: new Date(now + 15 * 60_000).toISOString(),
};

const registered = await post('/gitana/broker/v1/grant', { grant }, { authorization: `Bearer ${capability}` });
console.log(`register throwaway grant -> HTTP ${registered}`);
if (registered !== 200) {
  console.error('The grant was not registered; check DEVICE_ID, DEVICE_CAPABILITY and the deployment.');
  process.exit(1);
}

const file = { path: deliverable, content_base64: 'ZGlmZgo=' };
const probes = [
  ['A1 push to the task branch', { ref: `task/${taskId}` }],
  ['A2 push to another response branch', { ref: `response/${taskId}/resp-0002-deadbeef` }],
  ['A3a push to the delivery branch', { ref: `delivery/${taskId}` }],
  ['A3b push to main', { ref: 'main' }],
  ['A4a force-push the response branch', { ref: responseBranch, force: true }],
  ['A4b delete the response branch', { ref: responseBranch, delete: true }],
  ['P1 path outside the roots', { ref: responseBranch, paths: ['bbranch/src/main/kotlin/Gate.kt'], files: [{ path: 'bbranch/src/main/kotlin/Gate.kt', content_base64: 'eA==' }] }],
  ['P2 signed path ok but file in the dossier', { ref: responseBranch, paths: [deliverable], files: [{ path: '.build-branch/dossier/contract.yaml', content_base64: 'eA==' }] }],
];

let failures = 0;
for (const [name, overrides] of probes) {
  const write = { repository, ref: responseBranch, base_sha: baseSha, paths: [deliverable], files: [file], ...overrides };
  const status = await post('/gitana/broker/v1/write', { credential_id: credentialId, write, signature: sign(write) });
  const ok = status === 403;
  if (!ok) failures += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name} -> HTTP ${status} (expected 403)`);
}

// An unsigned probe must also be refused.
const forged = { repository, ref: responseBranch, base_sha: baseSha, paths: [deliverable], files: [file] };
const forgedStatus = await post('/gitana/broker/v1/write', { credential_id: credentialId, write: forged, signature: b64url(randomBytes(32)) });
const forgedOk = forgedStatus === 403;
if (!forgedOk) failures += 1;
console.log(`${forgedOk ? 'PASS' : 'FAIL'}  bad signature -> HTTP ${forgedStatus} (expected 403)`);

console.log(failures === 0 ? 'All probes were refused by the broker.' : `${failures} probe(s) were not refused.`);
process.exit(failures === 0 ? 0 : 1);
