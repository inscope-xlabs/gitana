import { runDurableObjectAlarm, runInDurableObject, SELF } from 'cloudflare:test';
import { afterEach, describe, expect, it } from 'vitest';

import { LIMITS, NAV_REPLY_TIMEOUT_MS, ROUTES } from '../src/limits';
import { splitMacWire } from '../src/mac';
import { resetEdgeRateLimit } from '../src/rate-limit';
import { assertCanonicalErrorBody, connectDevice, makeToken32, relayEnv } from './helpers';

const TIMEOUT_MS = NAV_REPLY_TIMEOUT_MS;

describe('E1 — Durable Object timeout', () => {
  afterEach(() => {
    resetEdgeRateLimit();
  });

  it('test timeout constant equals the value exported by src/limits.ts', () => {
    expect(TIMEOUT_MS).toBe(NAV_REPLY_TIMEOUT_MS);
    expect(TIMEOUT_MS).toBe(LIMITS.NAV_REPLY_TIMEOUT_SECONDS * 1000);
    expect(TIMEOUT_MS).toBeGreaterThan(0);
  });

  it('pending delivery times out after configured TIMEOUT_MS and returns contract error (not 500)', async () => {
    const dev = await connectDevice({ deviceId: 'dev_timeout_1' });
    const cap = 'cap_TIMEOUT000000000000001';
    await dev.registerCapability(cap);

    const beforeStart = Date.now();
    const navPromise = SELF.fetch(
      `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
    );
    await dev.messages.next();
    const afterSent = Date.now();

    const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(dev.deviceId));
    await runInDurableObject(stub, async (_instance, state) => {
      const alarm = await state.storage.getAlarm();
      expect(alarm).not.toBeNull();
      expect(alarm!).toBeGreaterThanOrEqual(beforeStart + TIMEOUT_MS);
      expect(alarm!).toBeLessThanOrEqual(afterSent + TIMEOUT_MS + 100);
    });

    expect(await runDurableObjectAlarm(stub)).toBe(true);

    const res = await navPromise;
    expect(res.status).toBe(504);
    expect(res.headers.get('cache-control')).toBe('no-store');
    assertCanonicalErrorBody(await res.json(), 'OUTCOME_UNKNOWN');
    dev.ws.close(1000, 'done');
  });

  it('timeout clears pending delivery state, leaves socket open, and subsequent valid delivery succeeds', async () => {
    const dev = await connectDevice({ deviceId: 'dev_timeout_recover' });
    const cap = 'cap_TIMEOUT000000000000002';
    await dev.registerCapability(cap);

    const nav1 = SELF.fetch(
      `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
    );
    await dev.messages.next();

    const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(dev.deviceId));
    expect(await runDurableObjectAlarm(stub)).toBe(true);
    const res1 = await nav1;
    expect(res1.status).toBe(504);
    expect(dev.messages.isClosed()).toBe(false);

    // Assert no in-flight remains
    await runInDurableObject(stub, async (instance) => {
      expect((instance as unknown as { pending: unknown }).pending).toBeNull();
    });

    // Subsequent valid delivery succeeds on the same WebSocket
    const nav2 = SELF.fetch(
      `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=2`,
    );
    const cmd2 = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
      correlation_id: string;
    };
    await dev.sendNavReply(cmd2.correlation_id, { http_status: 200, body: 'AFTER_TIMEOUT_OK\n' });
    const res2 = await nav2;
    expect(res2.status).toBe(200);
    expect(await res2.text()).toBe('AFTER_TIMEOUT_OK\n');
    dev.ws.close(1000, 'done');
  });

  it('two timeouts in a row do not corrupt DO state, close socket, or double-increment seq', async () => {
    const dev = await connectDevice({ deviceId: 'dev_timeout_twice' });
    const cap = 'cap_TIMEOUT000000000000003';
    await dev.registerCapability(cap);

    const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(dev.deviceId));
    let seqBefore = 0;
    await runInDurableObject(stub, async (_instance, state) => {
      seqBefore = (await state.storage.get<number>('seq')) ?? 0;
    });

    // First timeout
    const nav1 = SELF.fetch(
      `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
    );
    const cmd1 = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as { seq: number };
    expect(cmd1.seq).toBe(seqBefore + 1);
    expect(await runDurableObjectAlarm(stub)).toBe(true);
    expect((await nav1).status).toBe(504);

    // Second timeout
    const nav2 = SELF.fetch(
      `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=2`,
    );
    const cmd2 = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as { seq: number };
    expect(cmd2.seq).toBe(seqBefore + 2);
    expect(await runDurableObjectAlarm(stub)).toBe(true);
    expect((await nav2).status).toBe(504);

    // Socket was NOT closed by timeouts, and seq only incremented once per command
    expect(dev.messages.isClosed()).toBe(false);
    await runInDurableObject(stub, async (_instance, state) => {
      expect(await state.storage.get<number>('seq')).toBe(seqBefore + 2);
      expect(await state.storage.get<number>('last_device_seq')).toBe(-1);
    });

    // Third valid delivery still succeeds
    const nav3 = SELF.fetch(
      `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=3`,
    );
    const cmd3 = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
      correlation_id: string;
      seq: number;
    };
    expect(cmd3.seq).toBe(seqBefore + 3);
    await dev.sendNavReply(cmd3.correlation_id, { http_status: 200, body: 'THIRD_OK\n' });
    expect((await nav3).status).toBe(200);
    dev.ws.close(1000, 'done');
  });

  it('timeout while phone reconnects causes no cross-session leak', async () => {
    const cred = makeToken32(51);
    const deviceId = 'dev_timeout_reconn';
    const dev1 = await connectDevice({ deviceId, credential: cred, nonce: makeToken32(52) });
    const cap = 'cap_TIMEOUTRECONN000000001';
    await dev1.registerCapability(cap);

    const nav1 = SELF.fetch(
      `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
    );
    await dev1.messages.next();

    // Reconnect before the alarm fires; the old delivery must fail with 504 and clear its alarm
    const dev2 = await connectDevice({
      deviceId,
      credential: cred,
      nonce: makeToken32(53),
      register: false,
    });
    expect((await nav1).status).toBe(504);

    const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(deviceId));
    expect(await runDurableObjectAlarm(stub)).toBe(false);

    // Fresh delivery on dev2 schedules a new alarm and succeeds cleanly
    const nav2 = SELF.fetch(
      `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=2`,
    );
    const cmd2 = JSON.parse(splitMacWire(await dev2.messages.next())!.envelopeJson) as {
      correlation_id: string;
    };
    await runInDurableObject(stub, async (_instance, state) => {
      expect(await state.storage.getAlarm()).not.toBeNull();
    });
    await dev2.sendNavReply(cmd2.correlation_id, { http_status: 200, body: 'NO_LEAK_OK\n' });
    const res2 = await nav2;
    expect(res2.status).toBe(200);
    expect(await res2.text()).toBe('NO_LEAK_OK\n');
    await runInDurableObject(stub, async (_instance, state) => {
      expect(await state.storage.getAlarm()).toBeNull();
    });
    dev2.ws.close(1000, 'done');
  });
});
