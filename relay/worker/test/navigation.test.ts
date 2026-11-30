import { env, SELF } from 'cloudflare:test';
import { describe, expect, it } from 'vitest';

import {
  base64UrlDecode,
  base64UrlEncode,
  buildMacWire,
  computeMac,
  deriveRelayMacKeys,
  splitMacWire,
  verifyMacWire,
} from '../src/mac';
import { capabilityHash, credentialVerifier, lookupCapability, registerDevice } from '../src/registry';
import type { Env } from '../src/types';

/** The generated binding types are not available, so the env is asserted. */
const relayEnv = env as unknown as Env;

/** A capability value in the production format. */
const CAPABILITY = 'cap_AAAAAAAAAAAAAAAAAAAAAA';

const encoder = new TextEncoder();

/** Waits until the relay has recorded the capability hash. */
async function waitForCapability(hash: string): Promise<void> {
  for (let attempt = 0; attempt < 100; attempt += 1) {
    if ((await lookupCapability(relayEnv, hash)) !== null) return;
    await new Promise((resolve) => setTimeout(resolve, 20));
  }
  throw new Error('The capability was never registered');
}

/** Collects the frames the relay sends, so no frame is missed. */
function createMessageQueue(socket: WebSocket): { next(): Promise<string> } {
  const queued: string[] = [];
  const waiters: ((message: string) => void)[] = [];
  socket.addEventListener('message', (event: MessageEvent) => {
    const text =
      typeof event.data === 'string' ? event.data : new TextDecoder().decode(event.data);
    const waiter = waiters.shift();
    if (waiter !== undefined) waiter(text);
    else queued.push(text);
  });
  return {
    next(): Promise<string> {
      const message = queued.shift();
      if (message !== undefined) return Promise.resolve(message);
      return new Promise<string>((resolve) => waiters.push(resolve));
    },
  };
}

describe('the relay routes', () => {
  it('serves liveness without revealing anything', async () => {
    const response = await SELF.fetch('https://relay.example/gitana/health');
    expect(response.status).toBe(200);
    expect(response.headers.get('cache-control')).toBe('no-store');
    const body = (await response.json()) as Record<string, unknown>;
    expect(body).toEqual({ status: 'ok' });
  });

  it('refuses an unknown route', async () => {
    const response = await SELF.fetch('https://relay.example/relay/v1/agent/devices/x/requests');
    expect(response.status).toBe(404);
  });

  it('refuses a method it does not serve', async () => {
    const response = await SELF.fetch('https://relay.example/gitana/health', { method: 'POST' });
    expect(response.status).toBe(405);
  });

  it('refuses a navigation request without a capability', async () => {
    const response = await SELF.fetch('https://relay.example/gitana/nav/v1/s');
    expect(response.status).toBe(400);
    const body = (await response.json()) as { error: { code: string } };
    expect(body.error.code).toBe('VALIDATION_FAILED');
  });

  it('refuses an unknown capability without contacting a device', async () => {
    const response = await SELF.fetch(
      `https://relay.example/gitana/nav/v1/s?t=${CAPABILITY}&cmd=status&seq=1`,
    );
    expect(response.status).toBe(400);
    const body = (await response.json()) as { error: { code: string; message: string } };
    expect(body.error.code).toBe('VALIDATION_FAILED');
    expect(body.error.message).not.toContain(CAPABILITY);
  });
});

describe('the device connect route', () => {
  it('refuses an upgrade without a credential', async () => {
    const response = await SELF.fetch('https://relay.example/gitana/device/v1/connect', {
      headers: { Upgrade: 'websocket' },
    });
    expect(response.status).toBe(401);
  });

  it('refuses an upgrade with a credential it does not know', async () => {
    const response = await SELF.fetch('https://relay.example/gitana/device/v1/connect', {
      headers: {
        Upgrade: 'websocket',
        Authorization: `Bearer ${base64UrlEncode(new Uint8Array(32).fill(1))}`,
        'Gitana-Device-Nonce': base64UrlEncode(new Uint8Array(32).fill(2)),
      },
    });
    expect(response.status).toBe(401);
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
    const hash = await capabilityHash(CAPABILITY);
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
      `https://relay.example/gitana/nav/v1/s?t=${CAPABILITY}&cmd=status&seq=1`,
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
    expect(command.payload.t).toBe(CAPABILITY);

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
  });
});
