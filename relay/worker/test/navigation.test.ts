import { SELF } from 'cloudflare:test';
import { afterEach, describe, expect, it, vi } from 'vitest';

import worker from '../src/index';
import { LIMITS, ROUTES } from '../src/limits';
import {
  base64UrlDecode,
  base64UrlEncode,
  buildMacWire,
  computeMac,
  deriveRelayMacKeys,
  splitMacWire,
  verifyMacWire,
} from '../src/mac';
import { resetEdgeRateLimit } from '../src/rate-limit';
import {
  capabilityHash,
  credentialVerifier,
  lookupCapability,
  registerCapability,
  registerDevice,
  revokeDevice,
  rotateDeviceCredential,
} from '../src/registry';
import {
  assertCanonicalErrorBody,
  connectDevice,
  createDoSpyEnv,
  createMessageQueue,
  makeCapability,
  makeToken32,
  relayEnv,
  TEST_CAPABILITY,
  waitForCapability,
} from './helpers';

const encoder = new TextEncoder();

afterEach(() => {
  resetEdgeRateLimit();
  vi.useRealTimers();
});

describe('the relay routes', () => {
  it('serves liveness without revealing anything', async () => {
    const response = await SELF.fetch('https://relay.example/gitana/health');
    expect(response.status).toBe(200);
    expect(response.headers.get('cache-control')).toBe('no-store');
    expect(response.headers.get('content-type')).toContain('application/json');
    const body = (await response.json()) as Record<string, unknown>;
    expect(body).toEqual({ status: 'ok' });
  });

  it('refuses an unknown route', async () => {
    const response = await SELF.fetch('https://relay.example/relay/v1/agent/devices/x/requests');
    expect(response.status).toBe(404);
    assertCanonicalErrorBody(await response.json(), 'NOT_FOUND');
  });

  it('refuses a method it does not serve', async () => {
    const response = await SELF.fetch('https://relay.example/gitana/health', { method: 'POST' });
    expect(response.status).toBe(405);
    expect(response.headers.get('allow')).toBe('GET');
  });

  it('refuses a navigation request without a capability', async () => {
    const response = await SELF.fetch('https://relay.example/gitana/nav/v1/s');
    expect(response.status).toBe(400);
    const body = (await response.json()) as { error: { code: string } };
    expect(body.error.code).toBe('VALIDATION_FAILED');
    assertCanonicalErrorBody(body, 'VALIDATION_FAILED');
  });

  it('refuses an unknown capability without contacting a device', async () => {
    const { spiedEnv, getCalls } = createDoSpyEnv();
    const response = await worker.fetch(
      new Request(
        `https://relay.example/gitana/nav/v1/s?t=${TEST_CAPABILITY}&cmd=status&seq=1`,
      ),
      spiedEnv,
    );
    expect(response.status).toBe(400);
    expect(getCalls).not.toHaveBeenCalled();
    const body = (await response.json()) as { error: { code: string; message: string } };
    expect(body.error.code).toBe('VALIDATION_FAILED');
    expect(body.error.message).not.toContain(TEST_CAPABILITY);
    assertCanonicalErrorBody(body, 'VALIDATION_FAILED');
  });
});

describe('E1 — full public route × method × status matrix', () => {
  const disallowedMethods = ['POST', 'PUT', 'DELETE', 'PATCH', 'OPTIONS'] as const;

  it('health: GET returns 200 JSON and reveals no device/account info', async () => {
    const res = await SELF.fetch(`https://relay.example${ROUTES.HEALTH}`);
    expect(res.status).toBe(200);
    expect(res.headers.get('content-type')).toBe('application/json; charset=utf-8');
    expect(res.headers.get('cache-control')).toBe('no-store');
    const json = (await res.json()) as Record<string, unknown>;
    expect(Object.keys(json)).toEqual(['status']);
    expect(json).toEqual({ status: 'ok' });
  });

  it.each(disallowedMethods)('health: %s returns 405 with Allow: GET', async (method) => {
    const res = await SELF.fetch(`https://relay.example${ROUTES.HEALTH}`, { method });
    expect(res.status).toBe(405);
    expect(res.headers.get('allow')).toBe('GET');
    expect(res.headers.get('content-type')).toBe('application/json; charset=utf-8');
    assertCanonicalErrorBody(await res.json(), 'METHOD_NOT_ALLOWED');
  });

  it.each(disallowedMethods)(
    'device-connect: %s returns 405 with Allow: GET and no DO fall-through',
    async (method) => {
      const { spiedEnv, getCalls } = createDoSpyEnv();
      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.DEVICE_CONNECT}`, { method }),
        spiedEnv,
      );
      expect(res.status).toBe(405);
      expect(res.headers.get('allow')).toBe('GET');
      expect(res.headers.get('content-type')).toBe('application/json; charset=utf-8');
      expect(getCalls).not.toHaveBeenCalled();
      assertCanonicalErrorBody(await res.json(), 'METHOD_NOT_ALLOWED');
    },
  );

  it.each(disallowedMethods)(
    'navigate: %s returns 405 with Allow: GET and no DO fall-through',
    async (method) => {
      const { spiedEnv, getCalls } = createDoSpyEnv();
      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`, { method }),
        spiedEnv,
      );
      expect(res.status).toBe(405);
      expect(res.headers.get('allow')).toBe('GET');
      expect(res.headers.get('content-type')).toBe('application/json; charset=utf-8');
      expect(getCalls).not.toHaveBeenCalled();
      assertCanonicalErrorBody(await res.json(), 'METHOD_NOT_ALLOWED');
    },
  );

  it('unknown route returns 404 with canonical error', async () => {
    for (const path of ['/', '/gitana', '/gitana/unknown', '/health']) {
      const res = await SELF.fetch(`https://relay.example${path}`);
      expect(res.status).toBe(404);
      expect(res.headers.get('content-type')).toBe('application/json; charset=utf-8');
      assertCanonicalErrorBody(await res.json(), 'NOT_FOUND');
    }
  });

  it('failure responses carry exact status codes and canonical error shape', async () => {
    // 400 VALIDATION_FAILED
    const r400 = await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=bad`);
    expect(r400.status).toBe(400);
    assertCanonicalErrorBody(await r400.json(), 'VALIDATION_FAILED');

    // 401 RELAY_AUTH_FAILED
    const r401 = await SELF.fetch(`https://relay.example${ROUTES.DEVICE_CONNECT}`);
    expect(r401.status).toBe(401);
    assertCanonicalErrorBody(await r401.json(), 'RELAY_AUTH_FAILED');

    // 404 NOT_FOUND
    const r404 = await SELF.fetch('https://relay.example/nonexistent');
    expect(r404.status).toBe(404);
    assertCanonicalErrorBody(await r404.json(), 'NOT_FOUND');

    // 405 METHOD_NOT_ALLOWED
    const r405 = await SELF.fetch(`https://relay.example${ROUTES.HEALTH}`, { method: 'PUT' });
    expect(r405.status).toBe(405);
    assertCanonicalErrorBody(await r405.json(), 'METHOD_NOT_ALLOWED');

    // 413 PAYLOAD_TOO_LARGE
    const longVal = 'a'.repeat(LIMITS.MAX_URL_LENGTH);
    const r413 = await SELF.fetch(
      `https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}&cmd=set&field=a&value=${longVal}&seq=1`,
    );
    expect(r413.status).toBe(413);
    assertCanonicalErrorBody(await r413.json(), 'PAYLOAD_TOO_LARGE');

    // 429 RATE_LIMITED
    const rateIp = '198.51.100.42';
    for (let i = 0; i < LIMITS.EDGE_RATE_LIMIT_PER_MINUTE; i += 1) {
      await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`, {
        headers: { 'cf-connecting-ip': rateIp },
      });
    }
    const r429 = await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${TEST_CAPABILITY}`, {
      headers: { 'cf-connecting-ip': rateIp },
    });
    expect(r429.status).toBe(429);
    assertCanonicalErrorBody(await r429.json(), 'RATE_LIMITED');

    // 503 DEVICE_OFFLINE
    const offlineDevice = await connectDevice({ deviceId: 'dev_offline_matrix' });
    const capOffline = 'cap_OFFLINEMATRIX000000001';
    await offlineDevice.registerCapability(capOffline);
    offlineDevice.ws.close(1000, 'closing');
    await offlineDevice.messages.waitForClose();
    const r503 = await SELF.fetch(
      `https://relay.example${ROUTES.NAVIGATION}?t=${capOffline}&cmd=status&seq=1`,
    );
    expect(r503.status).toBe(503);
    assertCanonicalErrorBody(await r503.json(), 'DEVICE_OFFLINE');
  });
});

describe('the device connect route & E1 device authentication failure matrix', () => {
  it('device-auth: missing Authorization -> 401', async () => {
    const { spiedEnv, getCalls } = createDoSpyEnv();
    const res = await worker.fetch(
      new Request(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
        headers: { Upgrade: 'websocket' },
      }),
      spiedEnv,
    );
    expect(res.status).toBe(401);
    expect(getCalls).not.toHaveBeenCalled();
    assertCanonicalErrorBody(await res.json(), 'RELAY_AUTH_FAILED');
  });

  it('device-auth: malformed Authorization scheme -> 401', async () => {
    const validCred = makeToken32(9);
    const validNonce = makeToken32(10);
    for (const auth of [
      `Basic ${validCred}`,
      `bearer ${validCred}`,
      'Bearer',
      'Bearer ',
      `Bearer  ${validCred}`,
      validCred,
    ]) {
      const { spiedEnv, getCalls } = createDoSpyEnv();
      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
          headers: {
            Upgrade: 'websocket',
            Authorization: auth,
            'Gitana-Device-Nonce': validNonce,
          },
        }),
        spiedEnv,
      );
      expect(res.status).toBe(401);
      expect(getCalls).not.toHaveBeenCalled();
      const text = await res.text();
      expect(text).not.toContain(validCred);
      assertCanonicalErrorBody(JSON.parse(text), 'RELAY_AUTH_FAILED');
    }
  });

  it('device-auth: Bearer with trailing garbage -> 401', async () => {
    const validCred = makeToken32(11);
    const validNonce = makeToken32(12);
    const { spiedEnv, getCalls } = createDoSpyEnv();
    const res = await worker.fetch(
      new Request(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
        headers: {
          Upgrade: 'websocket',
          Authorization: `Bearer ${validCred} extra_garbage`,
          'Gitana-Device-Nonce': validNonce,
        },
      }),
      spiedEnv,
    );
    expect(res.status).toBe(401);
    expect(getCalls).not.toHaveBeenCalled();
    const text = await res.text();
    expect(text).not.toContain(validCred);
    assertCanonicalErrorBody(JSON.parse(text), 'RELAY_AUTH_FAILED');
  });

  it('device-auth: credential != 32 bytes (short/long) -> 401', async () => {
    const validNonce = makeToken32(13);
    const shortCred = base64UrlEncode(new Uint8Array(16).fill(1));
    const longCred = base64UrlEncode(new Uint8Array(48).fill(1));
    for (const badCred of [shortCred, longCred]) {
      const { spiedEnv, getCalls } = createDoSpyEnv();
      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
          headers: {
            Upgrade: 'websocket',
            Authorization: `Bearer ${badCred}`,
            'Gitana-Device-Nonce': validNonce,
          },
        }),
        spiedEnv,
      );
      expect(res.status).toBe(401);
      expect(getCalls).not.toHaveBeenCalled();
      const text = await res.text();
      expect(text).not.toContain(badCred);
    }
  });

  it('device-auth: credential non-base64url chars -> 401', async () => {
    const validNonce = makeToken32(14);
    const badCred = `${'A'.repeat(42)}=`;
    const badCred2 = `${'A'.repeat(41)}+/`;
    for (const cred of [badCred, badCred2]) {
      const { spiedEnv, getCalls } = createDoSpyEnv();
      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
          headers: {
            Upgrade: 'websocket',
            Authorization: `Bearer ${cred}`,
            'Gitana-Device-Nonce': validNonce,
          },
        }),
        spiedEnv,
      );
      expect(res.status).toBe(401);
      expect(getCalls).not.toHaveBeenCalled();
      const text = await res.text();
      expect(text).not.toContain(cred);
    }
  });

  it('device-auth: nonce != 32 bytes or non-base64url -> 401', async () => {
    const cred = makeToken32(15);
    await registerDevice(relayEnv, await credentialVerifier(cred), 'dev_nonce_test');
    const shortNonce = base64UrlEncode(new Uint8Array(16).fill(2));
    const longNonce = base64UrlEncode(new Uint8Array(40).fill(2));
    const badCharsNonce = `${'B'.repeat(42)}$`;

    for (const nonce of ['', shortNonce, longNonce, badCharsNonce]) {
      const { spiedEnv, getCalls } = createDoSpyEnv();
      const res = await worker.fetch(
        new Request(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
          headers: {
            Upgrade: 'websocket',
            Authorization: `Bearer ${cred}`,
            ...(nonce.length > 0 ? { 'Gitana-Device-Nonce': nonce } : {}),
          },
        }),
        spiedEnv,
      );
      expect(res.status).toBe(401);
      expect(getCalls).not.toHaveBeenCalled();
      const text = await res.text();
      expect(text).not.toContain(cred);
    }
  });

  it('device-auth: wrong but well-formed credential -> 401', async () => {
    const wrongCred = makeToken32(16);
    const validNonce = makeToken32(17);
    const { spiedEnv, getCalls } = createDoSpyEnv();
    const res = await worker.fetch(
      new Request(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
        headers: {
          Upgrade: 'websocket',
          Authorization: `Bearer ${wrongCred}`,
          'Gitana-Device-Nonce': validNonce,
        },
      }),
      spiedEnv,
    );
    expect(res.status).toBe(401);
    expect(getCalls).not.toHaveBeenCalled();
    const text = await res.text();
    expect(text).not.toContain(wrongCred);
    assertCanonicalErrorBody(JSON.parse(text), 'RELAY_AUTH_FAILED');
  });

  it('device-auth: stale registration (fake clock) -> 401', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-04T12:00:00.000Z'));

    const cred = makeToken32(18);
    const nonce = makeToken32(19);
    await registerDevice(relayEnv, await credentialVerifier(cred), 'dev_stale_reg', {
      expiresAt: Date.now() + 60_000,
    });

    // Advance past registration TTL
    vi.advanceTimersByTime(60_001);

    const { spiedEnv, getCalls } = createDoSpyEnv();
    const res = await worker.fetch(
      new Request(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
        headers: {
          Upgrade: 'websocket',
          Authorization: `Bearer ${cred}`,
          'Gitana-Device-Nonce': nonce,
        },
      }),
      spiedEnv,
    );
    expect(res.status).toBe(401);
    expect(getCalls).not.toHaveBeenCalled();
    const text = await res.text();
    expect(text).not.toContain(cred);
  });

  it('device-auth: rotated credential — old rejected, new accepted', async () => {
    const oldCred = makeToken32(20);
    const newCred = makeToken32(21);
    const nonce = makeToken32(22);
    const deviceId = 'dev_rotate_test';

    await registerDevice(relayEnv, await credentialVerifier(oldCred), deviceId);
    await rotateDeviceCredential(
      relayEnv,
      await credentialVerifier(oldCred),
      await credentialVerifier(newCred),
      deviceId,
    );

    const { spiedEnv, getCalls } = createDoSpyEnv();
    const oldRes = await worker.fetch(
      new Request(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
        headers: {
          Upgrade: 'websocket',
          Authorization: `Bearer ${oldCred}`,
          'Gitana-Device-Nonce': nonce,
        },
      }),
      spiedEnv,
    );
    expect(oldRes.status).toBe(401);
    expect(getCalls).not.toHaveBeenCalled();
    expect(await oldRes.text()).not.toContain(oldCred);

    const connected = await connectDevice({
      deviceId,
      credential: newCred,
      nonce,
      register: false,
    });
    expect(connected.deviceId).toBe(deviceId);
    connected.ws.close(1000, 'done');
  });

  it('device-auth: revoked credential — rejected pre-DO', async () => {
    const cred = makeToken32(23);
    const nonce = makeToken32(24);
    const verifier = await credentialVerifier(cred);
    await registerDevice(relayEnv, verifier, 'dev_revoked_test');
    await revokeDevice(relayEnv, verifier);

    const { spiedEnv, getCalls } = createDoSpyEnv();
    const res = await worker.fetch(
      new Request(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
        headers: {
          Upgrade: 'websocket',
          Authorization: `Bearer ${cred}`,
          'Gitana-Device-Nonce': nonce,
        },
      }),
      spiedEnv,
    );
    expect(res.status).toBe(401);
    expect(getCalls).not.toHaveBeenCalled();
    const text = await res.text();
    expect(text).not.toContain(cred);
    assertCanonicalErrorBody(JSON.parse(text), 'RELAY_AUTH_FAILED');
  });

  it('device-auth: query-parameter credential is ignored', async () => {
    const cred = makeToken32(25);
    const nonce = makeToken32(26);
    await registerDevice(relayEnv, await credentialVerifier(cred), 'dev_query_cred_test');

    const { spiedEnv, getCalls } = createDoSpyEnv();
    const res = await worker.fetch(
      new Request(
        `https://relay.example${ROUTES.DEVICE_CONNECT}?credential=${cred}&nonce=${nonce}`,
        { headers: { Upgrade: 'websocket' } },
      ),
      spiedEnv,
    );
    expect(res.status).toBe(401);
    expect(getCalls).not.toHaveBeenCalled();
    const text = await res.text();
    expect(text).not.toContain(cred);
  });

  it('device-auth: response body never echoes credential', async () => {
    const cred = makeToken32(27);
    const nonce = makeToken32(28);
    await registerDevice(relayEnv, await credentialVerifier(cred), 'dev_no_echo_test');

    // Wrong nonce failure
    const failRes = await SELF.fetch(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
      headers: {
        Upgrade: 'websocket',
        Authorization: `Bearer ${cred}`,
        'Gitana-Device-Nonce': 'bad',
      },
    });
    expect(failRes.status).toBe(401);
    expect(await failRes.text()).not.toMatch(new RegExp(cred));
  });
});

describe('a connected device', () => {
  it('receives a navigation command and answers with a panel', async () => {
    const credential = base64UrlEncode(new Uint8Array(32).fill(7));
    const deviceNonce = base64UrlEncode(new Uint8Array(32).fill(8));
    const deviceId = 'dev_test';
    await registerDevice(relayEnv, await credentialVerifier(credential), deviceId);

    const upgrade = await SELF.fetch('https://relay.example/gitana/device/v1/connect', {
      headers: {
        Upgrade: 'websocket',
        Authorization: `Bearer ${credential}`,
        'Gitana-Device-Nonce': deviceNonce,
      },
    });
    expect(upgrade.status).toBe(101);
    const socket = upgrade.webSocket;
    expect(socket).not.toBeNull();
    // The listener is attached before the handshake, so no frame is missed.
    const messages = createMessageQueue(socket!);
    socket!.accept();

    // The first frame is the session hello, signed with the relay-to-phone key.
    const helloText = await messages.next();
    const helloWire = splitMacWire(helloText);
    expect(helloWire).not.toBeNull();
    const hello = JSON.parse(helloWire!.envelopeJson) as {
      type: string;
      session_id: string;
      payload: { relay_nonce: string };
    };
    expect(hello.type).toBe('session_hello');

    const keys = await deriveRelayMacKeys(
      base64UrlDecode(credential)!,
      base64UrlDecode(deviceNonce)!,
      base64UrlDecode(hello.payload.relay_nonce)!,
      deviceId,
      hello.session_id,
    );
    expect(await verifyMacWire(helloText, keys.relayToPhone)).toBe(true);

    // The phone registers only the hash of the capability, the device it
    // belongs to and its expiry.
    const hash = await capabilityHash(TEST_CAPABILITY);
    const control = JSON.stringify({
      kind: 'capability_register',
      hash,
      expires_at: Date.now() + 600_000,
    });
    const controlTag = await computeMac(keys.phoneToRelay, encoder.encode(control));
    socket!.send(buildMacWire(controlTag, control));
    await waitForCapability(hash);

    // The agent opens the navigation route.
    const navigation = SELF.fetch(
      `https://relay.example/gitana/nav/v1/s?t=${TEST_CAPABILITY}&cmd=status&seq=1`,
    );

    // The phone answers the forwarded command.
    const commandWire = splitMacWire(await messages.next());
    expect(commandWire).not.toBeNull();
    const command = JSON.parse(commandWire!.envelopeJson) as {
      type: string;
      correlation_id: string;
      payload: { t: string; cmd?: string };
    };
    expect(command.type).toBe('nav_command');
    expect(command.payload.t).toBe(TEST_CAPABILITY);

    const reply = JSON.stringify({
      relay_version: '1.0',
      type: 'nav_reply',
      device_id: deviceId,
      session_id: hello.session_id,
      seq: 1,
      correlation_id: command.correlation_id,
      issued_at: new Date().toISOString(),
      expires_at: new Date(Date.now() + 300_000).toISOString(),
      payload: { http_status: 200, body: 'STATE ACTIVE\nTASK demo\n' },
    });
    const replyTag = await computeMac(keys.phoneToRelay, encoder.encode(reply));
    socket!.send(buildMacWire(replyTag, reply));

    const response = await navigation;
    expect(response.status).toBe(200);
    expect(response.headers.get('content-type')).toBe('text/plain; charset=utf-8');
    expect(response.headers.get('cache-control')).toBe('no-store');
    expect(await response.text()).toBe('STATE ACTIVE\nTASK demo\n');
    socket!.close(1000, 'done');
  });
});

describe('E2 — Expiry boundary and KV eventual consistency', () => {
  // Semantics confirmed in `relay/worker/src/registry.ts` line 102 (`lookupCapability`):
  //   `if (record.expiresAt <= Date.now()) return null;`
  // Expiry comparison operator is `<=`: records at `now === expiresAt` or `now > expiresAt`
  // are refused; `now < expiresAt` (even by 1 ms) is accepted.

  it('expiry: record valid just-before expiry accepted', async () => {
    const dev = await connectDevice({
      deviceId: 'dev_exp_before',
      credential: makeToken32(201),
      nonce: makeToken32(202),
    });

    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-04T18:00:00.000Z'));

    const cap = makeCapability(90);
    const hash = await capabilityHash(cap);
    const expiresAt = Date.now() + 10_000;
    await registerCapability(relayEnv, hash, dev.deviceId, expiresAt);

    vi.setSystemTime(expiresAt - 1);
    expect(await lookupCapability(relayEnv, hash)).toEqual({
      deviceId: dev.deviceId,
      expiresAt,
    });

    const navPromise = SELF.fetch(
      `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
    );
    const cmd = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
      correlation_id: string;
    };
    await dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: 'JUST_BEFORE_OK\n' });
    expect((await navPromise).status).toBe(200);
    dev.ws.close(1000, 'done');
  });

  it('expiry: record exactly at expiry — behaviour matches registry.ts <= semantics', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-04T18:01:00.000Z'));

    const cap = makeCapability(91);
    const hash = await capabilityHash(cap);
    const expiresAt = Date.now() + 5000;
    await relayEnv.CAPABILITY_REGISTRY.put(
      `cap:${hash}`,
      JSON.stringify({ deviceId: 'dev_exp_exact', expiresAt }),
    );

    // At `now === expiresAt`, `record.expiresAt <= Date.now()` refuses the capability.
    vi.setSystemTime(expiresAt);
    expect(await lookupCapability(relayEnv, hash)).toBeNull();

    const { spiedEnv, getCalls } = createDoSpyEnv();
    const res = await worker.fetch(
      new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
      spiedEnv,
    );
    expect(res.status).toBe(400);
    expect(getCalls).not.toHaveBeenCalled();
    assertCanonicalErrorBody(await res.json(), 'VALIDATION_FAILED');
  });

  it('expiry: record just-after expiry refused', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-04T18:02:00.000Z'));

    const cap = makeCapability(92);
    const hash = await capabilityHash(cap);
    const expiresAt = Date.now() + 5000;
    await relayEnv.CAPABILITY_REGISTRY.put(
      `cap:${hash}`,
      JSON.stringify({ deviceId: 'dev_exp_after', expiresAt }),
    );

    vi.setSystemTime(expiresAt + 1);
    expect(await lookupCapability(relayEnv, hash)).toBeNull();

    const { spiedEnv, getCalls } = createDoSpyEnv();
    const res = await worker.fetch(
      new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
      spiedEnv,
    );
    expect(res.status).toBe(400);
    expect(getCalls).not.toHaveBeenCalled();
  });

  it('expiry: application expiry authoritative over KV TTL (KV hit with expired record refused)', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-04T18:03:00.000Z'));

    const cap = makeCapability(93);
    const hash = await capabilityHash(cap);
    // KV TTL is >= 60s, while application expiry is 10s
    await registerCapability(relayEnv, hash, 'dev_exp_kv_ttl', Date.now() + 10_000);
    vi.advanceTimersByTime(15_000);

    // Record is still physically present in KV, yet refused by application expiry check
    expect(await relayEnv.CAPABILITY_REGISTRY.get(`cap:${hash}`)).not.toBeNull();
    expect(await lookupCapability(relayEnv, hash)).toBeNull();

    const { spiedEnv, getCalls } = createDoSpyEnv();
    const res = await worker.fetch(
      new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
      spiedEnv,
    );
    expect(res.status).toBe(400);
    expect(getCalls).not.toHaveBeenCalled();
  });

  it('expiry: KV miss does not resurrect expired or evicted application record', async () => {
    const cap = makeCapability(94);
    const hash = await capabilityHash(cap);
    await relayEnv.CAPABILITY_REGISTRY.delete(`cap:${hash}`);

    const { spiedEnv, getCalls } = createDoSpyEnv();
    const res = await worker.fetch(
      new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
      spiedEnv,
    );
    expect(res.status).toBe(400);
    expect(getCalls).not.toHaveBeenCalled();
  });

  it('expiry: missing expiry field refused', async () => {
    const cap = makeCapability(95);
    const hash = await capabilityHash(cap);
    await relayEnv.CAPABILITY_REGISTRY.put(
      `cap:${hash}`,
      JSON.stringify({ deviceId: 'dev_exp_missing' }),
    );
    expect(await lookupCapability(relayEnv, hash)).toBeNull();
    const { spiedEnv, getCalls } = createDoSpyEnv();
    const res = await worker.fetch(
      new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
      spiedEnv,
    );
    expect(res.status).toBe(400);
    expect(getCalls).not.toHaveBeenCalled();
  });

  it('expiry: expiry in far past refused without DO contact', async () => {
    const cap = makeCapability(96);
    const hash = await capabilityHash(cap);
    await relayEnv.CAPABILITY_REGISTRY.put(
      `cap:${hash}`,
      JSON.stringify({ deviceId: 'dev_exp_far_past', expiresAt: 1000 }),
    );

    const { spiedEnv, getCalls } = createDoSpyEnv();
    const res = await worker.fetch(
      new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
      spiedEnv,
    );
    expect(res.status).toBe(400);
    expect(getCalls).not.toHaveBeenCalled();
  });

  it('expiry: expiry in far future accepted until real max enforced elsewhere', async () => {
    const dev = await connectDevice({
      deviceId: 'dev_exp_far_future',
      credential: makeToken32(203),
      nonce: makeToken32(204),
    });
    const cap = makeCapability(97);
    const farFuture = Date.now() + 365 * 24 * 60 * 60 * 1000;
    await dev.registerCapability(cap, farFuture);

    const navPromise = SELF.fetch(
      `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
    );
    const cmd = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
      correlation_id: string;
    };
    await dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: 'FAR_FUTURE_OK\n' });
    expect((await navPromise).status).toBe(200);
    dev.ws.close(1000, 'done');
  });

  it('expiry: millisecond granularity — 1 ms before accepted, at and 1 ms after refused', async () => {
    const dev = await connectDevice({
      deviceId: 'dev_exp_ms_gran',
      credential: makeToken32(205),
      nonce: makeToken32(206),
    });

    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-04T18:05:00.000Z'));

    const cap = makeCapability(98);
    const hash = await capabilityHash(cap);
    const expiresAt = Date.now() + 20_000;
    await registerCapability(relayEnv, hash, dev.deviceId, expiresAt);

    // 1 ms before -> accepted
    vi.setSystemTime(expiresAt - 1);
    const okNav = SELF.fetch(
      `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
    );
    const cmd = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
      correlation_id: string;
    };
    await dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: 'MS_OK\n' });
    expect((await okNav).status).toBe(200);

    // Exactly at expiry -> refused (<=)
    vi.setSystemTime(expiresAt);
    expect(
      (await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=2`))
        .status,
    ).toBe(400);

    // 1 ms after expiry -> refused
    vi.setSystemTime(expiresAt + 1);
    expect(
      (await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=3`))
        .status,
    ).toBe(400);

    dev.ws.close(1000, 'done');
  });
});

describe('E2 — Malformed registry records fail closed', () => {
  // Contract note: `lookupCapability` in `relay/worker/src/registry.ts` extracts
  // `{ deviceId, expiresAt }` (plus optional `revoked`), enforces `MAX_CAPABILITY_RECORD_BYTES`
  // (2048 bytes) and `DEVICE_ID_PATTERN` (/^dev_[A-Za-z0-9_-]{1,128}$/), and tolerates
  // extra unexpected fields for forward compatibility.

  async function putRawAndAssertRefused(rawValue: string, leakNeedle?: string): Promise<void> {
    const cap = makeCapability();
    const hash = await capabilityHash(cap);
    await relayEnv.CAPABILITY_REGISTRY.put(`cap:${hash}`, rawValue);

    const { spiedEnv, getCalls } = createDoSpyEnv();
    const res = await worker.fetch(
      new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
      spiedEnv,
    );
    expect(res.status).toBe(400);
    expect(res.headers.get('cache-control')).toBe('no-store');
    expect(getCalls).not.toHaveBeenCalled();

    const text = await res.text();
    if (leakNeedle !== undefined && leakNeedle.length > 0) {
      expect(text).not.toContain(leakNeedle);
    }
    assertCanonicalErrorBody(JSON.parse(text), 'VALIDATION_FAILED');
  }

  it('registry: malformed JSON refused with safe error', async () => {
    await putRawAndAssertRefused('{not-valid-json_SECRET_LEAK', 'SECRET_LEAK');
  });

  it('registry: truncated JSON refused', async () => {
    await putRawAndAssertRefused('{"deviceId":"dev_trunc","expiresAt":', 'dev_trunc');
  });

  it('registry: empty string value refused', async () => {
    await putRawAndAssertRefused('');
  });

  it('registry: missing deviceId refused', async () => {
    await putRawAndAssertRefused(JSON.stringify({ expiresAt: Date.now() + 600_000 }));
  });

  it('registry: missing expiry refused', async () => {
    await putRawAndAssertRefused(JSON.stringify({ deviceId: 'dev_no_expiry' }), 'dev_no_expiry');
  });

  it('registry: missing hash key (stored unhashed/unprefixed) refused', async () => {
    const cap = makeCapability(99);
    // Stored under plaintext capability or raw hash without `cap:` hash prefix
    await relayEnv.CAPABILITY_REGISTRY.put(
      cap,
      JSON.stringify({ deviceId: 'dev_unprefixed', expiresAt: Date.now() + 600_000 }),
    );
    const { spiedEnv, getCalls } = createDoSpyEnv();
    const res = await worker.fetch(
      new Request(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`),
      spiedEnv,
    );
    expect(res.status).toBe(400);
    expect(getCalls).not.toHaveBeenCalled();
  });

  it('registry: deviceId as number refused', async () => {
    await putRawAndAssertRefused(
      JSON.stringify({ deviceId: 123456, expiresAt: Date.now() + 600_000 }),
      '123456',
    );
  });

  it('registry: expiry as string refused', async () => {
    await putRawAndAssertRefused(
      JSON.stringify({ deviceId: 'dev_str_exp', expiresAt: '9999999999999' }),
      'dev_str_exp',
    );
  });

  it('registry: hash/root payload as array refused', async () => {
    await putRawAndAssertRefused(JSON.stringify(['cap_hash', 'dev_array', Date.now() + 600_000]), 'dev_array');
  });

  it('registry: expiry as boolean refused', async () => {
    await putRawAndAssertRefused(
      JSON.stringify({ deviceId: 'dev_bool_exp', expiresAt: true }),
      'dev_bool_exp',
    );
  });

  it('registry: blank deviceId (empty string) refused', async () => {
    await putRawAndAssertRefused(
      JSON.stringify({ deviceId: '', expiresAt: Date.now() + 600_000 }),
    );
  });

  it('registry: whitespace-only deviceId refused', async () => {
    await putRawAndAssertRefused(
      JSON.stringify({ deviceId: '   \t\n  ', expiresAt: Date.now() + 600_000 }),
    );
  });

  it('registry: null on required field refused', async () => {
    await putRawAndAssertRefused(
      JSON.stringify({ deviceId: null, expiresAt: Date.now() + 600_000 }),
    );
    await putRawAndAssertRefused(JSON.stringify({ deviceId: 'dev_null_exp', expiresAt: null }));
    await putRawAndAssertRefused('null');
  });

  it('registry: oversized record refused', async () => {
    await putRawAndAssertRefused(
      JSON.stringify({
        deviceId: 'dev_oversized_rec',
        expiresAt: Date.now() + 600_000,
        padding: 'x'.repeat(3000),
      }),
      'dev_oversized_rec',
    );
  });

  it('registry: non-ASCII, NUL-byte, and BOM deviceId refused per DEVICE_ID_PATTERN', async () => {
    for (const badId of ['dev_üñîçødé', 'dev_nul\0byte', '\uFEFFdev_bom']) {
      await putRawAndAssertRefused(
        JSON.stringify({ deviceId: badId, expiresAt: Date.now() + 600_000 }),
        badId,
      );
    }
  });

  it('registry: extra unexpected field tolerated per contract while required fields enforced', async () => {
    const cap = makeCapability(100);
    const hash = await capabilityHash(cap);
    const expiresAt = Date.now() + 600_000;
    await relayEnv.CAPABILITY_REGISTRY.put(
      `cap:${hash}`,
      JSON.stringify({
        deviceId: 'dev_extra_field_ok',
        expiresAt,
        extraFutureHint: 'tolerated',
      }),
    );

    const record = await lookupCapability(relayEnv, hash);
    expect(record).toEqual({ deviceId: 'dev_extra_field_ok', expiresAt });
  });

  it('registry: malformed record does not leak field values in error body', async () => {
    const sentinel = 'MALFORMED_SENTINEL_SECRET_9876';
    await putRawAndAssertRefused(
      JSON.stringify({ deviceId: sentinel, expiresAt: 'invalid_expiry' }),
      sentinel,
    );
  });
});

