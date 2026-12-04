import { env, SELF } from 'cloudflare:test';
import { expect } from 'vitest';

import { relayErrorSpec } from '../src/errors';
import type { RelayErrorCode } from '../src/errors';
import {
  base64UrlDecode,
  base64UrlEncode,
  buildMacWire,
  computeMac,
  deriveRelayMacKeys,
  splitMacWire,
  verifyMacWire,
} from '../src/mac';
import type { RelayMacKeys } from '../src/mac';
import { capabilityHash, credentialVerifier, lookupCapability, registerDevice } from '../src/registry';
import type { RegisterDeviceOptions } from '../src/registry';
import type { Env, NavReplyPayload } from '../src/types';

export const relayEnv = env as unknown as Env;
export const TEST_CAPABILITY = 'cap_AAAAAAAAAAAAAAAAAAAAAA';
const encoder = new TextEncoder();

export function makeToken32(fillByte: number): string {
  return base64UrlEncode(new Uint8Array(32).fill(fillByte));
}

export interface MessageQueue {
  next(timeoutMs?: number): Promise<string>;
  waitForClose(timeoutMs?: number): Promise<{ code: number; reason: string }>;
  isClosed(): boolean;
}

export function createMessageQueue(socket: WebSocket): MessageQueue {
  const queued: string[] = [];
  const waiters: ((message: string) => void)[] = [];
  let closedInfo: { code: number; reason: string } | null = null;
  const closeWaiters: ((info: { code: number; reason: string }) => void)[] = [];

  socket.addEventListener('message', (event: MessageEvent) => {
    const text =
      typeof event.data === 'string' ? event.data : new TextDecoder().decode(event.data);
    const waiter = waiters.shift();
    if (waiter !== undefined) waiter(text);
    else queued.push(text);
  });

  socket.addEventListener('close', (event: CloseEvent) => {
    closedInfo = { code: event.code, reason: event.reason };
    while (closeWaiters.length > 0) {
      const waiter = closeWaiters.shift();
      waiter?.(closedInfo);
    }
  });

  return {
    next(timeoutMs = 3000): Promise<string> {
      const message = queued.shift();
      if (message !== undefined) return Promise.resolve(message);
      return new Promise<string>((resolve, reject) => {
        const timer = setTimeout(() => {
          reject(new Error(`Timed out waiting for WebSocket message after ${timeoutMs}ms`));
        }, timeoutMs);
        waiters.push((msg) => {
          clearTimeout(timer);
          resolve(msg);
        });
      });
    },
    waitForClose(timeoutMs = 3000): Promise<{ code: number; reason: string }> {
      if (closedInfo !== null) return Promise.resolve(closedInfo);
      return new Promise<{ code: number; reason: string }>((resolve, reject) => {
        const timer = setTimeout(() => {
          reject(new Error(`Timed out waiting for WebSocket close after ${timeoutMs}ms`));
        }, timeoutMs);
        closeWaiters.push((info) => {
          clearTimeout(timer);
          resolve(info);
        });
      });
    },
    isClosed(): boolean {
      return closedInfo !== null;
    },
  };
}

export async function waitForCapability(hash: string): Promise<void> {
  for (let attempt = 0; attempt < 100; attempt += 1) {
    if ((await lookupCapability(relayEnv, hash)) !== null) return;
    await new Promise((resolve) => setTimeout(resolve, 15));
  }
  throw new Error('The capability was never registered');
}

export interface ConnectedDevice {
  ws: WebSocket;
  deviceId: string;
  sessionId: string;
  credential: string;
  nonce: string;
  keys: RelayMacKeys;
  messages: MessageQueue;
  nextPhoneSeq(): number;
  sendSigned(payloadObj: unknown): Promise<void>;
  sendRaw(text: string): void;
  sendNavReply(
    correlationId: string,
    payload?: NavReplyPayload,
    overrides?: Record<string, unknown>,
  ): Promise<number>;
  registerCapability(capability?: string, expiresAt?: number): Promise<string>;
}

export async function connectDevice(opts: {
  deviceId?: string;
  credential?: string;
  nonce?: string;
  register?: boolean;
  registerOptions?: RegisterDeviceOptions;
  fetcher?: (input: RequestInfo | URL, init?: RequestInit) => Promise<Response>;
} = {}): Promise<ConnectedDevice> {
  const deviceId = opts.deviceId ?? `dev_${crypto.randomUUID().replace(/-/g, '').slice(0, 12)}`;
  const credential = opts.credential ?? makeToken32(7);
  const nonce = opts.nonce ?? makeToken32(8);

  if (opts.register !== false) {
    await registerDevice(
      relayEnv,
      await credentialVerifier(credential),
      deviceId,
      opts.registerOptions,
    );
  }

  const doFetch = opts.fetcher ?? ((input, init) => SELF.fetch(input, init));
  const upgrade = await doFetch('https://relay.example/gitana/device/v1/connect', {
    headers: {
      Upgrade: 'websocket',
      Authorization: `Bearer ${credential}`,
      'Gitana-Device-Nonce': nonce,
    },
  });
  expect(upgrade.status).toBe(101);
  const ws = upgrade.webSocket;
  expect(ws).not.toBeNull();
  const socket = ws!;

  const messages = createMessageQueue(socket);
  socket.accept();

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
    base64UrlDecode(nonce)!,
    base64UrlDecode(hello.payload.relay_nonce)!,
    deviceId,
    hello.session_id,
  );
  expect(await verifyMacWire(helloText, keys.relayToPhone)).toBe(true);

  let phoneSeq = 0;

  return {
    ws: socket,
    deviceId,
    sessionId: hello.session_id,
    credential,
    nonce,
    keys,
    messages,
    nextPhoneSeq(): number {
      phoneSeq += 1;
      return phoneSeq;
    },
    async sendSigned(payloadObj: unknown): Promise<void> {
      const json = typeof payloadObj === 'string' ? payloadObj : JSON.stringify(payloadObj);
      const tag = await computeMac(keys.phoneToRelay, encoder.encode(json));
      socket.send(buildMacWire(tag, json));
    },
    sendRaw(text: string): void {
      socket.send(text);
    },
    async sendNavReply(
      correlationId: string,
      payload: NavReplyPayload = { http_status: 200, body: 'STATE ACTIVE\n' },
      overrides: Record<string, unknown> = {},
    ): Promise<number> {
      const seq = typeof overrides['seq'] === 'number' ? overrides['seq'] : ++phoneSeq;
      const now = Date.now();
      const envelope = {
        relay_version: '1.0',
        type: 'nav_reply',
        device_id: deviceId,
        session_id: hello.session_id,
        seq,
        correlation_id: correlationId,
        issued_at: new Date(now).toISOString(),
        expires_at: new Date(now + 300_000).toISOString(),
        payload,
        ...overrides,
      };
      const json = JSON.stringify(envelope);
      const tag = await computeMac(keys.phoneToRelay, encoder.encode(json));
      socket.send(buildMacWire(tag, json));
      return seq;
    },
    async registerCapability(
      capability: string = TEST_CAPABILITY,
      expiresAt: number = Date.now() + 600_000,
    ): Promise<string> {
      const hash = await capabilityHash(capability);
      const control = JSON.stringify({
        kind: 'capability_register',
        hash,
        expires_at: expiresAt,
      });
      const tag = await computeMac(keys.phoneToRelay, encoder.encode(control));
      socket.send(buildMacWire(tag, control));
      await waitForCapability(hash);
      return hash;
    },
  };
}

/** Asserts that [body] matches the canonical error schema from `src/errors.ts`. */
export function assertCanonicalErrorBody(body: unknown, expectedCode: RelayErrorCode): void {
  expect(typeof body).toBe('object');
  expect(body).not.toBeNull();
  const outerKeys = Object.keys(body as Record<string, unknown>);
  expect(outerKeys).toEqual(['error']);

  const err = (body as { error: Record<string, unknown> }).error;
  expect(typeof err).toBe('object');
  expect(err).not.toBeNull();
  expect(Object.keys(err).sort()).toEqual([
    'category',
    'code',
    'execution_state',
    'http_status',
    'message',
    'phone_error_code',
    'retryable',
  ]);

  const spec = relayErrorSpec(expectedCode);
  expect(err['code']).toBe(expectedCode);
  expect(err['category']).toBe(spec.category);
  expect(err['http_status']).toBe(spec.httpStatus);
  expect(err['retryable']).toBe(spec.retryable);
  expect(err['execution_state']).toBe(spec.executionState);
  expect(err['phone_error_code']).toBe(spec.phoneCode);
  expect(typeof err['message']).toBe('string');
  expect((err['message'] as string).length).toBeGreaterThan(0);
}
