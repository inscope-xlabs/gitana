/**
 * The relay envelope: building, parsing and the rules that apply to it.
 *
 * The shape is fixed by `bridge/contracts/src/main/resources/schemas/relay-envelope.v1.json`.
 */

import { LIMITS } from './limits';
import type {
  NavCommandPayload,
  NavReplyPayload,
  RelayEnvelope,
  RelayEnvelopeType,
  DeviceControlFrame,
} from './types';

/** The relay envelope version this service speaks. */
export const RELAY_VERSION = '1.0';

/** The current ISO-8601 timestamp. */
export function nowIso(): string {
  return new Date().toISOString();
}

/**
 * Parses an envelope.
 *
 * Returns null when the text is not an envelope, so a malformed frame is
 * never handed on (relay specification 9.3).
 */
export function parseRelayEnvelope(text: string): RelayEnvelope | null {
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    return null;
  }
  if (typeof parsed !== 'object' || parsed === null) return null;
  const candidate = parsed as Partial<RelayEnvelope>;
  if (typeof candidate.relay_version !== 'string') return null;
  if (typeof candidate.type !== 'string') return null;
  if (typeof candidate.device_id !== 'string') return null;
  if (typeof candidate.session_id !== 'string') return null;
  if (typeof candidate.seq !== 'number' || !Number.isSafeInteger(candidate.seq)) return null;
  if (typeof candidate.issued_at !== 'string') return null;
  if (typeof candidate.expires_at !== 'string') return null;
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
  if (typeof parsed !== 'object' || parsed === null) return null;
  const candidate = parsed as Partial<DeviceControlFrame>;
  if (candidate.kind !== 'capability_register') return null;
  if (typeof candidate.hash !== 'string' || candidate.hash.length === 0) return null;
  if (typeof candidate.expires_at !== 'number' || !Number.isFinite(candidate.expires_at)) {
    return null;
  }
  return { kind: 'capability_register', hash: candidate.hash, expires_at: candidate.expires_at };
}

/** True when the envelope's expiry has passed. */
export function isExpired(envelope: RelayEnvelope, nowMillis: number = Date.now()): boolean {
  const expiresAt = Date.parse(envelope.expires_at);
  if (Number.isNaN(expiresAt)) return true;
  return expiresAt <= nowMillis;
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
  if (typeof payload !== 'object' || payload === null) return null;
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
  if (typeof payload !== 'object' || payload === null) return null;
  const candidate = payload as Partial<NavReplyPayload>;
  if (typeof candidate.http_status !== 'number') return null;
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
