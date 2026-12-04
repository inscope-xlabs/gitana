/**
 * Coarse per-client-address edge rate limiter for the navigation route.
 *
 * Uses `LIMITS.EDGE_RATE_LIMIT_PER_MINUTE` over `LIMITS.RATE_LIMIT_WINDOW_MS`
 * and `Date.now()` so tests using fake timers can verify threshold and cooldown
 * deterministically.
 */

import { LIMITS } from './limits';

interface RateWindow {
  windowStartMs: number;
  count: number;
}

const clientWindows = new Map<string, RateWindow>();

export type RateLimitDecision =
  | { allowed: true }
  | { allowed: false; retryAfterSeconds: number };

/** Checks and updates the rate-limit bucket for [clientKey]. */
export function checkEdgeRateLimit(
  clientKey: string,
  nowMs: number = Date.now(),
  limit: number = LIMITS.EDGE_RATE_LIMIT_PER_MINUTE,
  windowMs: number = LIMITS.RATE_LIMIT_WINDOW_MS,
): RateLimitDecision {
  const existing = clientWindows.get(clientKey);
  if (existing === undefined || nowMs - existing.windowStartMs >= windowMs) {
    clientWindows.set(clientKey, { windowStartMs: nowMs, count: 1 });
    return { allowed: true };
  }
  if (existing.count >= limit) {
    const remainingMs = Math.max(1, windowMs - (nowMs - existing.windowStartMs));
    return {
      allowed: false,
      retryAfterSeconds: Math.max(1, Math.ceil(remainingMs / 1000)),
    };
  }
  existing.count += 1;
  return { allowed: true };
}

/** Clears all rate-limit buckets. Intended for test isolation. */
export function resetEdgeRateLimit(): void {
  clientWindows.clear();
}
