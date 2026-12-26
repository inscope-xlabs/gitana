import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import {
  base64UrlToBytes,
  buildControlSignatureString,
  bytesToBase64Url,
  bytesToHex,
  hmacSha256Hex,
  sha256Hex,
  signRegistrationResponse,
} from '../src/crypto.mjs';
import { findUnknownFields } from '../src/validation.mjs';

const vectors = JSON.parse(
  readFileSync(new URL('./shared-vectors.json', import.meta.url), 'utf8'),
);

function hexToBytes(hex) {
  const out = new Uint8Array(hex.length / 2);
  for (let i = 0; i < out.length; i++) {
    out[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  }
  return out;
}

describe('Shared JS/Kotlin contract vectors', () => {
  it('computes identical SHA-256 hex and base64url encodings', async () => {
    const hash = await sha256Hex(vectors.sha256.input);
    assert.equal(hash, vectors.sha256.expectedHex);

    const raw = hexToBytes(vectors.base64Url.rawBytesHex);
    const encoded = bytesToBase64Url(raw);
    assert.equal(encoded, vectors.base64Url.expectedBase64Url);
    assert.equal(bytesToHex(base64UrlToBytes(encoded)), vectors.base64Url.rawBytesHex);
  });

  it('builds canonical control request and registration response signatures', async () => {
    const req = vectors.controlRequest;
    const keyBytes = hexToBytes(req.controlKeyHex);
    const canonical = await buildControlSignatureString({
      method: req.method,
      pathWithSortedQuery: req.pathWithSortedQuery,
      timestamp: req.timestamp,
      nonce: req.nonce,
      rawBody: req.rawBody,
    });
    const expectedBodyHash = await sha256Hex(req.rawBody);
    assert.equal(
      canonical,
      `${req.method}\n${req.pathWithSortedQuery}\n${req.timestamp}\n${req.nonce}\n${expectedBodyHash}`,
    );
    const sig = `v1=${await hmacSha256Hex(keyBytes, canonical)}`;
    assert.match(sig, /^v1=[0-9a-f]{64}$/);
    if (req.expectedSignature) {
      assert.equal(sig, req.expectedSignature);
    }

    const reg = vectors.registrationResponse;
    const regSig = await signRegistrationResponse({
      controlKeyBytes: hexToBytes(reg.controlKeyHex),
      timestamp: reg.timestamp,
      registrationNonce: reg.registrationNonce,
      rawResponseBody: reg.rawResponseBody,
    });
    assert.match(regSig, /^v1=[0-9a-f]{64}$/);
    if (reg.expectedSignature) {
      assert.equal(regSig, reg.expectedSignature);
    }
  });

  it('validates provisioning payload allowlist matches control-plane schema', () => {
    const samplePayload = Object.fromEntries(
      vectors.provisioningPayloadAllowedKeys.map((k) => [k, 'v']),
    );
    assert.deepEqual(
      findUnknownFields(samplePayload, vectors.provisioningPayloadAllowedKeys),
      [],
    );
    assert.deepEqual(
      vectors.provisioningPayloadRequiredKeys.filter(
        (k) => !vectors.provisioningPayloadAllowedKeys.includes(k),
      ),
      [],
    );
  });
});
