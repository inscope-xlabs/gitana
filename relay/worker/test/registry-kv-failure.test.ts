/**
 * E2 — KV read/write/delete failures fail closed with safe canonical errors.
 *
 * Plan reference: §7 "Deficiencies and required tests" item 8.
 *
 * Contract confirmed from `src/index.ts`, `src/errors.ts`, and `test/response-shape.test.ts`:
 *   - Unhandled KV transport failures fail closed immediately with `500 RELAY_INTERNAL`,
 *     canonical error schema, `Cache-Control: no-store`, and zero retries.
 *   - Corrupted KV JSON returns `400 VALIDATION_FAILED` with no partial parse.
 */
import { afterEach, describe, expect, it, vi } from 'vitest';

import worker from '../src/index';
import { ROUTES } from '../src/limits';
import { logSink } from '../src/logger';
import { resetEdgeRateLimit } from '../src/rate-limit';
import {
  capabilityHash,
  credentialVerifier,
  lookupCapability,
  registerCapability,
  registerDevice,
  revokeCapability,
  revokeDevice,
} from '../src/registry';
import {
  assertCanonicalErrorBody,
  createDoSpyEnv,
  installFailingKv,
  makeCapability,
  makeToken32,
  relayEnv,
} from './helpers';

describe('E2 — KV failure resilience', () => {
  const restores: (() => void)[] = [];

  afterEach(() => {
    while (restores.length > 0) {
      restores.pop()!();
    }
    resetEdgeRateLimit();
    vi.restoreAllMocks();
  });

  describe('read failures', () => {
    it('KV get throws -> response matches canonical RELAY_INTERNAL error, never contacts DO', async () => {
      const cap = makeCapability(80);
      const hash = await capabilityHash(cap);
      const secretMsg = `KV_TRANSPORT_ERROR cap:${hash} dev_secret_id`;
      const { spiedEnv, getCalls } = createDoSpyEnv();
      const fault = installFailingKv(
        'CAPABILITY_REGISTRY',
        'get',
        new Error(secretMsg),
        spiedEnv,
      );
      restores.push(fault.restore);

      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
        fault.envWithFault,
      );
      expect(res.status).toBe(500);
      expect(res.headers.get('cache-control')).toBe('no-store');
      expect(getCalls).not.toHaveBeenCalled();

      const text = await res.text();
      expect(text).not.toContain(hash);
      expect(text).not.toContain('KV_TRANSPORT_ERROR');
      assertCanonicalErrorBody(JSON.parse(text), 'RELAY_INTERNAL');
    });

    it('KV get returns corrupted JSON -> refused (400), no partial parse, no DO contact', async () => {
      const cap = makeCapability(81);
      const hash = await capabilityHash(cap);
      await relayEnv.CAPABILITY_REGISTRY.put(`cap:${hash}`, '{"deviceId":"dev_partial"');

      const { spiedEnv, getCalls } = createDoSpyEnv();
      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
        spiedEnv,
      );
      expect(res.status).toBe(400);
      expect(getCalls).not.toHaveBeenCalled();
      const text = await res.text();
      expect(text).not.toContain('dev_partial');
      assertCanonicalErrorBody(JSON.parse(text), 'VALIDATION_FAILED');
    });

    it('KV get timeout error -> fails closed without contacting DO', async () => {
      const cap = makeCapability(82);
      const { spiedEnv, getCalls } = createDoSpyEnv();
      const fault = installFailingKv(
        'CAPABILITY_REGISTRY',
        'get',
        new Error('KV read timed out after 5000ms'),
        spiedEnv,
      );
      restores.push(fault.restore);

      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
        fault.envWithFault,
      );
      expect(res.status).toBe(500);
      expect(getCalls).not.toHaveBeenCalled();
      assertCanonicalErrorBody(await res.json(), 'RELAY_INTERNAL');
    });

    it('DEVICE_REGISTRY get throws during connect -> fails closed without contacting DO', async () => {
      const cred = makeToken32(180);
      const nonce = makeToken32(181);
      const { spiedEnv, getCalls } = createDoSpyEnv();
      const fault = installFailingKv(
        'DEVICE_REGISTRY',
        'get',
        new Error('DEVICE_KV_CONN_RESET at src/registry.ts:117'),
        spiedEnv,
      );
      restores.push(fault.restore);

      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
          headers: {
            Upgrade: 'websocket',
            Authorization: `Bearer ${cred}`,
            'Gitana-Device-Nonce': nonce,
          },
        }),
        fault.envWithFault,
      );
      expect(res.status).toBe(500);
      expect(getCalls).not.toHaveBeenCalled();
      const text = await res.text();
      expect(text).not.toContain('DEVICE_KV_CONN_RESET');
      assertCanonicalErrorBody(JSON.parse(text), 'RELAY_INTERNAL');
    });
  });

  describe('write failures', () => {
    it('KV put throws -> registration rejects, leaves no half-registered state, never reaches DO', async () => {
      const cap = makeCapability(83);
      const hash = await capabilityHash(cap);
      const { spiedEnv, getCalls } = createDoSpyEnv();
      const fault = installFailingKv(
        'CAPABILITY_REGISTRY',
        'put',
        new Error('KV write quota exceeded'),
        spiedEnv,
      );
      restores.push(fault.restore);

      await expect(
        registerCapability(fault.envWithFault, hash, 'dev_kv_write_fail', Date.now() + 600_000),
      ).rejects.toThrow('KV write quota exceeded');

      expect(await lookupCapability(relayEnv, hash)).toBeNull();
      expect(getCalls).not.toHaveBeenCalled();
    });
  });

  describe('delete failures (revocation path)', () => {
    it('KV delete throws -> revocation propagates failure and preserves the entry cleanly', async () => {
      const cap = makeCapability(84);
      const hash = await capabilityHash(cap);
      await registerCapability(relayEnv, hash, 'dev_kv_del_fail', Date.now() + 600_000);

      const fault = installFailingKv(
        'CAPABILITY_REGISTRY',
        'delete',
        new Error('KV delete transient failure'),
      );
      restores.push(fault.restore);

      await expect(revokeCapability(fault.envWithFault, hash)).rejects.toThrow(
        'KV delete transient failure',
      );
      // Entry remains in KV rather than disappearing silently or leaving orphaned half-state
      expect(await relayEnv.CAPABILITY_REGISTRY.get(`cap:${hash}`)).not.toBeNull();

      // Same invariant on DEVICE_REGISTRY revocation
      const cred = makeToken32(182);
      const verifier = await credentialVerifier(cred);
      await registerDevice(relayEnv, verifier, 'dev_kv_dev_del_fail');
      const devFault = installFailingKv(
        'DEVICE_REGISTRY',
        'delete',
        new Error('DEVICE_KV delete failed'),
      );
      restores.push(devFault.restore);
      await expect(revokeDevice(devFault.envWithFault, verifier)).rejects.toThrow(
        'DEVICE_KV delete failed',
      );
      expect(await relayEnv.DEVICE_REGISTRY.get(`dev:${verifier}`)).not.toBeNull();
    });
  });

  describe('error body and logging safety', () => {
    it('KV failure response and logs leak no key, value, exception text, or stack trace', async () => {
      const logged: string[] = [];
      vi.spyOn(logSink, 'write').mockImplementation((entry) => {
        logged.push(JSON.stringify(entry));
      });

      const cap = makeCapability(85);
      const hash = await capabilityHash(cap);
      const secretKey = `cap:${hash}`;
      const secretVal = 'dev_secret_leak_value_999';
      const transportMsg = `Error: KV_SECRET_MSG key=${secretKey} val=${secretVal}\n    at KV.get (src/registry.ts:66:3)`;

      const fault = installFailingKv('CAPABILITY_REGISTRY', 'get', new Error(transportMsg));
      restores.push(fault.restore);

      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
        fault.envWithFault,
      );
      expect(res.status).toBe(500);
      expect(res.headers.get('cache-control')).toBe('no-store');
      const text = await res.text();
      assertCanonicalErrorBody(JSON.parse(text), 'RELAY_INTERNAL');

      for (const output of [text, ...logged]) {
        expect(output).not.toContain(secretKey);
        expect(output).not.toContain(hash);
        expect(output).not.toContain(cap);
        expect(output).not.toContain(secretVal);
        expect(output).not.toContain('KV_SECRET_MSG');
        expect(output).not.toMatch(/\bat\s+\S+:\d+:\d+/);
        expect(output).not.toContain('src/registry.ts');
      }
    });
  });

  describe('retry behaviour', () => {
    it('confirmed from registry.ts: single KV get/put per operation with no blind retry', async () => {
      const cap = makeCapability(86);
      const hash = await capabilityHash(cap);
      const getFault = installFailingKv(
        'CAPABILITY_REGISTRY',
        'get',
        new Error('transient read error'),
      );
      restores.push(getFault.restore);

      await expect(lookupCapability(getFault.envWithFault, hash)).rejects.toThrow();
      expect(getFault.calls.filter((c) => c.op === 'get')).toHaveLength(1);

      const putFault = installFailingKv(
        'CAPABILITY_REGISTRY',
        'put',
        new Error('transient write error'),
      );
      restores.push(putFault.restore);
      await expect(
        registerCapability(putFault.envWithFault, hash, 'dev_no_retry', Date.now() + 600_000),
      ).rejects.toThrow();
      expect(putFault.calls.filter((c) => c.op === 'put')).toHaveLength(1);
    });
  });
});
