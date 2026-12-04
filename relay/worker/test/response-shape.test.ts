import { SELF } from 'cloudflare:test';
import { afterEach, describe, expect, it } from 'vitest';

import { relayErrorResponse } from '../src/errors';
import type { RelayErrorCode } from '../src/errors';
import worker from '../src/index';
import { LIMITS, ROUTES } from '../src/limits';
import { splitMacWire } from '../src/mac';
import { resetEdgeRateLimit } from '../src/rate-limit';
import type { Env } from '../src/types';
import {
  assertCanonicalErrorBody,
  connectDevice,
  makeToken32,
  relayEnv,
  TEST_CAPABILITY,
} from './helpers';

afterEach(() => {
  resetEdgeRateLimit();
});

function assertNoInternalLeak(text: string): void {
  expect(text).not.toMatch(/\bsrc\/|\.ts\b/i);
  expect(text).not.toMatch(/DeviceSession|RelayMacKeys|CapabilityRecord/);
  expect(text).not.toMatch(/last_device_seq|session_id|cap:|dev:/);
  expect(text).not.toMatch(/\n\s+at\s+|\bat\s+\S+:\d+:\d+/);
}

describe('E1 — Failure response shape', () => {
  describe('Cache-Control', () => {
    it('device-auth 401 carries Cache-Control: no-store', async () => {
      const res = await SELF.fetch(`https://relay.example${ROUTES.DEVICE_CONNECT}`);
      expect(res.status).toBe(401);
      expect(res.headers.get('cache-control')).toBe('no-store');
    });

    it('unknown-capability 400 carries Cache-Control: no-store', async () => {
      const res = await SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}&cmd=status&seq=1`,
      );
      expect(res.status).toBe(400);
      expect(res.headers.get('cache-control')).toBe('no-store');
    });

    it('rate-limit 429 carries Cache-Control: no-store', async () => {
      const ip = '203.0.113.10';
      for (let i = 0; i < LIMITS.EDGE_RATE_LIMIT_PER_MINUTE; i += 1) {
        await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`, {
          headers: { 'cf-connecting-ip': ip },
        });
      }
      const res = await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`, {
        headers: { 'cf-connecting-ip': ip },
      });
      expect(res.status).toBe(429);
      expect(res.headers.get('cache-control')).toBe('no-store');
    });

    it('DO unavailable 503 carries Cache-Control: no-store', async () => {
      const dev = await connectDevice({ deviceId: 'dev_shape_offline' });
      const cap = 'cap_SHAPEOFFLINE0000000001';
      await dev.registerCapability(cap);
      dev.ws.close(1000, 'offline');
      await dev.messages.waitForClose();

      const res = await SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      expect(res.status).toBe(503);
      expect(res.headers.get('cache-control')).toBe('no-store');
    });

    it('form validation 400 carries Cache-Control: no-store', async () => {
      const res = await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=invalid`);
      expect(res.status).toBe(400);
      expect(res.headers.get('cache-control')).toBe('no-store');
    });

    it('successful /navigate response carries Cache-Control: no-store', async () => {
      const dev = await connectDevice({ deviceId: 'dev_shape_ok' });
      const cap = 'cap_SHAPEOK000000000000001';
      await dev.registerCapability(cap);

      const navPromise = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      const cmdWire = splitMacWire(await dev.messages.next());
      const cmd = JSON.parse(cmdWire!.envelopeJson) as { correlation_id: string };
      await dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: 'STATE ACTIVE\n' });

      const res = await navPromise;
      expect(res.status).toBe(200);
      expect(res.headers.get('cache-control')).toBe('no-store');
      dev.ws.close(1000, 'done');
    });

    it('GET /health response header matches contract (no-store)', async () => {
      const res = await SELF.fetch(`https://relay.example${ROUTES.HEALTH}`);
      expect(res.status).toBe(200);
      expect(res.headers.get('cache-control')).toBe('no-store');
    });
  });

  describe('canonical error body shape', () => {
    it.each<[RelayErrorCode, number]>([
      ['RELAY_AUTH_FAILED', 401],
      ['RELAY_FORBIDDEN', 403],
      ['NOT_FOUND', 404],
      ['METHOD_NOT_ALLOWED', 405],
      ['PAYLOAD_TOO_LARGE', 413],
      ['RATE_LIMITED', 429],
      ['DEVICE_OFFLINE', 503],
      ['OUTCOME_UNKNOWN', 504],
    ])('%s (%i) body matches errors.ts schema with no extra fields', async (code, expectedStatus) => {
      const res = relayErrorResponse(code, 'Sanitized error message');
      expect(res.status).toBe(expectedStatus);
      expect(res.headers.get('cache-control')).toBe('no-store');
      expect(res.headers.get('content-type')).toBe('application/json; charset=utf-8');
      assertCanonicalErrorBody(await res.json(), code);
    });
  });

  describe('internal exception leak prevention', () => {
    it('forced KV error yields generic error body, not KV exception text', async () => {
      const badEnv: Env = {
        ...relayEnv,
        CAPABILITY_REGISTRY: {
          ...relayEnv.CAPABILITY_REGISTRY,
          async get() {
            throw new Error(
              'KV_INTERNAL_SECRET_FAIL at src/registry.ts:66 cap:deadbeef last_device_seq DeviceSession',
            );
          },
        } as unknown as KVNamespace,
      };

      const res = await worker.fetch(
        new Request(
          `https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}&cmd=status&seq=1`,
        ),
        badEnv,
      );
      expect(res.status).toBe(500);
      expect(res.headers.get('cache-control')).toBe('no-store');
      const text = await res.text();
      expect(text).not.toContain('KV_INTERNAL_SECRET_FAIL');
      assertNoInternalLeak(text);
      assertCanonicalErrorBody(JSON.parse(text), 'RELAY_INTERNAL');
    });

    it('forced DO throw yields generic error body, not DO stack', async () => {
      const dev = await connectDevice({ deviceId: 'dev_shape_do_throw' });
      const cap = 'cap_SHAPEDOTHROW0000000001';
      await dev.registerCapability(cap);

      const badEnv: Env = {
        ...relayEnv,
        DEVICE_SESSION: {
          ...relayEnv.DEVICE_SESSION,
          idFromName(name: string) {
            return relayEnv.DEVICE_SESSION.idFromName(name);
          },
          get() {
            return {
              async fetch() {
                throw new Error(
                  'DO_CRASH in DeviceSession at src/device-session.ts:180 key=last_device_seq',
                );
              },
            } as unknown as DurableObjectStub;
          },
        } as unknown as DurableObjectNamespace,
      };

      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
        badEnv,
      );
      expect(res.status).toBe(500);
      expect(res.headers.get('cache-control')).toBe('no-store');
      const text = await res.text();
      expect(text).not.toContain('DO_CRASH');
      assertNoInternalLeak(text);
      assertCanonicalErrorBody(JSON.parse(text), 'RELAY_INTERNAL');
      dev.ws.close(1000, 'done');
    });

    it('failure bodies across routes contain no paths, type names, storage keys, or stack fragments', async () => {
      const responses = await Promise.all([
        SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=bad`),
        SELF.fetch(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
          headers: { Authorization: `Bearer ${makeToken32(99)}`, 'Gitana-Device-Nonce': makeToken32(98) },
        }),
        SELF.fetch('https://relay.example/unknown'),
        SELF.fetch(`https://relay.example${ROUTES.HEALTH}`, { method: 'DELETE' }),
      ]);
      for (const res of responses) {
        const text = await res.text();
        assertNoInternalLeak(text);
      }
    });
  });

  describe('bounded body size', () => {
    it('error response body under the configured maximum size', async () => {
      const res = await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=bad`);
      const text = await res.text();
      expect(new TextEncoder().encode(text).byteLength).toBeLessThan(LIMITS.MAX_NAV_REPLY_BYTES);
    });

    it('nav_reply body over MAX_NAV_REPLY_BYTES is refused with 413 PAYLOAD_TOO_LARGE', async () => {
      const dev = await connectDevice({ deviceId: 'dev_oversize_reply' });
      const cap = 'cap_OVERSIZEREPLY000000001';
      await dev.registerCapability(cap);

      const navPromise = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      const cmdWire = splitMacWire(await dev.messages.next());
      const cmd = JSON.parse(cmdWire!.envelopeJson) as { correlation_id: string };
      // Multi-byte UTF-8: 3000 * 3 = 9000 bytes > 8192 MAX_NAV_REPLY_BYTES
      await dev.sendNavReply(cmd.correlation_id, {
        http_status: 200,
        body: '€'.repeat(3000),
      });

      const res = await navPromise;
      expect(res.status).toBe(413);
      expect(res.headers.get('cache-control')).toBe('no-store');
      assertCanonicalErrorBody(await res.json(), 'PAYLOAD_TOO_LARGE');
      dev.ws.close(1000, 'done');
    });
  });

  describe('Content-Type', () => {
    it('all JSON responses have application/json and no response has a missing Content-Type', async () => {
      const health = await SELF.fetch(`https://relay.example${ROUTES.HEALTH}`);
      expect(health.headers.get('content-type')).toBe('application/json; charset=utf-8');

      const notFound = await SELF.fetch('https://relay.example/missing');
      expect(notFound.headers.get('content-type')).toBe('application/json; charset=utf-8');

      const badForm = await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=bad`);
      expect(badForm.headers.get('content-type')).toBe('application/json; charset=utf-8');

      const unauth = await SELF.fetch(`https://relay.example${ROUTES.DEVICE_CONNECT}`);
      expect(unauth.headers.get('content-type')).toBe('application/json; charset=utf-8');
    });
  });
});
