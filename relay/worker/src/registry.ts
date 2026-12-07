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

const MAX_CAPABILITY_RECORD_BYTES = 2048;
const DEVICE_ID_PATTERN = /^dev_[A-Za-z0-9_-]{1,128}$/;

/** What the relay knows about one routable capability. */
export interface CapabilityRecord {
  /** The device the capability belongs to. */
  deviceId: string;
  /** Epoch milliseconds after which the capability is no longer routable. */
  expiresAt: number;
  /** Optional immediate revocation marker if persisted in KV. */
  revoked?: boolean;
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
 * Revokes a capability hash immediately from the capability registry.
 *
 * Propagates any KV delete error so callers never treat a failed delete as
 * silent success.
 */
export async function revokeCapability(env: Env, hash: string): Promise<void> {
  await env.CAPABILITY_REGISTRY.delete(`cap:${hash}`);
}

/**
 * Shortens a replaced capability's routing life to the retry grace window (E8, IR-008).
 *
 * The record is kept, so the relay still forwards a byte-identical retry to the phone, but its
 * expiry becomes the earlier of its own expiry and `now + graceMillis`. The expiry is checked on
 * read, so the refusal after the window is exact; the namespace TTL only removes the record
 * eventually. A missing, malformed or already-expired record is simply removed.
 */
export async function gracePreviousCapability(
  env: Env,
  hash: string,
  nowMs: number,
  graceMillis: number,
): Promise<void> {
  const raw = await env.CAPABILITY_REGISTRY.get(`cap:${hash}`);
  if (raw === null || raw.length === 0) return;

  let record: Partial<CapabilityRecord> | null = null;
  try {
    const parsed: unknown = JSON.parse(raw);
    if (typeof parsed === 'object' && parsed !== null && !Array.isArray(parsed)) {
      record = parsed as Partial<CapabilityRecord>;
    }
  } catch {
    record = null;
  }
  if (
    record === null ||
    record.revoked === true ||
    typeof record.deviceId !== 'string' ||
    !DEVICE_ID_PATTERN.test(record.deviceId) ||
    typeof record.expiresAt !== 'number' ||
    !Number.isFinite(record.expiresAt)
  ) {
    await env.CAPABILITY_REGISTRY.delete(`cap:${hash}`);
    return;
  }

  const graceExpiresAt = Math.min(record.expiresAt, nowMs + graceMillis);
  if (graceExpiresAt <= nowMs) {
    await env.CAPABILITY_REGISTRY.delete(`cap:${hash}`);
    return;
  }
  const ttlSeconds = Math.max(
    LIMITS.MIN_KV_TTL_SECONDS,
    Math.ceil((graceExpiresAt - nowMs) / 1000),
  );
  const graced: CapabilityRecord = { deviceId: record.deviceId, expiresAt: graceExpiresAt };
  await env.CAPABILITY_REGISTRY.put(`cap:${hash}`, JSON.stringify(graced), {
    expirationTtl: ttlSeconds,
  });
}

/**
 * Looks up a capability hash.
 *
 * Returns null when the capability is unknown, malformed, oversized, revoked,
 * or expired. An unknown capability is refused without contacting a device (E2).
 *
 * Note: extra unexpected fields are tolerated on the parsed JSON object while
 * `deviceId` (matching `DEVICE_ID_PATTERN`) and finite `expiresAt` (`>` now)
 * are strictly enforced.
 */
export async function lookupCapability(
  env: Env,
  hash: string,
): Promise<CapabilityRecord | null> {
  const raw = await env.CAPABILITY_REGISTRY.get(`cap:${hash}`);
  if (raw === null || raw.length === 0) return null;
  if (TEXT_ENCODER.encode(raw).byteLength > MAX_CAPABILITY_RECORD_BYTES) return null;

  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    return null;
  }
  if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) return null;
  const record = parsed as Partial<CapabilityRecord>;
  if (typeof record.deviceId !== 'string' || !DEVICE_ID_PATTERN.test(record.deviceId)) {
    return null;
  }
  if (typeof record.expiresAt !== 'number' || !Number.isFinite(record.expiresAt)) {
    return null;
  }
  if (record.revoked === true) return null;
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

/** Metadata stored for a registered device verifier (no secrets). */
export interface DeviceRegistryRecord {
  deviceId: string;
  expiresAt?: number;
  revoked?: boolean;
}

/** Options when registering a device verifier. */
export interface RegisterDeviceOptions {
  expiresAt?: number;
  revoked?: boolean;
}

/**
 * Resolves a device credential to a device identifier.
 *
 * Returns null when the credential is unknown, expired, or revoked. An unknown
 * credential and a wrong/revoked credential are indistinguishable to the
 * caller (relay specification 9.3).
 */
export async function lookupDevice(
  env: Env,
  verifier: string,
  nowMs: number = Date.now(),
): Promise<string | null> {
  const raw = await env.DEVICE_REGISTRY.get(`dev:${verifier}`);
  if (raw === null || raw.length === 0) return null;
  if (!raw.startsWith('{')) {
    return raw;
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    return null;
  }
  if (typeof parsed !== 'object' || parsed === null) return null;
  const record = parsed as Partial<DeviceRegistryRecord>;
  if (typeof record.deviceId !== 'string' || record.deviceId.length === 0) return null;
  if (record.revoked === true) return null;
  if (typeof record.expiresAt === 'number' && record.expiresAt <= nowMs) return null;
  return record.deviceId;
}

/** Registers a device credential verifier. Used by provisioning and by tests. */
export async function registerDevice(
  env: Env,
  verifier: string,
  deviceId: string,
  options?: RegisterDeviceOptions,
): Promise<void> {
  if (options === undefined) {
    await env.DEVICE_REGISTRY.put(`dev:${verifier}`, deviceId);
    return;
  }
  const record: DeviceRegistryRecord = {
    deviceId,
    ...(options.expiresAt !== undefined ? { expiresAt: options.expiresAt } : {}),
    ...(options.revoked !== undefined ? { revoked: options.revoked } : {}),
  };
  await env.DEVICE_REGISTRY.put(`dev:${verifier}`, JSON.stringify(record));
}

/** Revokes a registered device credential verifier immediately. */
export async function revokeDevice(env: Env, verifier: string): Promise<void> {
  await env.DEVICE_REGISTRY.delete(`dev:${verifier}`);
}

/** Rotates a device credential verifier from [oldVerifier] to [newVerifier]. */
export async function rotateDeviceCredential(
  env: Env,
  oldVerifier: string,
  newVerifier: string,
  deviceId: string,
  options?: RegisterDeviceOptions,
): Promise<void> {
  await registerDevice(env, newVerifier, deviceId, options);
  await env.DEVICE_REGISTRY.delete(`dev:${oldVerifier}`);
}
