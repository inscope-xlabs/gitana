import { describe, expect, it } from 'vitest';

import {
  base64UrlDecode,
  base64UrlEncode,
  buildMacWire,
  computeMac,
  constantTimeEquals,
  deriveRelayMacKeys,
  hkdfSha256,
  splitMacWire,
  verifyMacWire,
} from '../src/mac';

/**
 * The vectors below were produced with Node's `crypto.hkdfSync` and
 * `crypto.createHmac`, so they check this implementation against an
 * independent one rather than against itself.
 */
const VECTOR = {
  credentialB64: 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
  deviceNonceB64: 'BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBA',
  relayNonceB64: 'CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCA',
  deviceId: 'dev_test',
  sessionId: 'sess_test',
  okmB64:
    'TZuxK3KrJPGGqXlONpSh59qLfdZDJqfOMra25xaNBYPLUgRHbkCuDEedgKWX_V-7M0w7QaCSATmnEeSeyRdpQw',
  phoneToRelayB64: 'TZuxK3KrJPGGqXlONpSh59qLfdZDJqfOMra25xaNBYM',
  relayToPhoneB64: 'y1IER25ArgxHnYCll_1fuzNMO0GgkgE5pxHknskXaUM',
  tagB64: 'h6nAgW6m6qPqftI9HTsu9Sgr7EQ9zh4Sf5cqGRuwodw',
  envelopeJson:
    '{"relay_version":"1.0","type":"nav_reply","device_id":"dev_test","session_id":"sess_test","seq":1,"correlation_id":"c1","issued_at":"2026-11-29T00:00:00.000Z","expires_at":"2026-11-29T00:05:00.000Z","payload":{"http_status":200,"body":"STATE ok"}}',
};

const encoder = new TextEncoder();

describe('base64url', () => {
  it('round trips without padding', () => {
    const bytes = new Uint8Array([0, 1, 2, 250, 251, 252]);
    const encoded = base64UrlEncode(bytes);
    expect(encoded).not.toContain('=');
    expect(base64UrlDecode(encoded)).toEqual(bytes);
  });

  it('rejects a value that is not base64url', () => {
    expect(base64UrlDecode('not base64!')).toBeNull();
  });
});

describe('hkdfSha256', () => {
  it('matches the RFC 5869 test vector 1', async () => {
    const ikm = new Uint8Array(22).fill(0x0b);
    const salt = new Uint8Array([
      0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0a, 0x0b, 0x0c,
    ]);
    const info = new Uint8Array([
      0xf0, 0xf1, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8, 0xf9,
    ]);
    const output = await hkdfSha256(ikm, salt, info, 42);
    const hex = [...output].map((byte) => byte.toString(16).padStart(2, '0')).join('');
    expect(hex).toBe(
      '3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865',
    );
  });
});

describe('deriveRelayMacKeys', () => {
  it('matches the independently computed vector', async () => {
    const keys = await deriveRelayMacKeys(
      base64UrlDecode(VECTOR.credentialB64)!,
      base64UrlDecode(VECTOR.deviceNonceB64)!,
      base64UrlDecode(VECTOR.relayNonceB64)!,
      VECTOR.deviceId,
      VECTOR.sessionId,
    );
    expect(base64UrlEncode(keys.phoneToRelay)).toBe(VECTOR.phoneToRelayB64);
    expect(base64UrlEncode(keys.relayToPhone)).toBe(VECTOR.relayToPhoneB64);
  });

  it('gives a different key for a different session', async () => {
    const base = await deriveRelayMacKeys(
      base64UrlDecode(VECTOR.credentialB64)!,
      base64UrlDecode(VECTOR.deviceNonceB64)!,
      base64UrlDecode(VECTOR.relayNonceB64)!,
      VECTOR.deviceId,
      VECTOR.sessionId,
    );
    const other = await deriveRelayMacKeys(
      base64UrlDecode(VECTOR.credentialB64)!,
      base64UrlDecode(VECTOR.deviceNonceB64)!,
      base64UrlDecode(VECTOR.relayNonceB64)!,
      VECTOR.deviceId,
      'sess_other',
    );
    expect(base64UrlEncode(other.relayToPhone)).not.toBe(
      base64UrlEncode(base.relayToPhone),
    );
  });
});

describe('the per-message MAC', () => {
  it('produces the expected tag over the exact envelope bytes', async () => {
    const keys = await deriveRelayMacKeys(
      base64UrlDecode(VECTOR.credentialB64)!,
      base64UrlDecode(VECTOR.deviceNonceB64)!,
      base64UrlDecode(VECTOR.relayNonceB64)!,
      VECTOR.deviceId,
      VECTOR.sessionId,
    );
    const tag = await computeMac(keys.relayToPhone, encoder.encode(VECTOR.envelopeJson));
    expect(base64UrlEncode(tag)).toBe(VECTOR.tagB64);
  });

  it('verifies a valid tag', async () => {
    const keys = await deriveRelayMacKeys(
      base64UrlDecode(VECTOR.credentialB64)!,
      base64UrlDecode(VECTOR.deviceNonceB64)!,
      base64UrlDecode(VECTOR.relayNonceB64)!,
      VECTOR.deviceId,
      VECTOR.sessionId,
    );
    const tag = await computeMac(keys.relayToPhone, encoder.encode(VECTOR.envelopeJson));
    const wire = buildMacWire(tag, VECTOR.envelopeJson);
    expect(await verifyMacWire(wire, keys.relayToPhone)).toBe(true);
  });

  it('refuses an altered byte', async () => {
    const keys = await deriveRelayMacKeys(
      base64UrlDecode(VECTOR.credentialB64)!,
      base64UrlDecode(VECTOR.deviceNonceB64)!,
      base64UrlDecode(VECTOR.relayNonceB64)!,
      VECTOR.deviceId,
      VECTOR.sessionId,
    );
    const tag = await computeMac(keys.relayToPhone, encoder.encode(VECTOR.envelopeJson));
    const wire = buildMacWire(tag, VECTOR.envelopeJson.replace('STATE ok', 'STATE no'));
    expect(await verifyMacWire(wire, keys.relayToPhone)).toBe(false);
  });

  it('refuses a tag made with the other direction key', async () => {
    const keys = await deriveRelayMacKeys(
      base64UrlDecode(VECTOR.credentialB64)!,
      base64UrlDecode(VECTOR.deviceNonceB64)!,
      base64UrlDecode(VECTOR.relayNonceB64)!,
      VECTOR.deviceId,
      VECTOR.sessionId,
    );
    const tag = await computeMac(keys.phoneToRelay, encoder.encode(VECTOR.envelopeJson));
    const wire = buildMacWire(tag, VECTOR.envelopeJson);
    expect(await verifyMacWire(wire, keys.relayToPhone)).toBe(false);
  });

  it('refuses a malformed wire form', async () => {
    expect(splitMacWire('no separator')).toBeNull();
    expect(splitMacWire('.envelope')).toBeNull();
    expect(splitMacWire('tag.envelope')).toBeNull();
  });

  it('compares tags in constant time', () => {
    const a = new Uint8Array([1, 2, 3]);
    const b = new Uint8Array([1, 2, 3]);
    const c = new Uint8Array([1, 2, 4]);
    expect(constantTimeEquals(a, b)).toBe(true);
    expect(constantTimeEquals(a, c)).toBe(false);
    expect(constantTimeEquals(a, new Uint8Array([1, 2]))).toBe(false);
  });
});
