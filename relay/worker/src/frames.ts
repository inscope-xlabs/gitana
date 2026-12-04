/**
 * The relay envelope: building, parsing and the rules that apply to it.
 *
 * The shape is fixed by `bridge/contracts/src/main/resources/schemas/relay-envelope.v1.json`.
 */

import { LIMITS } from './limits';
import type {
  DeviceControlFrame,
  NavCommandPayload,
  NavReplyPayload,
  RelayEnvelope,
  RelayEnvelopeType,
} from './types';

/** The relay envelope version this service speaks. */
export const RELAY_VERSION = '1.0';

const VALID_ENVELOPE_TYPES: ReadonlySet<string> = new Set<RelayEnvelopeType>([
  'request',
  'response',
  'ack',
  'status',
  'cancel',
  'ping',
  'pong',
  'error',
  'session_hello',
  'nav_command',
  'nav_reply',
]);

const ALLOWED_ENVELOPE_FIELDS: ReadonlySet<string> = new Set([
  'relay_version',
  'type',
  'device_id',
  'session_id',
  'seq',
  'correlation_id',
  'issued_at',
  'expires_at',
  'principal_assertion',
  'payload',
]);

const ALLOWED_NAV_REPLY_FIELDS: ReadonlySet<string> = new Set([
  'http_status',
  'body',
  'error_code',
]);

const ALLOWED_CONTROL_FIELDS: ReadonlySet<string> = new Set([
  'kind',
  'hash',
  'expires_at',
]);

const VERSION_PATTERN = /^[0-9]+\.[0-9]+$/;
const DEVICE_ID_PATTERN = /^dev_[A-Za-z0-9_-]{1,128}$/;
const CORRELATION_ID_PATTERN = /^[A-Za-z0-9._:-]{1,128}$/;

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/** The current ISO-8601 timestamp. */
export function nowIso(): string {
  return new Date().toISOString();
}

/**
 * Parses an envelope strictly against `relay-envelope.v1.json`.
 *
 * Returns null when the text is not a valid envelope, so a malformed frame is
 * never handed on (relay specification 9.3).
 */
export function parseRelayEnvelope(text: string): RelayEnvelope | null {
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    return null;
  }
  if (!isPlainObject(parsed)) return null;

  for (const key of Object.keys(parsed)) {
    if (!ALLOWED_ENVELOPE_FIELDS.has(key)) return null;
  }

  const candidate = parsed as Partial<RelayEnvelope>;
  if (typeof candidate.relay_version !== 'string' || !VERSION_PATTERN.test(candidate.relay_version)) {
    return null;
  }
  if (typeof candidate.type !== 'string' || !VALID_ENVELOPE_TYPES.has(candidate.type)) {
    return null;
  }
  if (typeof candidate.device_id !== 'string' || !DEVICE_ID_PATTERN.test(candidate.device_id)) {
    return null;
  }
  if (
    typeof candidate.session_id !== 'string' ||
    candidate.session_id.length === 0 ||
    candidate.session_id.length > 128
  ) {
    return null;
  }
  if (
    typeof candidate.seq !== 'number' ||
    !Number.isSafeInteger(candidate.seq) ||
    candidate.seq < 0
  ) {
    return null;
  }
  if (typeof candidate.issued_at !== 'string' || Number.isNaN(Date.parse(candidate.issued_at))) {
    return null;
  }
  if (typeof candidate.expires_at !== 'string' || Number.isNaN(Date.parse(candidate.expires_at))) {
    return null;
  }
  if (candidate.correlation_id !== undefined) {
    if (
      typeof candidate.correlation_id !== 'string' ||
      !CORRELATION_ID_PATTERN.test(candidate.correlation_id)
    ) {
      return null;
    }
  }
  if ('payload' in parsed && !isPlainObject(parsed.payload)) {
    return null;
  }

  const type = candidate.type as RelayEnvelopeType;
  if (
    type === 'request' ||
    type === 'response' ||
    type === 'nav_command' ||
    type === 'nav_reply'
  ) {
    if (candidate.correlation_id === undefined || !isPlainObject(candidate.payload)) {
      return null;
    }
  }
  if (type === 'ack' || type === 'status' || type === 'cancel' || type === 'error') {
    if (candidate.correlation_id === undefined) return null;
  }
  if ((type === 'nav_command' || type === 'nav_reply') && 'principal_assertion' in parsed) {
    return null;
  }
  if (type === 'request' && !('principal_assertion' in parsed)) {
    return null;
  }

  return candidate as RelayEnvelope;
}

/**
 * Parses a device control frame.
 *
 * Returns null when the text is not a control frame.
 */
export function parseDeviceControlFrame(text: string): DeviceControlFrame | null {
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    return null;
  }
  if (!isPlainObject(parsed)) return null;
  for (const key of Object.keys(parsed)) {
    if (!ALLOWED_CONTROL_FIELDS.has(key)) return null;
  }
  const kind = parsed['kind'];
  if (kind === 'capability_register') {
    const hash = parsed['hash'];
    const expiresAt = parsed['expires_at'];
    if (typeof hash !== 'string' || hash.length === 0) return null;
    if (typeof expiresAt !== 'number' || !Number.isFinite(expiresAt)) {
      return null;
    }
    return { kind: 'capability_register', hash, expires_at: expiresAt };
  }
  if (kind === 'capability_revoke') {
    if ('expires_at' in parsed) return null;
    const hash = parsed['hash'];
    if (typeof hash !== 'string' || hash.length === 0) return null;
    return { kind: 'capability_revoke', hash };
  }
  if (kind === 'session_end') {
    if ('hash' in parsed || 'expires_at' in parsed) return null;
    return { kind: 'session_end' };
  }
  return null;
}

export type TimestampStatus = 'ok' | 'invalid' | 'expired';

/**
 * Validates `issued_at` and `expires_at` against the relay contract:
 *   - lifetime must be positive and at most `RELAY_EXPIRY_SECONDS`
 *   - `issued_at` must not exceed `now + CLOCK_SKEW_TOLERANCE_SECONDS`
 *   - neither `expires_at` nor `issued_at + maxLifetime` may be in the past
 */
export function validateFrameTimestamps(
  envelope: RelayEnvelope,
  nowMillis: number = Date.now(),
): TimestampStatus {
  const issuedAt = Date.parse(envelope.issued_at);
  const expiresAt = Date.parse(envelope.expires_at);
  if (!Number.isFinite(issuedAt) || !Number.isFinite(expiresAt)) return 'invalid';

  const maxLifetimeMs = LIMITS.RELAY_EXPIRY_SECONDS * 1000;
  const lifetimeMs = expiresAt - issuedAt;
  if (lifetimeMs <= 0 || lifetimeMs > maxLifetimeMs) return 'invalid';

  const maxSkewMs = LIMITS.CLOCK_SKEW_TOLERANCE_SECONDS * 1000;
  if (issuedAt > nowMillis + maxSkewMs) return 'invalid';

  if (expiresAt <= nowMillis || issuedAt + maxLifetimeMs < nowMillis) {
    return 'expired';
  }
  return 'ok';
}

/** True when the envelope's expiry has passed. */
export function isExpired(envelope: RelayEnvelope, nowMillis: number = Date.now()): boolean {
  return validateFrameTimestamps(envelope, nowMillis) !== 'ok';
}

/** The major version of a `major.minor` string. */
export function majorVersion(version: string): number {
  const parsed = Number.parseInt(version.split('.')[0] ?? '', 10);
  return Number.isSafeInteger(parsed) ? parsed : -1;
}

/** Builds the `session_hello` frame the relay sends first on a connection. */
export function buildSessionHello(
  deviceId: string,
  sessionId: string,
  seq: number,
  relayNonce: string,
): RelayEnvelope {
  const issuedAt = nowIso();
  return {
    relay_version: RELAY_VERSION,
    type: 'session_hello' as RelayEnvelopeType,
    device_id: deviceId,
    session_id: sessionId,
    seq,
    issued_at: issuedAt,
    expires_at: new Date(Date.now() + LIMITS.RELAY_EXPIRY_SECONDS * 1000).toISOString(),
    payload: { relay_nonce: relayNonce },
  };
}

/** Builds a `nav_command` frame for the phone. */
export function buildNavCommand(
  deviceId: string,
  sessionId: string,
  seq: number,
  payload: NavCommandPayload,
  correlationId: string,
): RelayEnvelope {
  const issuedAt = nowIso();
  return {
    relay_version: RELAY_VERSION,
    type: 'nav_command' as RelayEnvelopeType,
    device_id: deviceId,
    session_id: sessionId,
    seq,
    correlation_id: correlationId,
    issued_at: issuedAt,
    expires_at: new Date(Date.now() + LIMITS.RELAY_EXPIRY_SECONDS * 1000).toISOString(),
    payload,
  };
}

/** Reads a `nav_command` payload, or null when it is not one. */
export function parseNavCommandPayload(payload: unknown): NavCommandPayload | null {
  if (!isPlainObject(payload)) return null;
  const candidate = payload as Partial<NavCommandPayload>;
  if (typeof candidate.t !== 'string') return null;
  if (candidate.cmd !== undefined && typeof candidate.cmd !== 'string') return null;
  if (candidate.seq !== undefined && typeof candidate.seq !== 'number') return null;
  return {
    t: candidate.t,
    ...(candidate.cmd !== undefined ? { cmd: candidate.cmd } : {}),
    ...(candidate.seq !== undefined ? { seq: candidate.seq } : {}),
    params: Array.isArray(candidate.params) ? candidate.params : [],
  };
}

/** Reads a `nav_reply` payload, or null when it is not one. */
export function parseNavReplyPayload(payload: unknown): NavReplyPayload | null {
  if (!isPlainObject(payload)) return null;
  for (const key of Object.keys(payload)) {
    if (!ALLOWED_NAV_REPLY_FIELDS.has(key)) return null;
  }
  const candidate = payload as Partial<NavReplyPayload>;
  if (
    typeof candidate.http_status !== 'number' ||
    !Number.isSafeInteger(candidate.http_status) ||
    candidate.http_status < 100 ||
    candidate.http_status > 599
  ) {
    return null;
  }
  if (typeof candidate.body !== 'string') return null;
  if (candidate.error_code !== undefined && typeof candidate.error_code !== 'string') return null;
  return {
    http_status: candidate.http_status,
    body: candidate.body,
    ...(candidate.error_code !== undefined ? { error_code: candidate.error_code } : {}),
  };
}

/** True when the frame is larger than the relay allows. */
export function exceedsFrameLimit(byteLength: number): boolean {
  return byteLength > LIMITS.MAX_FRAME_BYTES;
}
