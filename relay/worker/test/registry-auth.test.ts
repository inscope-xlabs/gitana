/**
 * E2 — MAC authentication before registry mutation.
 *
 * Promoted from `mac.test.ts` per `E2-enhance-mac-before-registry-mutation.md`
 * Discovery Note because `mac.test.ts` is purely unit-level (arithmetic and
 * constant-time comparison) without Worker/DO integration scaffolding.
 */
import { runInDurableObject, SELF } from 'cloudflare:test';
import { afterEach, describe, expect, it } from 'vitest';

import { ROUTES } from '../src/limits';
import { buildMacWire, computeMac } from '../src/mac';
import { resetEdgeRateLimit } from '../src/rate-limit';
import { capabilityHash, lookupCapability } from '../src/registry';
import {
  assertCanonicalErrorBody,
  connectDevice,
  makeCapability,
  makeToken32,
  relayEnv,
  spyOnDoRegistryWrites,
  waitForCapability,
} from './helpers';

const encoder = new TextEncoder();

async function waitForCount(getter: () => number, expected: number): Promise<void> {
  for (let i = 0; i < 100; i += 1) {
    if (getter() >= expected) return;
    await new Promise((resolve) => setTimeout(resolve, 10));
  }
  throw new Error(`Timed out waiting for count >= ${expected} (got ${getter()})`);
}

describe('E2 — MAC authentication before registry mutation', () => {
  afterEach(() => {
    resetEdgeRateLimit();
  });

  it('registration: valid MAC permits registry mutation', async () => {
    const dev = await connectDevice({ deviceId: 'dev_reg_auth_ok' });
    const spy = await spyOnDoRegistryWrites(dev.deviceId);
    try {
      const cap = makeCapability(1);
      const hash = await capabilityHash(cap);
      const expiresAt = Date.now() + 600_000;

      await dev.registerCapability(cap, expiresAt);

      expect(spy.putCalls).toHaveLength(1);
      expect(spy.putCalls[0]?.key).toBe(`cap:${hash}`);
      expect(spy.macResults).toEqual([true]);
      const record = await lookupCapability(relayEnv, hash);
      expect(record).toEqual({ deviceId: dev.deviceId, expiresAt });
    } finally {
      await spy.restore();
      dev.ws.close(1000, 'done');
    }
  });

  it('registration: invalid MAC does not mutate registry', async () => {
    const dev = await connectDevice({ deviceId: 'dev_reg_auth_bad_mac' });
    const spy = await spyOnDoRegistryWrites(dev.deviceId);
    try {
      const cap = makeCapability(2);
      const hash = await capabilityHash(cap);
      const control = JSON.stringify({
        kind: 'capability_register',
        hash,
        expires_at: Date.now() + 600_000,
      });
      const badTag = new Uint8Array(32).fill(0xff);
      dev.sendRaw(buildMacWire(badTag, control));

      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
      expect(spy.putCalls).toHaveLength(0);
      expect(spy.macResults).toEqual([false]);
      expect(await lookupCapability(relayEnv, hash)).toBeNull();
    } finally {
      await spy.restore();
    }
  });

  it('registration: missing MAC header rejected pre-mutation', async () => {
    const dev = await connectDevice({ deviceId: 'dev_reg_auth_missing_mac' });
    const spy = await spyOnDoRegistryWrites(dev.deviceId);
    try {
      const cap = makeCapability(3);
      const hash = await capabilityHash(cap);
      const control = JSON.stringify({
        kind: 'capability_register',
        hash,
        expires_at: Date.now() + 600_000,
      });
      // Wire frame without tag prefix (no `<43-char-tag>.` authentication tag)
      dev.sendRaw(control);

      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
      expect(spy.putCalls).toHaveLength(0);
      expect(await lookupCapability(relayEnv, hash)).toBeNull();
    } finally {
      await spy.restore();
    }
  });

  it('registration: MAC computed over wrong fields rejected pre-mutation', async () => {
    const dev = await connectDevice({ deviceId: 'dev_reg_auth_wrong_fields' });
    const spy = await spyOnDoRegistryWrites(dev.deviceId);
    try {
      const cap = makeCapability(4);
      const hash = await capabilityHash(cap);
      const expiresAt = Date.now() + 600_000;
      const signedBody = JSON.stringify({
        kind: 'capability_register',
        hash,
        expires_at: expiresAt,
      });
      const tamperedBody = JSON.stringify({
        kind: 'capability_register',
        hash,
        expires_at: expiresAt + 1000,
      });
      const tag = await computeMac(dev.keys.phoneToRelay, encoder.encode(signedBody));
      dev.sendRaw(buildMacWire(tag, tamperedBody));

      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
      expect(spy.putCalls).toHaveLength(0);
      expect(spy.macResults).toEqual([false]);
      expect(await lookupCapability(relayEnv, hash)).toBeNull();
    } finally {
      await spy.restore();
    }
  });

  it('registration: MAC over truncated payload rejected pre-mutation', async () => {
    const dev = await connectDevice({ deviceId: 'dev_reg_auth_truncated' });
    const spy = await spyOnDoRegistryWrites(dev.deviceId);
    try {
      const cap = makeCapability(5);
      const hash = await capabilityHash(cap);
      const fullBody = JSON.stringify({
        kind: 'capability_register',
        hash,
        expires_at: Date.now() + 600_000,
      });
      const truncated = fullBody.slice(0, fullBody.length - 5);
      const tag = await computeMac(dev.keys.phoneToRelay, encoder.encode(fullBody));
      dev.sendRaw(buildMacWire(tag, truncated));

      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
      expect(spy.putCalls).toHaveLength(0);
      expect(spy.macResults).toEqual([false]);
      expect(await lookupCapability(relayEnv, hash)).toBeNull();
    } finally {
      await spy.restore();
    }
  });

  it('registration: expired registration frame rejected pre-mutation', async () => {
    const dev = await connectDevice({ deviceId: 'dev_reg_auth_expired' });
    const spy = await spyOnDoRegistryWrites(dev.deviceId);
    const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(dev.deviceId));
    try {
      const cap = makeCapability(6);
      const hash = await capabilityHash(cap);
      const expiredFrame = JSON.stringify({
        kind: 'capability_register',
        hash,
        expires_at: Date.now() - 1000,
      });
      const tag = await computeMac(dev.keys.phoneToRelay, encoder.encode(expiredFrame));
      dev.sendRaw(buildMacWire(tag, expiredFrame));

      await waitForCount(() => spy.macResults.length, 1);
      await runInDurableObject(stub, async () => {});

      expect(spy.macResults).toEqual([true]);
      expect(spy.putCalls).toHaveLength(0);
      expect(await relayEnv.CAPABILITY_REGISTRY.get(`cap:${hash}`)).toBeNull();
    } finally {
      await spy.restore();
      dev.ws.close(1000, 'done');
    }
  });

  it('registration: replayed registration frame rejected pre-mutation', async () => {
    const cred = makeToken32(71);
    const deviceId = 'dev_reg_auth_replay';
    const dev1 = await connectDevice({ deviceId, credential: cred, nonce: makeToken32(72) });
    const cap = makeCapability(7);
    const hash = await capabilityHash(cap);
    const control = JSON.stringify({
      kind: 'capability_register',
      hash,
      expires_at: Date.now() + 600_000,
    });
    const tag1 = await computeMac(dev1.keys.phoneToRelay, encoder.encode(control));
    const capturedWire = buildMacWire(tag1, control);

    // Same-session replay: first succeeds, second is dropped pre-mutation.
    const spy1 = await spyOnDoRegistryWrites(deviceId);
    const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(deviceId));
    try {
      dev1.sendRaw(capturedWire);
      await waitForCapability(hash);
      dev1.sendRaw(capturedWire);
      await waitForCount(() => spy1.macResults.length, 2);
      await runInDurableObject(stub, async () => {});
      expect(spy1.putCalls).toHaveLength(1);
    } finally {
      await spy1.restore();
    }

    // Cross-session replay: replaying session 1's frame on session 2 fails MAC pre-mutation.
    const dev2 = await connectDevice({
      deviceId,
      credential: cred,
      nonce: makeToken32(73),
      register: false,
    });
    const spy2 = await spyOnDoRegistryWrites(deviceId);
    try {
      dev2.sendRaw(capturedWire);
      const closed = await dev2.messages.waitForClose();
      expect(closed.code).toBe(4401);
      expect(spy2.putCalls).toHaveLength(0);
      expect(spy2.macResults).toEqual([false]);
    } finally {
      await spy2.restore();
    }
  });

  it('registration: ordering — MAC verification completes before registry write', async () => {
    const dev = await connectDevice({ deviceId: 'dev_reg_auth_ordering' });
    const spy = await spyOnDoRegistryWrites(dev.deviceId);
    try {
      const cap = makeCapability(8);
      await dev.registerCapability(cap);

      expect(spy.events).toEqual(['mac_start', 'mac_result', 'kv_put']);
      expect(spy.macResults).toEqual([true]);
      expect(spy.putCalls).toHaveLength(1);
    } finally {
      await spy.restore();
      dev.ws.close(1000, 'done');
    }
  });

  it('registration: registry write failure after MAC verification does NOT return success', async () => {
    const dev = await connectDevice({ deviceId: 'dev_reg_auth_kv_fail' });
    const spy = await spyOnDoRegistryWrites(dev.deviceId, {
      putError: new Error('KV put failed during test'),
    });
    const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(dev.deviceId));
    try {
      const cap = makeCapability(9);
      const hash = await capabilityHash(cap);
      const control = JSON.stringify({
        kind: 'capability_register',
        hash,
        expires_at: Date.now() + 600_000,
      });
      const tag = await computeMac(dev.keys.phoneToRelay, encoder.encode(control));
      dev.sendRaw(buildMacWire(tag, control));

      await waitForCount(() => spy.putCalls.length, 1);
      await runInDurableObject(stub, async () => {});

      expect(spy.events).toEqual(['mac_start', 'mac_result', 'kv_put']);
      expect(await lookupCapability(relayEnv, hash)).toBeNull();
      // Navigation using the failed capability must be rejected pre-DO.
      const navRes = await SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      expect(navRes.status).toBe(400);
      assertCanonicalErrorBody(await navRes.json(), 'VALIDATION_FAILED');
    } finally {
      await spy.restore();
      dev.ws.close(1000, 'done');
    }
  });

  it('registration: successful registration stores only hash, deviceId, expiry', async () => {
    const dev = await connectDevice({ deviceId: 'dev_reg_auth_snapshot' });
    const spy = await spyOnDoRegistryWrites(dev.deviceId);
    try {
      const cap = makeCapability(10);
      const hash = await capabilityHash(cap);
      const expiresAt = Date.now() + 600_000;
      await dev.registerCapability(cap, expiresAt);

      expect(spy.putCalls).toHaveLength(1);
      const call = spy.putCalls[0]!;
      expect(call.key).toBe(`cap:${hash}`);
      expect(call.key).not.toContain(cap);
      const stored = JSON.parse(call.value) as Record<string, unknown>;
      expect(Object.keys(stored).sort()).toEqual(['deviceId', 'expiresAt']);
      expect(stored).toEqual({ deviceId: dev.deviceId, expiresAt });
    } finally {
      await spy.restore();
      dev.ws.close(1000, 'done');
    }
  });
});
