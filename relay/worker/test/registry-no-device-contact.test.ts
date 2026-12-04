/**
 * E2 — Invalid capabilities cause zero device contact.
 *
 * Plan reference: §7 "Deficiencies and required tests" item 6.
 *
 * Proves that every invalid, unknown, expired, malformed, or revoked
 * capability is refused before forwarding to any Durable Object.
 */
import { afterEach, describe, expect, it, vi } from 'vitest';

import worker from '../src/index';
import { ROUTES } from '../src/limits';
import { splitMacWire } from '../src/mac';
import { getEdgeRateLimitState, resetEdgeRateLimit } from '../src/rate-limit';
import { capabilityHash, revokeCapability } from '../src/registry';
import type { Env } from '../src/types';
import {
  assertCanonicalErrorBody,
  createDoSpyEnv,
  makeCapability,
  makeToken32,
  registerCapabilityFor,
  relayEnv,
} from './helpers';

function createKvAndDoSpyEnv(): {
  env: Env;
  kvGetCalls: ReturnType<typeof vi.fn>;
  doGetCalls: ReturnType<typeof vi.fn>;
} {
  const kvGetCalls = vi.fn();
  const { spiedEnv, getCalls: doGetCalls } = createDoSpyEnv();
  const realKv = spiedEnv.CAPABILITY_REGISTRY;

  const spiedKv = {
    async get(key: string, options?: unknown) {
      kvGetCalls(key);
      return (realKv.get as (k: string, o?: unknown) => Promise<unknown>)(key, options);
    },
    put(key: string, value: string | ArrayBuffer | ArrayBufferView | ReadableStream, opts?: KVNamespacePutOptions) {
      return realKv.put(key, value, opts);
    },
    delete(key: string) {
      return realKv.delete(key);
    },
    list(opts?: KVNamespaceListOptions) {
      return realKv.list(opts);
    },
    getWithMetadata(key: string, opts?: unknown) {
      return (realKv.getWithMetadata as (k: string, o?: unknown) => Promise<unknown>)(key, opts);
    },
  } as unknown as KVNamespace;

  return {
    env: {
      ...spiedEnv,
      CAPABILITY_REGISTRY: spiedKv,
    },
    kvGetCalls,
    doGetCalls,
  };
}

async function present(
  capQueryValue: string | null,
  customEnv?: Env,
  method = 'GET',
): Promise<Response> {
  const url =
    capQueryValue === null
      ? `https://relay.example${ROUTES.NAVIGATION}`
      : `https://relay.example${ROUTES.NAVIGATION}?t=${capQueryValue}&cmd=status&seq=1`;
  return worker.fetch(new Request(url, { method }), customEnv ?? relayEnv);
}

describe('E2 — Invalid capability causes zero device contact', () => {
  afterEach(() => {
    resetEdgeRateLimit();
    vi.useRealTimers();
  });

  describe('unknown capability', () => {
    it('unknown capability refused with zero DO invocations', async () => {
      const { env, doGetCalls } = createKvAndDoSpyEnv();
      const res = await present(makeCapability(60), env);
      expect(res.status).toBe(400);
      expect(doGetCalls).not.toHaveBeenCalled();
      assertCanonicalErrorBody(await res.json(), 'VALIDATION_FAILED');
    });

    it('syntactically-valid but unregistered capability refused with zero DO invocations', async () => {
      const { env, doGetCalls } = createKvAndDoSpyEnv();
      const res = await present('cap_ValidSyntaxNotRegistered1', env);
      expect(res.status).toBe(400);
      expect(doGetCalls).not.toHaveBeenCalled();
    });

    it('capability with valid format but no hash match refused with zero DO invocations', async () => {
      const { env, kvGetCalls, doGetCalls } = createKvAndDoSpyEnv();
      const cap = makeCapability(61);
      const res = await present(cap, env);
      expect(res.status).toBe(400);
      expect(kvGetCalls).toHaveBeenCalledTimes(1);
      expect(doGetCalls).not.toHaveBeenCalled();
    });
  });

  describe('expired capability', () => {
    it('expired capability refused with zero DO invocations', async () => {
      const cap = makeCapability(62);
      const hash = await capabilityHash(cap);
      await relayEnv.CAPABILITY_REGISTRY.put(
        `cap:${hash}`,
        JSON.stringify({ deviceId: 'dev_nocontact_exp', expiresAt: Date.now() - 10_000 }),
      );

      const { env, doGetCalls } = createKvAndDoSpyEnv();
      const res = await present(cap, env);
      expect(res.status).toBe(400);
      expect(doGetCalls).not.toHaveBeenCalled();
    });

    it('capability at expiry boundary refused with zero DO invocations', async () => {
      vi.useFakeTimers();
      vi.setSystemTime(new Date('2026-12-04T16:00:00.000Z'));

      const cap = makeCapability(63);
      const hash = await capabilityHash(cap);
      await relayEnv.CAPABILITY_REGISTRY.put(
        `cap:${hash}`,
        JSON.stringify({ deviceId: 'dev_nocontact_boundary', expiresAt: Date.now() }),
      );

      const { env, doGetCalls } = createKvAndDoSpyEnv();
      const res = await present(cap, env);
      expect(res.status).toBe(400);
      expect(doGetCalls).not.toHaveBeenCalled();
    });
  });

  describe('malformed capability', () => {
    it('capability with wrong prefix refused with zero DO invocations', async () => {
      const { env, doGetCalls } = createKvAndDoSpyEnv();
      const res = await present('tok_AAAAAAAAAAAAAAAAAAAAAA', env);
      expect(res.status).toBe(400);
      expect(doGetCalls).not.toHaveBeenCalled();
    });

    it('capability with wrong length refused with zero DO invocations', async () => {
      const { env, doGetCalls } = createKvAndDoSpyEnv();
      const resShort = await present('cap_short', env);
      const resLong = await present(`cap_${'A'.repeat(23)}`, env);
      expect(resShort.status).toBe(400);
      expect(resLong.status).toBe(400);
      expect(doGetCalls).not.toHaveBeenCalled();
    });

    it('capability with non-base64url characters refused with zero DO invocations', async () => {
      const { env, doGetCalls } = createKvAndDoSpyEnv();
      const res = await present('cap_AAAAAAAAAAAAAAAAAAAA+/', env);
      expect(res.status).toBe(400);
      expect(doGetCalls).not.toHaveBeenCalled();
    });

    it('empty capability refused with zero DO invocations', async () => {
      const { env, doGetCalls } = createKvAndDoSpyEnv();
      const res = await present('', env);
      expect(res.status).toBe(400);
      expect(doGetCalls).not.toHaveBeenCalled();
    });

    it('missing capability parameter refused with zero DO invocations', async () => {
      const { env, doGetCalls } = createKvAndDoSpyEnv();
      const res = await present(null, env);
      expect(res.status).toBe(400);
      expect(doGetCalls).not.toHaveBeenCalled();
    });
  });

  describe('revoked capability', () => {
    it('revoked capability refused with zero DO invocations', async () => {
      const cap = makeCapability(64);
      const hash = await capabilityHash(cap);
      await relayEnv.CAPABILITY_REGISTRY.put(
        `cap:${hash}`,
        JSON.stringify({ deviceId: 'dev_nocontact_rev', expiresAt: Date.now() + 600_000 }),
      );
      await revokeCapability(relayEnv, hash);

      const { env, doGetCalls } = createKvAndDoSpyEnv();
      const res = await present(cap, env);
      expect(res.status).toBe(400);
      expect(doGetCalls).not.toHaveBeenCalled();
    });

    it('capability after session end refused with zero DO invocations', async () => {
      const reg = await registerCapabilityFor('dev_nocontact_sess_end', {
        credential: makeToken32(165),
        nonce: makeToken32(166),
        capability: makeCapability(65),
      });
      await reg.dev.endSessionControl();
      for (let i = 0; i < 100; i += 1) {
        if ((await relayEnv.CAPABILITY_REGISTRY.get(`cap:${reg.hash}`)) === null) break;
        await new Promise((resolve) => setTimeout(resolve, 10));
      }

      const { env, doGetCalls } = createKvAndDoSpyEnv();
      const res = await present(reg.capability, env);
      expect(res.status).toBe(400);
      expect(doGetCalls).not.toHaveBeenCalled();
      reg.dev.ws.close(1000, 'done');
    });
  });

  describe('malformed registry record', () => {
    it('record failing parse refused with zero DO invocations', async () => {
      const cap = makeCapability(66);
      const hash = await capabilityHash(cap);
      await relayEnv.CAPABILITY_REGISTRY.put(`cap:${hash}`, '{broken-json');

      const { env, doGetCalls } = createKvAndDoSpyEnv();
      const res = await present(cap, env);
      expect(res.status).toBe(400);
      expect(doGetCalls).not.toHaveBeenCalled();
    });

    it('record with missing deviceId refused with zero DO invocations', async () => {
      const cap = makeCapability(67);
      const hash = await capabilityHash(cap);
      await relayEnv.CAPABILITY_REGISTRY.put(
        `cap:${hash}`,
        JSON.stringify({ expiresAt: Date.now() + 600_000 }),
      );

      const { env, doGetCalls } = createKvAndDoSpyEnv();
      const res = await present(cap, env);
      expect(res.status).toBe(400);
      expect(doGetCalls).not.toHaveBeenCalled();
    });
  });

  describe('ordering assertions', () => {
    it('form refusal occurs before hash lookup (assert KV lookup spy zero)', async () => {
      const { env, kvGetCalls, doGetCalls } = createKvAndDoSpyEnv();
      const res = await present('bad_format_cap', env);
      expect(res.status).toBe(400);
      expect(kvGetCalls).not.toHaveBeenCalled();
      expect(doGetCalls).not.toHaveBeenCalled();
    });

    it('disallowed HTTP method refusal occurs before rate-limit, hash lookup, and DO', async () => {
      const { env, kvGetCalls, doGetCalls } = createKvAndDoSpyEnv();
      const res = await present(makeCapability(68), env, 'POST');
      expect(res.status).toBe(405);
      expect(getEdgeRateLimitState('default').count).toBe(0);
      expect(kvGetCalls).not.toHaveBeenCalled();
      expect(doGetCalls).not.toHaveBeenCalled();
    });
  });

  describe('valid capability reaches exactly one DO', () => {
    it('valid capability invokes DO exactly once (positive control)', async () => {
      const cap = makeCapability(69);
      const reg = await registerCapabilityFor('dev_nocontact_positive', {
        credential: makeToken32(167),
        nonce: makeToken32(168),
        capability: cap,
      });

      const { env, doGetCalls } = createKvAndDoSpyEnv();
      const navPromise = present(cap, env);
      const cmd = JSON.parse(splitMacWire(await reg.dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await reg.dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: 'POSITIVE_OK\n' });

      const res = await navPromise;
      expect(res.status).toBe(200);
      expect(doGetCalls).toHaveBeenCalledTimes(1);
      reg.dev.ws.close(1000, 'done');
    });
  });
});
