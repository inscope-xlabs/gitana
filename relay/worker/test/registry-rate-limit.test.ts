/**
 * E2 — Rate and abuse limits before expensive lookup and forward.
 *
 * Plan reference: §7 "Deficiencies and required tests" item 7.
 *
 * Rate-limit key model confirmed in `src/index.ts` and `src/rate-limit.ts`:
 *   per client IP (`cf-connecting-ip`, falling back to `x-forwarded-for`,
 *   then `'default'`) with limit `LIMITS.EDGE_RATE_LIMIT_PER_MINUTE` (60)
 *   per `LIMITS.RATE_LIMIT_WINDOW_MS` (60,000 ms).
 */
import { SELF } from 'cloudflare:test';
import { afterEach, describe, expect, it, vi } from 'vitest';

import worker from '../src/index';
import { LIMITS, ROUTES } from '../src/limits';
import { splitMacWire } from '../src/mac';
import { getEdgeRateLimitState, resetEdgeRateLimit } from '../src/rate-limit';
import type { Env } from '../src/types';
import {
  assertCanonicalErrorBody,
  createDoSpyEnv,
  makeCapability,
  makeToken32,
  registerCapabilityFor,
  TEST_CAPABILITY,
} from './helpers';

const LIMIT = LIMITS.EDGE_RATE_LIMIT_PER_MINUTE;
const WINDOW_MS = LIMITS.RATE_LIMIT_WINDOW_MS;

function createFullSpyEnv(): {
  env: Env;
  kvGetCalls: ReturnType<typeof vi.fn>;
  doGetCalls: ReturnType<typeof vi.fn>;
} {
  const kvGetCalls = vi.fn();
  const { spiedEnv, getCalls: doGetCalls } = createDoSpyEnv();
  const realKv = spiedEnv.CAPABILITY_REGISTRY;

  return {
    env: {
      ...spiedEnv,
      CAPABILITY_REGISTRY: {
        ...realKv,
        async get(key: string, options?: unknown) {
          kvGetCalls(key);
          return (realKv.get as (k: string, o?: unknown) => Promise<unknown>)(key, options);
        },
      } as unknown as KVNamespace,
    },
    kvGetCalls,
    doGetCalls,
  };
}

describe('E2 — Rate limits', () => {
  afterEach(() => {
    resetEdgeRateLimit();
    vi.useRealTimers();
  });

  describe('threshold behaviour', () => {
    it('N-1 passes, Nth at limit passes, N+1 refused with 429 canonical schema, no-store, Retry-After', async () => {
      const ip = '198.51.100.10';

      for (let i = 1; i < LIMIT; i += 1) {
        const res = await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`, {
          headers: { 'cf-connecting-ip': ip },
        });
        expect(res.status).toBe(400); // passed rate limit, reached lookup
      }
      expect(getEdgeRateLimitState(ip)).toMatchObject({ count: LIMIT - 1, remaining: 1 });

      // Nth request at limit passes rate limit
      const nthRes = await SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`,
        { headers: { 'cf-connecting-ip': ip } },
      );
      expect(nthRes.status).toBe(400);
      expect(getEdgeRateLimitState(ip)).toMatchObject({ count: LIMIT, remaining: 0 });

      // N+1 request refused with 429
      const overRes = await SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`,
        { headers: { 'cf-connecting-ip': ip } },
      );
      expect(overRes.status).toBe(429);
      expect(overRes.headers.get('cache-control')).toBe('no-store');
      expect(Number(overRes.headers.get('retry-after'))).toBeGreaterThanOrEqual(1);
      assertCanonicalErrorBody(await overRes.json(), 'RATE_LIMITED');
    });
  });

  describe('ordering — before capability parse, lookup, and forward', () => {
    it('rate-limited request does NOT reach capability parse, hash lookup, or DO forward', async () => {
      const ip = '198.51.100.11';
      for (let i = 0; i < LIMIT; i += 1) {
        await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`, {
          headers: { 'cf-connecting-ip': ip },
        });
      }

      const { env, kvGetCalls, doGetCalls } = createFullSpyEnv();
      // Even with a malformed capability, rate-limit fires BEFORE capability parse
      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.NAVIGATION}?t=not_a_valid_cap`, {
          headers: { 'cf-connecting-ip': ip },
        }),
        env,
      );
      expect(res.status).toBe(429);
      expect(kvGetCalls).not.toHaveBeenCalled();
      expect(doGetCalls).not.toHaveBeenCalled();
    });
  });

  describe('cooldown and recovery', () => {
    it('after cooldown period elapses, next request passes and is isolated per bucket', async () => {
      vi.useFakeTimers();
      vi.setSystemTime(new Date('2026-12-04T17:00:00.000Z'));

      const ipA = '198.51.100.12';
      const ipB = '198.51.100.13';

      for (let i = 0; i < LIMIT; i += 1) {
        await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`, {
          headers: { 'cf-connecting-ip': ipA },
        });
      }
      expect(
        (
          await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`, {
            headers: { 'cf-connecting-ip': ipA },
          })
        ).status,
      ).toBe(429);

      // ipB bucket is unaffected while ipA is in cooldown
      expect(
        (
          await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`, {
            headers: { 'cf-connecting-ip': ipB },
          })
        ).status,
      ).toBe(400);

      // Half-window: still rate-limited for ipA
      vi.advanceTimersByTime(WINDOW_MS / 2);
      expect(
        (
          await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`, {
            headers: { 'cf-connecting-ip': ipA },
          })
        ).status,
      ).toBe(429);

      // Full window elapsed: ipA recovers immediately
      vi.advanceTimersByTime(WINDOW_MS / 2);
      const recovered = await SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`,
        { headers: { 'cf-connecting-ip': ipA } },
      );
      expect(recovered.status).toBe(400);
      expect(getEdgeRateLimitState(ipA).count).toBe(1);
    });
  });

  describe('burst pattern and bucket isolation', () => {
    it('rapid burst of N+1 requests: exactly N pass rate check, 1 refused', async () => {
      const ip = '198.51.100.14';
      const otherIp = '198.51.100.15';

      const statuses: number[] = [];
      for (let i = 0; i < LIMIT + 1; i += 1) {
        const res = await SELF.fetch(
          `https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`,
          { headers: { 'cf-connecting-ip': ip } },
        );
        statuses.push(res.status);
      }

      expect(statuses.slice(0, LIMIT).every((s) => s !== 429)).toBe(true);
      expect(statuses[LIMIT]).toBe(429);

      const otherRes = await SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`,
        { headers: { 'cf-connecting-ip': otherIp } },
      );
      expect(otherRes.status).not.toBe(429);
    });

    it('per-IP model confirmed: capabilities share IP bucket while distinct IPs are isolated', async () => {
      const regA = await registerCapabilityFor('dev_rl_a', {
        credential: makeToken32(170),
        nonce: makeToken32(171),
        capability: makeCapability(70),
      });
      const regB = await registerCapabilityFor('dev_rl_b', {
        credential: makeToken32(172),
        nonce: makeToken32(173),
        capability: makeCapability(71),
      });

      const sharedIp = '198.51.100.16';
      const distinctIp = '198.51.100.17';

      for (let i = 0; i < LIMIT; i += 1) {
        await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`, {
          headers: { 'cf-connecting-ip': sharedIp },
        });
      }

      // Same IP, valid capability A -> blocked (shares IP bucket)
      const blockedSameIp = await SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${regA.capability}&cmd=status&seq=1`,
        { headers: { 'cf-connecting-ip': sharedIp } },
      );
      expect(blockedSameIp.status).toBe(429);

      // Distinct IP, valid capability B -> succeeds
      const navB = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${regB.capability}&cmd=status&seq=1`,
        { headers: { 'cf-connecting-ip': distinctIp } },
      );
      const cmdB = JSON.parse(splitMacWire(await regB.dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await regB.dev.sendNavReply(cmdB.correlation_id, { http_status: 200, body: 'IP_ISOLATED_OK\n' });
      expect((await navB).status).toBe(200);

      // Unauthenticated/malformed requests are also rate-limited per IP
      const unauthBlocked = await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=bad`, {
        headers: { 'cf-connecting-ip': sharedIp },
      });
      expect(unauthBlocked.status).toBe(429);

      regA.dev.ws.close(1000, 'done');
      regB.dev.ws.close(1000, 'done');
    });
  });

  describe('instrumentation and observability', () => {
    it('rate-limit state is directly observable via getEdgeRateLimitState', async () => {
      const ip = '198.51.100.18';
      expect(getEdgeRateLimitState(ip)).toEqual({
        count: 0,
        remaining: LIMIT,
        windowStartMs: null,
      });

      await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`, {
        headers: { 'cf-connecting-ip': ip },
      });
      const snap = getEdgeRateLimitState(ip);
      expect(snap.count).toBe(1);
      expect(snap.remaining).toBe(LIMIT - 1);
      expect(snap.windowStartMs).not.toBeNull();
    });
  });
});
