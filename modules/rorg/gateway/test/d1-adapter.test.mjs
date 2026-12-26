import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { createD1Store } from '../src/adapters/cloudflare-d1-store.mjs';

const MIGRATION_SQL = readFileSync(
  new URL('../migrations/0001_init.sql', import.meta.url),
  'utf8',
);

/**
 * Minimal Cloudflare D1 binding shim backed by real SQLite (`node:sqlite`),
 * matching `.prepare(sql).bind(...).first() / .all() / .run()`.
 */
function createSqliteD1Binding() {
  const sqlite = new DatabaseSync(':memory:');
  sqlite.exec(MIGRATION_SQL);

  function wrapStatement(sql, params = []) {
    return {
      bind(...nextParams) {
        return wrapStatement(sql, nextParams);
      },
      async first() {
        const row = sqlite.prepare(sql).get(...params);
        return row ?? null;
      },
      async all() {
        const results = sqlite.prepare(sql).all(...params);
        return { results };
      },
      async run() {
        const info = sqlite.prepare(sql).run(...params);
        return { meta: { changes: Number(info.changes ?? 0) } };
      },
    };
  }

  return {
    sqlite,
    prepare(sql) {
      return wrapStatement(sql);
    },
  };
}

describe('Cloudflare D1 adapter (real SQLite + 0001_init.sql)', () => {
  it('stores and updates gateway_meta singleton row', async () => {
    const db = createSqliteD1Binding();
    const store = createD1Store(db);

    assert.equal(await store.getGatewayMeta(), null);
    await store.setGatewayMeta({
      gatewayId: 'gw_test01',
      controlKeyId: 'ck_v1',
      wrappedControlKey: 'wrapped_1',
      controlKeyIv: 'iv_1',
      clientLabel: 'Gitana Android',
      registeredAt: '2026-12-26T00:00:00.000Z',
    });

    const first = await store.getGatewayMeta();
    assert.equal(first.gatewayId, 'gw_test01');
    assert.equal(first.controlKeyId, 'ck_v1');

    // ON CONFLICT(id) updates metadata fields without duplicating row
    await store.setGatewayMeta({
      gatewayId: 'gw_test01',
      controlKeyId: 'ck_v2',
      wrappedControlKey: 'wrapped_2',
      controlKeyIv: 'iv_2',
      clientLabel: 'Updated Label',
      registeredAt: '2026-12-26T01:00:00.000Z',
    });
    const updated = await store.getGatewayMeta();
    assert.equal(updated.controlKeyId, 'ck_v2');
    assert.equal(updated.clientLabel, 'Updated Label');
    const countRow = db.sqlite.prepare('SELECT COUNT(*) AS c FROM gateway_meta').get();
    assert.equal(countRow.c, 1);
  });

  it('enforces nonce uniqueness and expires stale nonces', async () => {
    const db = createSqliteD1Binding();
    const store = createD1Store(db);

    assert.equal(await store.consumeNonce('nonce_abcdef012345', 1_000, 60_000), true);
    assert.equal(await store.consumeNonce('nonce_abcdef012345', 2_000, 60_000), false);
    // After expiry window elapses, expired nonce is purged and accepted again.
    assert.equal(await store.consumeNonce('nonce_abcdef012345', 62_000, 60_000), true);
  });

  it('persists credentials, idempotent transfers, and grant revocation queries', async () => {
    const db = createSqliteD1Binding();
    const store = createD1Store(db);

    const cred = {
      credentialId: 'cred_01',
      credentialVersion: 1,
      canonicalRepoId: 'github:acme/private-repo',
      displayName: 'Acme Read',
      tokenType: 'fine_grained_pat',
      expectedPermissions: ['contents:read'],
      kekVersion: 'v1',
      wrappedDek: 'wdek_1',
      dekIv: 'dekiv_1',
      patCiphertext: 'ct_1',
      patIv: 'pativ_1',
      status: 'ACTIVE',
      probeStatus: 'PASSED_PROBES',
      createdAt: '2026-12-26T00:00:00.000Z',
      updatedAt: '2026-12-26T00:00:00.000Z',
      lastValidatedAt: '2026-12-26T00:00:00.000Z',
      expiresAt: null,
    };
    await store.saveCredential(cred);
    const loaded = await store.getCredential('cred_01');
    assert.deepEqual(loaded.expectedPermissions, ['contents:read']);
    assert.equal((await store.listCredentials()).length, 1);

    // Transfer idempotency snapshot ignores duplicate inserts
    await store.saveTransfer('tx_01', { status: 201, body: { credentialId: 'cred_01' } });
    await store.saveTransfer('tx_01', { status: 500, body: { error: 'should_ignore' } });
    assert.deepEqual(await store.getTransfer('tx_01'), {
      status: 201,
      body: { credentialId: 'cred_01' },
    });

    // Save two grants at v1 and v2
    const baseGrant = {
      taskId: 'task_1',
      gatewayId: 'gw_test01',
      canonicalRepoId: 'github:acme/private-repo',
      visibility: 'private',
      credentialId: 'cred_01',
      ref: 'main',
      baseSha: 'a'.repeat(40),
      allowedPaths: ['src/**'],
      permissions: ['read'],
      routeMode: 'direct',
      createdAt: '2026-12-26T00:00:00.000Z',
      expiresAt: '2026-12-26T01:00:00.000Z',
      ttlSeconds: 3600,
      status: 'ACTIVE',
    };
    await store.saveGrant({ ...baseGrant, grantId: 'gr_v1', credentialVersion: 1, tokenHash: 'hash_1' });
    await store.saveGrant({ ...baseGrant, grantId: 'gr_v2', credentialVersion: 2, tokenHash: 'hash_2' });
    assert.equal((await store.listGrants({ taskId: 'task_1', status: 'ACTIVE' })).length, 2);
    assert.equal((await store.getGrantByTokenHash('hash_1')).grantId, 'gr_v1');

    // Revoke only grants strictly below version 2
    const revokedOld = await store.revokeGrantsByCredential('cred_01', { onlyBelowVersion: 2 });
    assert.equal(revokedOld, 1);
    assert.equal((await store.getGrantById('gr_v1')).status, 'REVOKED');
    assert.equal((await store.getGrantById('gr_v2')).status, 'ACTIVE');

    // Revoke all remaining grants for credential
    const revokedAll = await store.revokeGrantsByCredential('cred_01');
    assert.equal(revokedAll, 1);
    assert.equal((await store.getGrantById('gr_v2')).status, 'REVOKED');
  });

  it('enforces rate windows and resets after windowMs', async () => {
    const db = createSqliteD1Binding();
    const store = createD1Store(db);

    assert.equal((await store.checkRateLimit('admin:gw1', 2, 10_000, 60_000)).allowed, true);
    assert.equal((await store.checkRateLimit('admin:gw1', 2, 11_000, 60_000)).allowed, true);
    const denied = await store.checkRateLimit('admin:gw1', 2, 12_000, 60_000);
    assert.equal(denied.allowed, false);
    assert.ok(denied.retryAfterSeconds >= 1);

    const reset = await store.checkRateLimit('admin:gw1', 2, 70_001, 60_000);
    assert.equal(reset.allowed, true);
  });

  it('records structured zero-secret audit events', async () => {
    const db = createSqliteD1Binding();
    const store = createD1Store(db);

    await store.recordAudit({
      timestamp: '2026-12-26T00:00:00.000Z',
      requestId: 'req_1',
      gatewayId: 'gw_test01',
      eventType: 'credential.revoked',
      outcome: 'allow',
      httpStatus: 200,
      taskId: null,
      grantId: null,
      credentialId: 'cred_01',
      canonicalRepoId: 'github:acme/private-repo',
      baseSha: null,
      path: '/v1/admin/credentials/cred_01/revoke',
      routeMode: null,
      errorCode: null,
    });

    const row = db.sqlite.prepare('SELECT event_type, credential_id, http_status FROM audit_events').get();
    assert.equal(row.event_type, 'credential.revoked');
    assert.equal(row.credential_id, 'cred_01');
    assert.equal(row.http_status, 200);
  });
});
