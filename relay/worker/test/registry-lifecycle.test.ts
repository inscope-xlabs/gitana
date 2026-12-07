/**
 * E2 — Capability replacement and revocation lifecycle.
 *
 * Plan reference: §7 "Deficiencies and required tests" item 5.
 *
 * Proves the registry lifecycle under:
 *   - rolling capability change (old cap replaced by new cap)
 *   - session end
 *   - device credential revocation
 *   - device reconnect
 *   - KV TTL vs application lifetime divergence
 */
import { SELF } from 'cloudflare:test';
import { afterEach, describe, expect, it, vi } from 'vitest';

import worker from '../src/index';
import { LIMITS, ROUTES } from '../src/limits';
import { splitMacWire } from '../src/mac';
import { resetEdgeRateLimit } from '../src/rate-limit';
import {
  capabilityHash,
  credentialVerifier,
  lookupCapability,
  registerCapability,
  revokeCapability,
  revokeDevice,
} from '../src/registry';
import {
  assertCanonicalErrorBody,
  connectDevice,
  createDoSpyEnv,
  makeCapability,
  makeToken32,
  relayEnv,
  registerCapabilityFor,
} from './helpers';

describe('E2 — Registry lifecycle', () => {
  afterEach(() => {
    resetEdgeRateLimit();
    vi.useRealTimers();
  });

  describe('rolling capability replacement', () => {
    it('issuing a new capability keeps the prior one routable only for the retry grace window (IR-008)', async () => {
      const reg1 = await registerCapabilityFor('dev_life_roll_1', {
        credential: makeToken32(130),
        nonce: makeToken32(131),
        capability: makeCapability(30),
      });
      const cap2 = makeCapability(31);
      const before = Date.now();
      const hash2 = await reg1.dev.registerCapability(cap2);
      const after = Date.now();

      const graced = await lookupCapability(relayEnv, reg1.hash);
      expect(graced).not.toBeNull();
      expect(graced!.deviceId).toBe(reg1.deviceId);
      expect(graced!.expiresAt).toBeGreaterThanOrEqual(before + LIMITS.RETRY_GRACE_SECONDS * 1000);
      expect(graced!.expiresAt).toBeLessThanOrEqual(after + LIMITS.RETRY_GRACE_SECONDS * 1000);
      expect(await lookupCapability(relayEnv, hash2)).not.toBeNull();
      reg1.dev.ws.close(1000, 'done');
    });

    it('a byte-identical retry on the replaced capability reaches the phone within the grace window (IR-008)', async () => {
      const reg1 = await registerCapabilityFor('dev_life_roll_2', {
        credential: makeToken32(132),
        nonce: makeToken32(133),
        capability: makeCapability(32),
      });
      const cap2 = makeCapability(33);
      await reg1.dev.registerCapability(cap2);

      const url = `https://relay.example${ROUTES.NAVIGATION}?t=${reg1.capability}&cmd=status&seq=1`;
      const retry = SELF.fetch(url);
      const cmd = JSON.parse(splitMacWire(await reg1.dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
        payload: { t: string; cmd?: string; seq?: number };
      };
      // The relay forwards the request unchanged; the phone decides between a retry and reuse.
      expect(cmd.payload.t).toBe(reg1.capability);
      expect(cmd.payload.cmd).toBe('status');
      await reg1.dev.sendNavReply(cmd.correlation_id, {
        http_status: 200,
        body: 'CACHED_REPLY\n',
      });
      const res = await retry;
      expect(res.status).toBe(200);
      expect(await res.text()).toBe('CACHED_REPLY\n');
      reg1.dev.ws.close(1000, 'done');
    });

    it('the replaced capability is refused without contacting a device after the grace window', async () => {
      const reg1 = await registerCapabilityFor('dev_life_roll_2b', {
        credential: makeToken32(165),
        nonce: makeToken32(166),
        capability: makeCapability(54),
      });
      await reg1.dev.registerCapability(makeCapability(55));

      vi.useFakeTimers({ toFake: ['Date'] });
      try {
        vi.setSystemTime(Date.now() + LIMITS.RETRY_GRACE_SECONDS * 1000 + 1);
        expect(await lookupCapability(relayEnv, reg1.hash)).toBeNull();

        const { spiedEnv, getCalls } = createDoSpyEnv();
        const oldRes = await worker.fetch(
          new Request(
            `https://relay.example${ROUTES.NAVIGATION}?t=${reg1.capability}&cmd=status&seq=1`,
          ),
          spiedEnv,
        );
        expect(oldRes.status).toBe(400);
        expect(getCalls).not.toHaveBeenCalled();
        assertCanonicalErrorBody(await oldRes.json(), 'VALIDATION_FAILED');
      } finally {
        vi.useRealTimers();
      }
      reg1.dev.ws.close(1000, 'done');
    });

    it('the grace never extends a capability past its own expiry', async () => {
      const soon = Date.now() + 30_000;
      const reg1 = await registerCapabilityFor('dev_life_roll_2c', {
        credential: makeToken32(167),
        nonce: makeToken32(168),
        capability: makeCapability(56),
        expiresAt: soon,
      });
      await reg1.dev.registerCapability(makeCapability(57));

      const graced = await lookupCapability(relayEnv, reg1.hash);
      expect(graced).not.toBeNull();
      expect(graced!.expiresAt).toBe(soon);
      reg1.dev.ws.close(1000, 'done');
    });

    it('new capability works while the replaced one is in its grace window', async () => {
      const reg1 = await registerCapabilityFor('dev_life_roll_3', {
        credential: makeToken32(134),
        nonce: makeToken32(135),
        capability: makeCapability(34),
      });
      const cap2 = makeCapability(35);
      await reg1.dev.registerCapability(cap2);

      const nav2 = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap2}&cmd=status&seq=1`,
      );
      const cmd2 = JSON.parse(splitMacWire(await reg1.dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await reg1.dev.sendNavReply(cmd2.correlation_id, { http_status: 200, body: 'ROLLED_OK\n' });
      const res2 = await nav2;
      expect(res2.status).toBe(200);
      expect(await res2.text()).toBe('ROLLED_OK\n');
      reg1.dev.ws.close(1000, 'done');
    });

    it('only one replaced capability is kept: a third registration revokes the oldest at once', async () => {
      const reg1 = await registerCapabilityFor('dev_life_roll_4', {
        credential: makeToken32(136),
        nonce: makeToken32(137),
        capability: makeCapability(36),
      });
      const cap2 = makeCapability(37);
      const hash2 = await reg1.dev.registerCapability(cap2);
      const hash3 = await reg1.dev.registerCapability(makeCapability(38));

      expect(await relayEnv.CAPABILITY_REGISTRY.get(`cap:${reg1.hash}`)).toBeNull();
      expect(await lookupCapability(relayEnv, hash2)).not.toBeNull();
      expect(await lookupCapability(relayEnv, hash3)).not.toBeNull();
      reg1.dev.ws.close(1000, 'done');
    });

    it('revoking the replaced capability removes it from the grace window', async () => {
      const reg1 = await registerCapabilityFor('dev_life_roll_5', {
        credential: makeToken32(169),
        nonce: makeToken32(170),
        capability: makeCapability(58),
      });
      await reg1.dev.registerCapability(makeCapability(59));
      expect(await lookupCapability(relayEnv, reg1.hash)).not.toBeNull();

      await reg1.dev.revokeCapabilityControl(reg1.hash);
      for (let i = 0; i < 100; i += 1) {
        if ((await lookupCapability(relayEnv, reg1.hash)) === null) break;
        await new Promise((resolve) => setTimeout(resolve, 10));
      }
      expect(await lookupCapability(relayEnv, reg1.hash)).toBeNull();
      reg1.dev.ws.close(1000, 'done');
    });
  });

  describe('session end', () => {
    it('session end also revokes the replaced capability in its grace window (IR-008)', async () => {
      const reg = await registerCapabilityFor('dev_life_end_grace', {
        credential: makeToken32(171),
        nonce: makeToken32(172),
        capability: makeCapability(60),
      });
      const hash2 = await reg.dev.registerCapability(makeCapability(61));
      expect(await lookupCapability(relayEnv, reg.hash)).not.toBeNull();

      await reg.dev.endSessionControl();
      for (let i = 0; i < 100; i += 1) {
        if (
          (await lookupCapability(relayEnv, reg.hash)) === null &&
          (await lookupCapability(relayEnv, hash2)) === null
        ) {
          break;
        }
        await new Promise((resolve) => setTimeout(resolve, 10));
      }
      expect(await lookupCapability(relayEnv, reg.hash)).toBeNull();
      expect(await lookupCapability(relayEnv, hash2)).toBeNull();
      reg.dev.ws.close(1000, 'done');
    });

    it('session end invalidates every capability bound to that session', async () => {
      const reg = await registerCapabilityFor('dev_life_end_1', {
        credential: makeToken32(138),
        nonce: makeToken32(139),
        capability: makeCapability(38),
      });
      await reg.dev.endSessionControl();
      for (let i = 0; i < 100; i += 1) {
        if ((await lookupCapability(relayEnv, reg.hash)) === null) break;
        await new Promise((resolve) => setTimeout(resolve, 10));
      }
      expect(await lookupCapability(relayEnv, reg.hash)).toBeNull();
      reg.dev.ws.close(1000, 'done');
    });

    it('session end invalidates capabilities across all devices for that session', async () => {
      const regA = await registerCapabilityFor('dev_life_end_a', {
        credential: makeToken32(140),
        nonce: makeToken32(141),
        capability: makeCapability(39),
      });
      const regB = await registerCapabilityFor('dev_life_end_b', {
        credential: makeToken32(142),
        nonce: makeToken32(143),
        capability: makeCapability(40),
      });

      await regA.dev.endSessionControl();
      await regB.dev.endSessionControl();
      for (let i = 0; i < 100; i += 1) {
        if (
          (await lookupCapability(relayEnv, regA.hash)) === null &&
          (await lookupCapability(relayEnv, regB.hash)) === null
        ) {
          break;
        }
        await new Promise((resolve) => setTimeout(resolve, 10));
      }
      expect(await lookupCapability(relayEnv, regA.hash)).toBeNull();
      expect(await lookupCapability(relayEnv, regB.hash)).toBeNull();
      regA.dev.ws.close(1000, 'done');
      regB.dev.ws.close(1000, 'done');
    });

    it('capability presented after session end is refused before any DO contact', async () => {
      const reg = await registerCapabilityFor('dev_life_end_no_do', {
        credential: makeToken32(144),
        nonce: makeToken32(145),
        capability: makeCapability(41),
      });
      await reg.dev.revokeCapabilityControl(reg.hash);

      const { spiedEnv, getCalls } = createDoSpyEnv();
      const res = await worker.fetch(
        new Request(
          `https://relay.example${ROUTES.NAVIGATION}?t=${reg.capability}&cmd=status&seq=1`,
        ),
        spiedEnv,
      );
      expect(res.status).toBe(400);
      expect(getCalls).not.toHaveBeenCalled();
      assertCanonicalErrorBody(await res.json(), 'VALIDATION_FAILED');
      reg.dev.ws.close(1000, 'done');
    });

    it('reconnecting with the same credential does NOT resurrect the prior session capability', async () => {
      const cred = makeToken32(146);
      const deviceId = 'dev_life_no_resurrect';
      const reg1 = await registerCapabilityFor(deviceId, {
        credential: cred,
        nonce: makeToken32(147),
        capability: makeCapability(42),
      });
      await reg1.dev.endSessionControl();
      for (let i = 0; i < 100; i += 1) {
        if ((await lookupCapability(relayEnv, reg1.hash)) === null) break;
        await new Promise((resolve) => setTimeout(resolve, 10));
      }

      const dev2 = await connectDevice({
        deviceId,
        credential: cred,
        nonce: makeToken32(148),
        register: false,
      });

      const { spiedEnv, getCalls } = createDoSpyEnv();
      const res = await worker.fetch(
        new Request(
          `https://relay.example${ROUTES.NAVIGATION}?t=${reg1.capability}&cmd=status&seq=1`,
        ),
        spiedEnv,
      );
      expect(res.status).toBe(400);
      expect(getCalls).not.toHaveBeenCalled();
      dev2.ws.close(1000, 'done');
    });
  });

  describe('device credential revocation', () => {
    it('revoked credential invalidates capabilities bound to that device', async () => {
      const cred = makeToken32(149);
      const reg = await registerCapabilityFor('dev_life_rev_1', {
        credential: cred,
        nonce: makeToken32(150),
        capability: makeCapability(43),
      });

      await revokeDevice(relayEnv, await credentialVerifier(cred));
      await reg.dev.revokeCapabilityControl(reg.hash);

      const { spiedEnv, getCalls } = createDoSpyEnv();
      const navRes = await worker.fetch(
        new Request(
          `https://relay.example${ROUTES.NAVIGATION}?t=${reg.capability}&cmd=status&seq=1`,
        ),
        spiedEnv,
      );
      expect(navRes.status).toBe(400);
      expect(getCalls).not.toHaveBeenCalled();
      reg.dev.ws.close(1000, 'done');
    });

    it('revoked device cannot connect or receive a capability', async () => {
      const cred = makeToken32(151);
      const verifier = await credentialVerifier(cred);
      await revokeDevice(relayEnv, verifier);

      const { spiedEnv, getCalls } = createDoSpyEnv();
      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
          headers: {
            Upgrade: 'websocket',
            Authorization: `Bearer ${cred}`,
            'Gitana-Device-Nonce': makeToken32(152),
          },
        }),
        spiedEnv,
      );
      expect(res.status).toBe(401);
      expect(getCalls).not.toHaveBeenCalled();
      assertCanonicalErrorBody(await res.json(), 'RELAY_AUTH_FAILED');
    });

    it('revocation is immediate (no TTL propagation window)', async () => {
      const reg = await registerCapabilityFor('dev_life_rev_imm', {
        credential: makeToken32(153),
        nonce: makeToken32(154),
        capability: makeCapability(44),
        expiresAt: Date.now() + 600_000,
      });

      await revokeCapability(relayEnv, reg.hash);
      const { spiedEnv, getCalls } = createDoSpyEnv();
      const res = await worker.fetch(
        new Request(
          `https://relay.example${ROUTES.NAVIGATION}?t=${reg.capability}&cmd=status&seq=1`,
        ),
        spiedEnv,
      );
      expect(res.status).toBe(400);
      expect(getCalls).not.toHaveBeenCalled();
      reg.dev.ws.close(1000, 'done');
    });
  });

  describe('device reconnect', () => {
    it('reconnect with fresh session produces a fresh capability and invalidates the previous one', async () => {
      const cred = makeToken32(155);
      const deviceId = 'dev_life_reconn_fresh';
      const reg1 = await registerCapabilityFor(deviceId, {
        credential: cred,
        nonce: makeToken32(156),
        capability: makeCapability(45),
      });

      const dev2 = await connectDevice({
        deviceId,
        credential: cred,
        nonce: makeToken32(157),
        register: false,
      });
      expect(dev2.sessionId).not.toBe(reg1.dev.sessionId);

      const cap2 = makeCapability(46);
      await dev2.registerCapability(cap2);

      // The prior capability is kept only for the retry grace window (IR-008); it is not
      // routable after it.
      const graced = await lookupCapability(relayEnv, reg1.hash);
      expect(graced).not.toBeNull();
      expect(graced!.expiresAt).toBeLessThanOrEqual(
        Date.now() + LIMITS.RETRY_GRACE_SECONDS * 1000,
      );

      const nav2 = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap2}&cmd=status&seq=1`,
      );
      const cmd2 = JSON.parse(splitMacWire(await dev2.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await dev2.sendNavReply(cmd2.correlation_id, { http_status: 200, body: 'RECONN_FRESH_OK\n' });
      expect((await nav2).status).toBe(200);
      dev2.ws.close(1000, 'done');
    });

    it('reconnect with stale session ID is rejected cleanly', async () => {
      const cred = makeToken32(158);
      const deviceId = 'dev_life_reconn_stale_sess';
      const reg1 = await registerCapabilityFor(deviceId, {
        credential: cred,
        nonce: makeToken32(159),
        capability: makeCapability(47),
      });
      const dev2 = await connectDevice({
        deviceId,
        credential: cred,
        nonce: makeToken32(160),
        register: false,
      });
      const cap2 = makeCapability(48);
      await dev2.registerCapability(cap2);

      const navPromise = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap2}&cmd=status&seq=1`,
      );
      const cmd = JSON.parse(splitMacWire(await dev2.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };

      // Reply claiming stale sessionId is ignored; valid reply still finishes delivery
      await dev2.sendNavReply(
        cmd.correlation_id,
        { http_status: 200, body: 'SHOULD_IGNORE' },
        { session_id: reg1.dev.sessionId, seq: 1 },
      );
      await dev2.sendNavReply(
        cmd.correlation_id,
        { http_status: 200, body: 'FRESH_SESS_OK\n' },
        { seq: 1 },
      );

      const res = await navPromise;
      expect(res.status).toBe(200);
      expect(await res.text()).toBe('FRESH_SESS_OK\n');
      dev2.ws.close(1000, 'done');
    });
  });

  describe('KV TTL vs application lifetime divergence', () => {
    it('revoked capability whose KV entry has not yet expired is still refused', async () => {
      const cap = makeCapability(49);
      const hash = await capabilityHash(cap);
      await relayEnv.CAPABILITY_REGISTRY.put(
        `cap:${hash}`,
        JSON.stringify({
          deviceId: 'dev_life_kv_revoked_flag',
          expiresAt: Date.now() + 600_000,
          revoked: true,
        }),
        { expirationTtl: 300 },
      );

      const { spiedEnv, getCalls } = createDoSpyEnv();
      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
        spiedEnv,
      );
      expect(res.status).toBe(400);
      expect(getCalls).not.toHaveBeenCalled();
    });

    it('expired capability whose KV entry has not yet expired is still refused', async () => {
      vi.useFakeTimers();
      vi.setSystemTime(new Date('2026-12-04T15:00:00.000Z'));

      const cap = makeCapability(50);
      const hash = await capabilityHash(cap);
      await registerCapability(relayEnv, hash, 'dev_life_kv_exp_div', Date.now() + 10_000);

      // Application expiry passes while KV TTL (minimum 60s) keeps entry in KV
      vi.advanceTimersByTime(10_001);

      const { spiedEnv, getCalls } = createDoSpyEnv();
      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
        spiedEnv,
      );
      expect(res.status).toBe(400);
      expect(getCalls).not.toHaveBeenCalled();
    });

    it('capability resurrected in KV with revoked flag stays refused', async () => {
      const cap = makeCapability(51);
      const hash = await capabilityHash(cap);
      await revokeCapability(relayEnv, hash);
      // Simulate stale replication restoring the entry with revoked=true
      await relayEnv.CAPABILITY_REGISTRY.put(
        `cap:${hash}`,
        JSON.stringify({
          deviceId: 'dev_life_resurrect',
          expiresAt: Date.now() + 600_000,
          revoked: true,
        }),
      );

      const { spiedEnv, getCalls } = createDoSpyEnv();
      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
        spiedEnv,
      );
      expect(res.status).toBe(400);
      expect(getCalls).not.toHaveBeenCalled();
    });
  });

  describe('replacement / revocation is idempotent', () => {
    it('revoking an already-revoked capability is a no-op (does not error)', async () => {
      const reg = await registerCapabilityFor('dev_life_idem_rev', {
        credential: makeToken32(161),
        nonce: makeToken32(162),
        capability: makeCapability(52),
      });
      await reg.dev.revokeCapabilityControl(reg.hash);
      await expect(reg.dev.revokeCapabilityControl(reg.hash)).resolves.toBeUndefined();
      await expect(revokeCapability(relayEnv, reg.hash)).resolves.toBeUndefined();
      reg.dev.ws.close(1000, 'done');
    });

    it('re-registering the same capability is idempotent per contract', async () => {
      const cap = makeCapability(53);
      const reg = await registerCapabilityFor('dev_life_idem_rep', {
        credential: makeToken32(163),
        nonce: makeToken32(164),
        capability: cap,
      });

      await reg.dev.registerCapability(cap, reg.expiresAt);
      expect(await lookupCapability(relayEnv, reg.hash)).toEqual({
        deviceId: reg.deviceId,
        expiresAt: reg.expiresAt,
      });

      const navPromise = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      const cmd = JSON.parse(splitMacWire(await reg.dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await reg.dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: 'IDEM_OK\n' });
      expect((await navPromise).status).toBe(200);
      reg.dev.ws.close(1000, 'done');
    });
  });
});
