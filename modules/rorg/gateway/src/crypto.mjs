/**
 * Web Crypto (`crypto.subtle`) implementation for RORG Gateway Core.
 *
 * Works identically on Cloudflare Workers and Node 22+ with zero dependencies.
 * Implements:
 *  - P1.2 §2.1 Control-plane HMAC-SHA256 request signatures
 *  - P1.2 §2.2 Registration response HMAC-SHA256 signature
 *  - P1.3 §3.1 Envelope encryption (per-credential DEK wrapped with Worker KEK + AAD)
 *  - Constant-time equality comparisons
 */

const enc = new TextEncoder();
const dec = new TextDecoder();

export function bytesToHex(bytes) {
  let out = '';
  for (let i = 0; i < bytes.length; i++) {
    out += bytes[i].toString(16).padStart(2, '0');
  }
  return out;
}

export function bytesToBase64Url(bytes) {
  let binary = '';
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function base64UrlToBytes(b64url) {
  if (typeof b64url !== 'string' || b64url.length === 0) return null;
  const normalized = b64url.replace(/-/g, '+').replace(/_/g, '/');
  const pad = normalized.length % 4 === 0 ? '' : '='.repeat(4 - (normalized.length % 4));
  try {
    const binary = atob(normalized + pad);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) {
      bytes[i] = binary.charCodeAt(i);
    }
    return bytes;
  } catch {
    return null;
  }
}

export function randomBytes(length) {
  const bytes = new Uint8Array(length);
  crypto.getRandomValues(bytes);
  return bytes;
}

export function randomBase64Url(byteLength = 32) {
  return bytesToBase64Url(randomBytes(byteLength));
}

export async function sha256Hex(input) {
  const bytes = typeof input === 'string' ? enc.encode(input) : input;
  const digest = await crypto.subtle.digest('SHA-256', bytes);
  return bytesToHex(new Uint8Array(digest));
}

export async function hmacSha256Hex(keyBytes, message) {
  const key = await crypto.subtle.importKey(
    'raw',
    keyBytes,
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign'],
  );
  const sig = await crypto.subtle.sign('HMAC', key, enc.encode(message));
  return bytesToHex(new Uint8Array(sig));
}

/**
 * Constant-time string comparison (UTF-8 byte XOR without early return).
 */
export function constantTimeEqual(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string') return false;
  const ab = enc.encode(a);
  const bb = enc.encode(b);
  const maxLen = Math.max(ab.length, bb.length);
  let diff = ab.length ^ bb.length;
  for (let i = 0; i < maxLen; i++) {
    diff |= (ab[i] ?? 0) ^ (bb[i] ?? 0);
  }
  return diff === 0;
}

async function importAesKey(rawBytes) {
  return crypto.subtle.importKey('raw', rawBytes, { name: 'AES-GCM' }, false, ['encrypt', 'decrypt']);
}

/**
 * Envelope-encrypt a PAT with a fresh 256-bit DEK wrapped by `kekBytes` (P1.3 §3.1).
 */
export async function encryptPatEnvelope({
  kekBytes,
  kekVersion,
  gatewayId,
  credentialId,
  canonicalRepoId,
  patPlaintext,
}) {
  const dekBytes = randomBytes(32);
  const patBytes = enc.encode(patPlaintext);
  const patIv = randomBytes(12);
  const dekIv = randomBytes(12);

  try {
    const dekKey = await importAesKey(dekBytes);
    const patAad = enc.encode(`${gatewayId}|${credentialId}|${canonicalRepoId}|pat|v1`);
    const patCiphertext = new Uint8Array(
      await crypto.subtle.encrypt({ name: 'AES-GCM', iv: patIv, additionalData: patAad }, dekKey, patBytes),
    );

    const kekKey = await importAesKey(kekBytes);
    const dekAad = enc.encode(`${gatewayId}|${credentialId}|${canonicalRepoId}|dek|${kekVersion}`);
    const wrappedDek = new Uint8Array(
      await crypto.subtle.encrypt({ name: 'AES-GCM', iv: dekIv, additionalData: dekAad }, kekKey, dekBytes),
    );

    return {
      kekVersion,
      wrappedDek: bytesToBase64Url(wrappedDek),
      dekIv: bytesToBase64Url(dekIv),
      patCiphertext: bytesToBase64Url(patCiphertext),
      patIv: bytesToBase64Url(patIv),
    };
  } finally {
    dekBytes.fill(0);
    patBytes.fill(0);
  }
}

/**
 * Decrypt an envelope-encrypted PAT (fails closed on any AAD mismatch or tampering).
 */
export async function decryptPatEnvelope({
  kekBytes,
  kekVersion,
  gatewayId,
  credentialId,
  canonicalRepoId,
  wrappedDek,
  dekIv,
  patCiphertext,
  patIv,
}) {
  const wrappedDekBytes = base64UrlToBytes(wrappedDek);
  const dekIvBytes = base64UrlToBytes(dekIv);
  const patCipherBytes = base64UrlToBytes(patCiphertext);
  const patIvBytes = base64UrlToBytes(patIv);
  if (!wrappedDekBytes || !dekIvBytes || !patCipherBytes || !patIvBytes) {
    throw new Error('Malformed encrypted credential envelope.');
  }

  const kekKey = await importAesKey(kekBytes);
  const dekAad = enc.encode(`${gatewayId}|${credentialId}|${canonicalRepoId}|dek|${kekVersion}`);
  const dekBytes = new Uint8Array(
    await crypto.subtle.decrypt(
      { name: 'AES-GCM', iv: dekIvBytes, additionalData: dekAad },
      kekKey,
      wrappedDekBytes,
    ),
  );
  try {
    const dekKey = await importAesKey(dekBytes);
    const patAad = enc.encode(`${gatewayId}|${credentialId}|${canonicalRepoId}|pat|v1`);
    const plainBytes = new Uint8Array(
      await crypto.subtle.decrypt(
        { name: 'AES-GCM', iv: patIvBytes, additionalData: patAad },
        dekKey,
        patCipherBytes,
      ),
    );
    try {
      return dec.decode(plainBytes);
    } finally {
      plainBytes.fill(0);
    }
  } finally {
    dekBytes.fill(0);
  }
}

/** Wrap the gateway control HMAC key under `RORG_KEK_V1` (P1.4 §4.1). */
export async function wrapControlKey({ kekBytes, gatewayId, controlKeyId, controlKeyBytes }) {
  const iv = randomBytes(12);
  const kekKey = await importAesKey(kekBytes);
  const aad = enc.encode(`${gatewayId}|control_key|${controlKeyId}|v1`);
  const ciphertext = new Uint8Array(
    await crypto.subtle.encrypt({ name: 'AES-GCM', iv, additionalData: aad }, kekKey, controlKeyBytes),
  );
  return {
    wrappedControlKey: bytesToBase64Url(ciphertext),
    controlKeyIv: bytesToBase64Url(iv),
  };
}

/** Unwrap the gateway control HMAC key using `RORG_KEK_V1`. */
export async function unwrapControlKey({ kekBytes, gatewayId, controlKeyId, wrappedControlKey, controlKeyIv }) {
  const cipherBytes = base64UrlToBytes(wrappedControlKey);
  const iv = base64UrlToBytes(controlKeyIv);
  if (!cipherBytes || !iv) throw new Error('Malformed wrapped control key.');
  const kekKey = await importAesKey(kekBytes);
  const aad = enc.encode(`${gatewayId}|control_key|${controlKeyId}|v1`);
  return new Uint8Array(
    await crypto.subtle.decrypt({ name: 'AES-GCM', iv, additionalData: aad }, kekKey, cipherBytes),
  );
}

/** Canonical request signature string per P1.2 §2.1. */
export async function buildControlSignatureString({ method, pathWithSortedQuery, timestamp, nonce, rawBody }) {
  const bodyHash = await sha256Hex(rawBody);
  return `${method.toUpperCase()}\n${pathWithSortedQuery}\n${timestamp}\n${nonce}\n${bodyHash}`;
}

/** Registration response signature string per P1.2 §2.2. */
export async function signRegistrationResponse({
  controlKeyBytes,
  timestamp,
  registrationNonce,
  rawResponseBody,
}) {
  const bodyHash = await sha256Hex(rawResponseBody);
  const canonical = [
    'RORG-RESPONSE-V1',
    '201',
    '/v1/admin/register',
    String(timestamp),
    registrationNonce,
    bodyHash,
  ].join('\n');
  const hex = await hmacSha256Hex(controlKeyBytes, canonical);
  return `v1=${hex}`;
}

export function createUuid() {
  return crypto.randomUUID();
}
