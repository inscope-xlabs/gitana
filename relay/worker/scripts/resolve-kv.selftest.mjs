// Run with: node --test scripts/resolve-kv.selftest.mjs   (from relay/worker)
// The name has no `.test.` part on purpose: Vitest runs on the Workers runtime and must not pick this up.

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { CREATABLE_TITLES, parseKvNamespaces, resolveKvIds } from './resolve-kv.mjs';

const SAMPLE = `name = "gitana-relay"

[[kv_namespaces]]
binding = "DEVICE_REGISTRY"
id = "gitana-device-registry"

# A comment between entries.
[[kv_namespaces]]
binding = "CAPABILITY_REGISTRY"
id = "gitana-capability-registry"  # trailing comment

[[kv_namespaces]]
binding = "GRANT_REGISTRY"
id = "gitana-grant-registry"

[vars]
LOG_LEVEL = "metadata-only"
`;

const A = 'a'.repeat(32);
const B = 'b'.repeat(32);
const C = 'c'.repeat(32);

function fakeAccount(existing, createdId = C) {
  const calls = { created: [] };
  return {
    calls,
    list: async () => existing,
    create: async (title) => {
      calls.created.push(title);
      return createdId;
    },
  };
}

test('parses every namespace with its binding and title', () => {
  const { namespaces } = parseKvNamespaces(SAMPLE);
  assert.deepEqual(
    namespaces.map((n) => [n.binding, n.id]),
    [
      ['DEVICE_REGISTRY', 'gitana-device-registry'],
      ['CAPABILITY_REGISTRY', 'gitana-capability-registry'],
      ['GRANT_REGISTRY', 'gitana-grant-registry'],
    ],
  );
});

test('replaces each title with its ID and changes nothing else', async () => {
  const account = fakeAccount([
    { id: B, title: 'gitana-capability-registry' },
    { id: A, title: 'gitana-device-registry' },
    { id: C, title: 'gitana-grant-registry' },
  ]);
  const { toml, mapping } = await resolveKvIds(SAMPLE, account);
  assert.equal(
    toml,
    SAMPLE.replace('"gitana-device-registry"', `"${A}"`)
      .replace('"gitana-capability-registry"', `"${B}"`)
      .replace('"gitana-grant-registry"', `"${C}"`),
  );
  assert.deepEqual(account.calls.created, []);
  assert.deepEqual(
    mapping.map((m) => [m.binding, m.id, m.created]),
    [
      ['DEVICE_REGISTRY', A, false],
      ['CAPABILITY_REGISTRY', B, false],
      ['GRANT_REGISTRY', C, false],
    ],
  );
});

test('the order of the account listing does not matter, only the titles do', async () => {
  const account = fakeAccount([
    { id: B, title: 'gitana-device-registry' },
    { id: A, title: 'gitana-capability-registry' },
    { id: C, title: 'gitana-grant-registry' },
  ]);
  const { mapping } = await resolveKvIds(SAMPLE, account);
  assert.equal(mapping[0].id, B);
  assert.equal(mapping[1].id, A);
});

test('creates only the grant registry when it is missing', async () => {
  const account = fakeAccount([
    { id: A, title: 'gitana-device-registry' },
    { id: B, title: 'gitana-capability-registry' },
  ]);
  const { toml, mapping } = await resolveKvIds(SAMPLE, account);
  assert.deepEqual(account.calls.created, ['gitana-grant-registry']);
  assert.equal(mapping[2].created, true);
  assert.ok(toml.includes(`id = "${C}"`));
});

test('a missing device or capability registry stops the run and creates nothing', async () => {
  for (const title of ['gitana-device-registry', 'gitana-capability-registry']) {
    const account = fakeAccount(
      [
        { id: A, title: 'gitana-device-registry' },
        { id: B, title: 'gitana-capability-registry' },
        { id: C, title: 'gitana-grant-registry' },
      ].filter((n) => n.title !== title),
    );
    await assert.rejects(resolveKvIds(SAMPLE, account), (error) => {
      assert.match(error.message, new RegExp(`no namespace titled "${title}"`));
      assert.match(error.message, /Titles found:/);
      return true;
    });
    assert.deepEqual(account.calls.created, []);
  }
});

test('two namespaces with one title stop the run', async () => {
  const account = fakeAccount([
    { id: A, title: 'gitana-device-registry' },
    { id: B, title: 'gitana-device-registry' },
    { id: C, title: 'gitana-capability-registry' },
  ]);
  await assert.rejects(resolveKvIds(SAMPLE, account), /2 namespaces are titled "gitana-device-registry"/);
});

test('an ID that is already set is kept', async () => {
  const toml = SAMPLE.replace('"gitana-device-registry"', `"${A}"`);
  const account = fakeAccount([
    { id: B, title: 'gitana-capability-registry' },
    { id: C, title: 'gitana-grant-registry' },
  ]);
  const { toml: out, mapping } = await resolveKvIds(toml, account);
  assert.equal(mapping[0].id, A);
  assert.equal(mapping[0].title, null);
  assert.ok(out.includes(`id = "${A}"`));
});

test('a file with no kv_namespaces is refused', async () => {
  await assert.rejects(resolveKvIds('name = "x"\n', fakeAccount([])), /no kv_namespaces entry/);
});

test('only the grant registry may be created', () => {
  assert.deepEqual([...CREATABLE_TITLES], ['gitana-grant-registry']);
});
