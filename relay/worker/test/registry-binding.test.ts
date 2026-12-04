/**
 * E2 — Capability->device binding.
 *
 * Plan reference: §7 "Deficiencies and required tests" item 4.
 *
 * Proves:
 *   - a capability routes only to the device registered for its hash
 *   - a caller-supplied device ID is never honoured
 *   - a capability for one device cannot reach a different device
 */
import { SELF } from 'cloudflare:test';
import { afterEach, describe, expect, it } from 'vitest';

import worker from '../src/index';
import { ROUTES } from '../src/limits';
import { splitMacWire } from '../src/mac';
import { resetEdgeRateLimit } from '../src/rate-limit';
import { capabilityHash, lookupCapability } from '../src/registry';
import {
  assertCanonicalErrorBody,
  connectDevice,
  createDoSpyEnv,
  makeCapability,
  makeToken32,
  registerCapabilityFor,
  relayEnv,
} from './helpers';

describe('E2 — Capability->device binding', () => {
  afterEach(() => {
    resetEdgeRateLimit();
  });

  describe('correct binding accepted', () => {
    it('capability registered for device A routes to device A', async () => {
      const regA = await registerCapabilityFor('dev_bind_a1', {
        credential: makeToken32(101),
        nonce: makeToken32(102),
        capability: makeCapability(11),
      });
      const devB = await connectDevice({
        deviceId: 'dev_bind_b1',
        credential: makeToken32(103),
        nonce: makeToken32(104),
      });

      const { spiedEnv, invokedDeviceNames } = createDoSpyEnv();
      const navPromise = worker.fetch(
        new Request(
          `https://relay.example${ROUTES.NAVIGATION}?t=${regA.capability}&cmd=status&seq=1`,
        ),
        spiedEnv,
      );

      const cmdWire = splitMacWire(await regA.dev.messages.next());
      expect(cmdWire).not.toBeNull();
      const cmd = JSON.parse(cmdWire!.envelopeJson) as {
        correlation_id: string;
        device_id: string;
      };
      expect(cmd.device_id).toBe(regA.deviceId);
      await regA.dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: 'DEVICE_A_OK\n' });

      const res = await navPromise;
      expect(res.status).toBe(200);
      expect(await res.text()).toBe('DEVICE_A_OK\n');
      expect(invokedDeviceNames).toEqual([regA.deviceId]);
      expect(invokedDeviceNames).not.toContain(devB.deviceId);

      regA.dev.ws.close(1000, 'done');
      devB.ws.close(1000, 'done');
    });
  });

  describe('caller-supplied device ID rejected or ignored', () => {
    it('request with capability for A and deviceId=B in body is refused', async () => {
      const regA = await registerCapabilityFor('dev_bind_a2', {
        credential: makeToken32(105),
        nonce: makeToken32(106),
        capability: makeCapability(12),
      });
      const { spiedEnv, getCalls } = createDoSpyEnv();

      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${regA.capability}`, {
          method: 'POST',
          headers: { 'content-type': 'application/json' },
          body: JSON.stringify({ deviceId: 'dev_bind_b2' }),
        }),
        spiedEnv,
      );

      expect(res.status).toBe(405);
      expect(res.headers.get('allow')).toBe('GET');
      expect(getCalls).not.toHaveBeenCalled();
      assertCanonicalErrorBody(await res.json(), 'METHOD_NOT_ALLOWED');
      regA.dev.ws.close(1000, 'done');
    });

    it('request with capability for A and deviceId=B in query is refused', async () => {
      const regA = await registerCapabilityFor('dev_bind_a3', {
        credential: makeToken32(107),
        nonce: makeToken32(108),
        capability: makeCapability(13),
      });
      const { spiedEnv, getCalls } = createDoSpyEnv();

      const res = await worker.fetch(
        new Request(
          `https://relay.example${ROUTES.NAVIGATION}?t=${regA.capability}&deviceId=dev_bind_b3&cmd=status&seq=1`,
        ),
        spiedEnv,
      );

      expect(res.status).toBe(400);
      expect(getCalls).not.toHaveBeenCalled();
      assertCanonicalErrorBody(await res.json(), 'VALIDATION_FAILED');
      regA.dev.ws.close(1000, 'done');
    });

    it('request with capability for A and deviceId=B in header never honours B (routes only to A)', async () => {
      const regA = await registerCapabilityFor('dev_bind_a4', {
        credential: makeToken32(109),
        nonce: makeToken32(110),
        capability: makeCapability(14),
      });
      const devB = await connectDevice({
        deviceId: 'dev_bind_b4',
        credential: makeToken32(111),
        nonce: makeToken32(112),
      });
      const { spiedEnv, invokedDeviceNames } = createDoSpyEnv();

      const navPromise = worker.fetch(
        new Request(
          `https://relay.example${ROUTES.NAVIGATION}?t=${regA.capability}&cmd=status&seq=1`,
          {
            headers: {
              'X-Gitana-Internal-Device-Id': devB.deviceId,
              'X-Device-Id': devB.deviceId,
            },
          },
        ),
        spiedEnv,
      );

      const cmd = JSON.parse(splitMacWire(await regA.dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
        device_id: string;
      };
      expect(cmd.device_id).toBe(regA.deviceId);
      await regA.dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: 'ONLY_A\n' });

      const res = await navPromise;
      expect(res.status).toBe(200);
      expect(invokedDeviceNames).toEqual([regA.deviceId]);
      expect(invokedDeviceNames).not.toContain(devB.deviceId);

      regA.dev.ws.close(1000, 'done');
      devB.ws.close(1000, 'done');
    });

    it('request with capability for A and no deviceId -> routes to A, not refused', async () => {
      const regA = await registerCapabilityFor('dev_bind_a5', {
        credential: makeToken32(113),
        nonce: makeToken32(114),
        capability: makeCapability(15),
      });
      const navPromise = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${regA.capability}&cmd=status&seq=1`,
      );
      const cmd = JSON.parse(splitMacWire(await regA.dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await regA.dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: 'ROUTED_A\n' });

      const res = await navPromise;
      expect(res.status).toBe(200);
      expect(await res.text()).toBe('ROUTED_A\n');
      regA.dev.ws.close(1000, 'done');
    });
  });

  describe('wrong-device refusal', () => {
    it('capability for A cannot reach device B (assert B namespace not invoked)', async () => {
      const regA = await registerCapabilityFor('dev_bind_a6', {
        credential: makeToken32(115),
        nonce: makeToken32(116),
        capability: makeCapability(16),
      });
      const devB = await connectDevice({
        deviceId: 'dev_bind_b6',
        credential: makeToken32(117),
        nonce: makeToken32(118),
      });

      const { spiedEnv, invokedDeviceNames } = createDoSpyEnv();
      const navPromise = worker.fetch(
        new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${regA.capability}`),
        spiedEnv,
      );
      const cmd = JSON.parse(splitMacWire(await regA.dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await regA.dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: 'BASE_A\n' });

      expect((await navPromise).status).toBe(200);
      expect(invokedDeviceNames).toEqual([regA.deviceId]);
      expect(invokedDeviceNames).not.toContain(devB.deviceId);

      regA.dev.ws.close(1000, 'done');
      devB.ws.close(1000, 'done');
    });

    it('capability cannot target a wildcard or broadcast channel', async () => {
      for (const wildcardDevice of ['*', 'dev_*', 'broadcast', 'all']) {
        const cap = makeCapability();
        const hash = await capabilityHash(cap);
        await relayEnv.CAPABILITY_REGISTRY.put(
          `cap:${hash}`,
          JSON.stringify({ deviceId: wildcardDevice, expiresAt: Date.now() + 600_000 }),
        );
        const { spiedEnv, getCalls } = createDoSpyEnv();
        const res = await worker.fetch(
          new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
          spiedEnv,
        );
        expect(res.status).toBe(400);
        expect(getCalls).not.toHaveBeenCalled();
        assertCanonicalErrorBody(await res.json(), 'VALIDATION_FAILED');
      }
    });

    it('unknown device for a valid hash is refused (unregistered or offline)', async () => {
      const cap = makeCapability(17);
      const hash = await capabilityHash(cap);
      await relayEnv.CAPABILITY_REGISTRY.put(
        `cap:${hash}`,
        JSON.stringify({ deviceId: 'dev_never_connected_xyz', expiresAt: Date.now() + 600_000 }),
      );

      const res = await SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      expect(res.status).toBe(503);
      assertCanonicalErrorBody(await res.json(), 'DEVICE_OFFLINE');
    });
  });

  describe('binding tuple integrity', () => {
    it('relay forwards capability, command, params, and seq verbatim and propagates phone binding refusal', async () => {
      const regA = await registerCapabilityFor('dev_bind_tuple', {
        credential: makeToken32(119),
        nonce: makeToken32(120),
        capability: makeCapability(18),
      });

      const navPromise = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${regA.capability}&cmd=set&field=title&value=hello&seq=7`,
      );
      const cmd = JSON.parse(splitMacWire(await regA.dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
        payload: {
          t: string;
          cmd: string;
          params: { name: string; value: string }[];
          seq: number;
        };
      };
      // Relay passes full capability + command tuple to authoritative phone record
      expect(cmd.payload).toEqual({
        t: regA.capability,
        cmd: 'set',
        params: [
          { name: 'field', value: 'title' },
          { name: 'value', value: 'hello' },
        ],
        seq: 7,
      });

      // Phone rejects altered seq/command against its authoritative binding tuple
      await regA.dev.sendNavReply(cmd.correlation_id, {
        http_status: 403,
        body: 'FORBIDDEN: binding mismatch\n',
        error_code: 'FORBIDDEN',
      });

      const res = await navPromise;
      expect(res.status).toBe(403);
      expect(await res.text()).toBe('FORBIDDEN: binding mismatch\n');
      regA.dev.ws.close(1000, 'done');
    });

    it('altering capability token by one character fails hash binding without reaching DO', async () => {
      const regA = await registerCapabilityFor('dev_bind_alter', {
        credential: makeToken32(121),
        nonce: makeToken32(122),
        capability: makeCapability(19),
      });
      const lastChar = regA.capability.slice(-1);
      const alteredCap =
        regA.capability.slice(0, -1) + (lastChar === 'A' ? 'B' : 'A');

      const { spiedEnv, getCalls } = createDoSpyEnv();
      const res = await worker.fetch(
        new Request(
          `https://relay.example${ROUTES.NAVIGATION}?t=${alteredCap}&cmd=status&seq=1`,
        ),
        spiedEnv,
      );

      expect(res.status).toBe(400);
      expect(getCalls).not.toHaveBeenCalled();
      assertCanonicalErrorBody(await res.json(), 'VALIDATION_FAILED');
      regA.dev.ws.close(1000, 'done');
    });
  });

  describe('hash-only storage invariant', () => {
    it('registry KV key/value contains the hash, not the plaintext capability or query/body', async () => {
      const cap = makeCapability(20);
      const regA = await registerCapabilityFor('dev_bind_hashonly', {
        credential: makeToken32(123),
        nonce: makeToken32(124),
        capability: cap,
      });

      const navPromise = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=set&field=secret_f&value=secret_v&seq=1`,
      );
      const cmd = JSON.parse(splitMacWire(await regA.dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await regA.dev.sendNavReply(cmd.correlation_id, {
        http_status: 200,
        body: 'SECRET_REPLY_CONTENT\n',
      });
      expect((await navPromise).status).toBe(200);

      const kvValue = await relayEnv.CAPABILITY_REGISTRY.get(`cap:${regA.hash}`);
      expect(kvValue).not.toBeNull();
      expect(kvValue!).not.toContain(cap);
      expect(kvValue!).not.toContain('secret_f');
      expect(kvValue!).not.toContain('secret_v');
      expect(kvValue!).not.toContain('SECRET_REPLY_CONTENT');
      expect(JSON.parse(kvValue!)).toEqual({
        deviceId: regA.deviceId,
        expiresAt: regA.expiresAt,
      });
      expect(await lookupCapability(relayEnv, regA.hash)).toEqual({
        deviceId: regA.deviceId,
        expiresAt: regA.expiresAt,
      });
      regA.dev.ws.close(1000, 'done');
    });
  });
});
