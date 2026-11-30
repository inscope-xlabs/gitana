/**
 * The per-message MAC between the phone and the device's Durable Object.
 *
 * This implements the O6 draft in `docs/x31/proposals-o5-o6.md`. That draft is
 * **not yet approved** by the owner, so the implementation follows it exactly
 * and is flagged as such wherever it is used.
 *
 * It authenticates each frame on top of TLS. It does not protect against the
 * relay itself, a relay administrator or deployed Worker code, and it is not
 * end-to-end protection.
 *
 * Byte layout, which the Kotlin implementation in `bridge/relay` mirrors:
 *
 * | Item | Layout |
 * |---|---|
 * | Input key material | The decoded device credential (32 bytes) |
 * | Salt | `device_nonce` (32 bytes) then `relay_nonce` (32 bytes) |
 * | Info | `"gitana-relay-mac/v1"` then `0x00` then `device_id` then `0x00` then `session_id`, UTF-8 |
 * | Output | 64 bytes: the first 32 sign phone to relay, the last 32 sign relay to phone |
 * | Algorithm | HMAC-SHA-256 over the exact bytes of the envelope as sent |
 * | Wire form | `base64url(tag)` then `.` then the envelope JSON |
 */

const TEXT_ENCODER = new TextEncoder();

/** The label mixed into the HKDF info string (O6 draft). */
export const MAC_INFO_LABEL = 'gitana-relay-mac/v1';

/** The two directions of the MAC. */
export interface RelayMacKeys {
  /** Signs frames the phone sends to the relay. */
  phoneToRelay: Uint8Array;
  /** Signs frames the relay sends to the phone. */
  relayToPhone: Uint8Array;
}

/** A MAC wire form split into its two parts. */
export interface MacWire {
  /** Base64url tag, 43 characters. */
  tag: string;
  /** The envelope JSON, exactly as sent. */
  envelopeJson: string;
}

/** Copies [bytes] into a fresh `ArrayBuffer`, avoiding buffer aliasing. */
function toArrayBuffer(bytes: Uint8Array): ArrayBuffer {
  const copy = new Uint8Array(bytes.byteLength);
  copy.set(bytes);
  return copy.buffer;
}

/** Concatenates [parts] into one buffer. */
function concat(parts: Uint8Array[]): Uint8Array {
  let total = 0;
  for (const part of parts) total += part.byteLength;
  const out = new Uint8Array(total);
  let offset = 0;
  for (const part of parts) {
    out.set(part, offset);
    offset += part.byteLength;
  }
  return out;
}

/** Encodes [bytes] as base64url without padding. */
export function base64UrlEncode(bytes: Uint8Array): string {
  let binary = '';
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

/**
 * Decodes a base64url value.
 *
 * Returns null when the value is not valid base64url, so a malformed tag is
 * rejected rather than silently decoded.
 */
export function base64UrlDecode(value: string): Uint8Array | null {
  if (!/^[A-Za-z0-9_-]*$/.test(value)) return null;
  const padded = value.replace(/-/g, '+').replace(/_/g, '/');
  const padding = (4 - (padded.length % 4)) % 4;
  try {
    const binary = atob(padded + '='.repeat(padding));
    const out = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i += 1) out[i] = binary.charCodeAt(i);
    return out;
  } catch {
    return null;
  }
}

/** Computes the SHA-256 of [bytes]. */
export async function sha256(bytes: Uint8Array): Promise<Uint8Array> {
  const digest = await crypto.subtle.digest('SHA-256', toArrayBuffer(bytes));
  return new Uint8Array(digest);
}

/** Computes HMAC-SHA-256 of [data] under [keyBytes]. */
export async function hmacSha256(keyBytes: Uint8Array, data: Uint8Array): Promise<Uint8Array> {
  const key = await crypto.subtle.importKey(
    'raw',
    toArrayBuffer(keyBytes),
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign'],
  );
  const signature = await crypto.subtle.sign('HMAC', key, toArrayBuffer(data));
  return new Uint8Array(signature);
}

/**
 * HKDF-SHA-256 (RFC 5869).
 *
 * The Workers runtime has no HKDF, so extract and expand are implemented over
 * HMAC-SHA-256 here and in the Kotlin implementation in `bridge/relay`.
 */
export async function hkdfSha256(
  inputKeyMaterial: Uint8Array,
  salt: Uint8Array,
  info: Uint8Array,
  length: number,
): Promise<Uint8Array> {
  if (length < 0 || length > 255 * 32) throw new RangeError('Invalid HKDF output length');
  const pseudoRandomKey = await hmacSha256(salt, inputKeyMaterial);
  const output = new Uint8Array(length);
  let previous: Uint8Array = new Uint8Array(0);
  let offset = 0;
  let counter = 1;
  while (offset < length) {
    const block = new Uint8Array(previous.byteLength + info.byteLength + 1);
    block.set(previous, 0);
    block.set(info, previous.byteLength);
    block[block.byteLength - 1] = counter;
    previous = await hmacSha256(pseudoRandomKey, block);
    const take = Math.min(previous.byteLength, length - offset);
    output.set(previous.subarray(0, take), offset);
    offset += take;
    counter += 1;
  }
  return output;
}

/**
 * Derives the two direction keys for one connection.
 *
 * @param credential The decoded device credential (32 bytes).
 * @param deviceNonce The device nonce sent on the upgrade request (32 bytes).
 * @param relayNonce The relay nonce returned in `session_hello` (32 bytes).
 * @param deviceId The opaque device identifier.
 * @param sessionId The per-connection session identifier.
 */
export async function deriveRelayMacKeys(
  credential: Uint8Array,
  deviceNonce: Uint8Array,
  relayNonce: Uint8Array,
  deviceId: string,
  sessionId: string,
): Promise<RelayMacKeys> {
  const salt = concat([deviceNonce, relayNonce]);
  const info = concat([
    TEXT_ENCODER.encode(MAC_INFO_LABEL),
    new Uint8Array([0]),
    TEXT_ENCODER.encode(deviceId),
    new Uint8Array([0]),
    TEXT_ENCODER.encode(sessionId),
  ]);
  const output = await hkdfSha256(credential, salt, info, 64);
  return {
    phoneToRelay: output.slice(0, 32),
    relayToPhone: output.slice(32, 64),
  };
}

/** Computes the MAC tag over the exact bytes of the envelope as sent. */
export async function computeMac(key: Uint8Array, envelopeBytes: Uint8Array): Promise<Uint8Array> {
  return hmacSha256(key, envelopeBytes);
}

/** Compares two tags in constant time. */
export function constantTimeEquals(a: Uint8Array, b: Uint8Array): boolean {
  if (a.byteLength !== b.byteLength) return false;
  let difference = 0;
  for (let i = 0; i < a.byteLength; i += 1) difference |= (a[i] ?? 0) ^ (b[i] ?? 0);
  return difference === 0;
}

/** Builds the wire form: `base64url(tag)` then `.` then the envelope JSON. */
export function buildMacWire(tag: Uint8Array, envelopeJson: string): string {
  return `${base64UrlEncode(tag)}.${envelopeJson}`;
}

/**
 * Splits the wire form.
 *
 * Returns null when the text is not a MAC wire form, so a malformed frame is
 * rejected rather than processed.
 */
export function splitMacWire(text: string): MacWire | null {
  const separator = text.indexOf('.');
  if (separator <= 0 || separator === text.length - 1) return null;
  const tag = text.slice(0, separator);
  if (!/^[A-Za-z0-9_-]{43}$/.test(tag)) return null;
  return { tag, envelopeJson: text.slice(separator + 1) };
}

/**
 * Verifies a frame received from the peer.
 *
 * Returns true only when the tag is well formed and matches under [key].
 */
export async function verifyMacWire(
  text: string,
  key: Uint8Array,
): Promise<boolean> {
  const wire = splitMacWire(text);
  if (wire === null) return false;
  const tag = base64UrlDecode(wire.tag);
  if (tag === null || tag.byteLength !== 32) return false;
  const expected = await computeMac(key, TEXT_ENCODER.encode(wire.envelopeJson));
  return constantTimeEquals(tag, expected);
}
