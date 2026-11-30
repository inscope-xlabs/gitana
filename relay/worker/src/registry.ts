/**
 * The relay's routing registries.
 *
 * Both registries hold metadata only. The relay never stores a credential, a
 * capability value, a query string, a repository path or any content
 * (relay specification 10).
 */

import { LIMITS } from './limits';
import { base64UrlEncode, sha256 } from './mac';
import type { Env } from './types';

const TEXT_ENCODER = new TextEncoder();

/** What the relay knows about one routable capability. */
export interface CapabilityRecord {
  /** The device the capability belongs to. */
  deviceId: string;
  /** Epoch milliseconds after which the capability is no longer routable. */
  expiresAt: number;
}

/**
 * Computes the routing hash of a capability value.
 *
 * The relay routes by this hash and stores only the hash, so a leaked
 * registry cannot be replayed as a capability. The hash is a routing hint:
 * the phone's own record remains authoritative.
 */
export async function capabilityHash(capability: string): Promise<string> {
  return base64UrlEncode(await sha256(TEXT_ENCODER.encode(capability)));
}

/**
 * Records a capability hash for a device.
 *
 * The record is removed by the namespace once it expires; the expiry is also
 * checked on read, because the namespace's own expiry is only eventual.
 */
export async function registerCapability(
  env: Env,
  hash: string,
  deviceId: string,
  expiresAt: number,
): Promise<void> {
  const ttlSeconds = Math.max(
    LIMITS.MIN_KV_TTL_SECONDS,
    Math.ceil((expiresAt - Date.now()) / 1000),
  );
  const record: CapabilityRecord = { deviceId, expiresAt };
  await env.CAPABILITY_REGISTRY.put(`cap:${hash}`, JSON.stringify(record), {
    expirationTtl: ttlSeconds,
  });
}

/**
 * Looks up a capability hash.
 *
 * Returns null when the capability is unknown or expired. An unknown
 * capability is refused without contacting a device (E2).
 */
export async function lookupCapability(
  env: Env,
  hash: string,
): Promise<CapabilityRecord | null> {
  const raw = await env.CAPABILITY_REGISTRY.get(`cap:${hash}`);
  if (raw === null) return null;
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    return null;
  }
  if (typeof parsed !== 'object' || parsed === null) return null;
  const record = parsed as Partial<CapabilityRecord>;
  if (typeof record.deviceId !== 'string' || typeof record.expiresAt !== 'number') return null;
  if (record.expiresAt <= Date.now()) return null;
  return { deviceId: record.deviceId, expiresAt: record.expiresAt };
}

/**
 * Computes the verifier of a device credential.
 *
 * The credential is 32 random bytes, so a plain SHA-256 is not exposed to a
 * dictionary attack and needs no salt. Only the verifier is stored
 * (relay specification 11.3).
 */
export async function credentialVerifier(credential: string): Promise<string> {
  return base64UrlEncode(await sha256(TEXT_ENCODER.encode(credential)));
}

/**
 * Resolves a device credential to a device identifier.
 *
 * Returns null when the credential is unknown. An unknown credential and a
 * wrong credential are indistinguishable to the caller (relay
 * specification 9.3).
 */
export async function lookupDevice(env: Env, verifier: string): Promise<string | null> {
  const deviceId = await env.DEVICE_REGISTRY.get(`dev:${verifier}`);
  if (deviceId === null || deviceId.length === 0) return null;
  return deviceId;
}

/** Registers a device credential verifier. Used by provisioning and by tests. */
export async function registerDevice(
  env: Env,
  verifier: string,
  deviceId: string,
): Promise<void> {
  await env.DEVICE_REGISTRY.put(`dev:${verifier}`, deviceId);
}
