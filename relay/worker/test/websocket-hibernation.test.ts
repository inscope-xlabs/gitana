import { evictDurableObject, runInDurableObject, SELF } from 'cloudflare:test';
import { afterEach, describe, expect, it } from 'vitest';

import { ALLOWED_DO_STORAGE_KEYS } from '../src/device-session';
import { ROUTES } from '../src/limits';
import { splitMacWire } from '../src/mac';
import { resetEdgeRateLimit } from '../src/rate-limit';
import { assertCanonicalErrorBody, connectDevice, makeToken32, relayEnv } from './helpers';

afterEach(() => {
  resetEdgeRateLimit();
});

describe('E1 — WebSocket hibernation and eviction', () => {
  describe('eviction / restart', () => {
    it('eviction preserves only permitted session/sequence metadata and no in-flight or raw payloads', async () => {
      const deviceId = 'dev_hib_evict_1';
      const dev = await connectDevice({ deviceId });
      const cap = 'cap_HIBEVICT00000000000001';
      await dev.registerCapability(cap);

      // Perform a normal delivery to advance sequence numbers
      const nav1 = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=set&field=content&value=TOP_SECRET_FRAME_PAYLOAD&seq=1`,
      );
      const cmd1 = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await dev.sendNavReply(cmd1.correlation_id, {
        http_status: 200,
        body: 'SECRET_REPLY_PAYLOAD',
      });
      expect((await nav1).status).toBe(200);

      const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(deviceId));
      await evictDurableObject(stub);

      await runInDurableObject(stub, async (instance, state) => {
        expect((instance as unknown as { pending: unknown }).pending).toBeNull();
        const entries = await state.storage.list();
        const keys = [...entries.keys()];
        for (const k of keys) {
          expect(ALLOWED_DO_STORAGE_KEYS as readonly string[]).toContain(k);
        }
        const serialized = JSON.stringify(Object.fromEntries(entries));
        expect(serialized).not.toContain('TOP_SECRET_FRAME_PAYLOAD');
        expect(serialized).not.toContain('SECRET_REPLY_PAYLOAD');
        expect(serialized).not.toContain(cap);
      });

      dev.ws.close(1000, 'done');
    });

    it('after eviction, reconnect with current session succeeds and stale-session frame is rejected', async () => {
      const cred = makeToken32(61);
      const deviceId = 'dev_hib_reconn';
      const dev1 = await connectDevice({ deviceId, credential: cred, nonce: makeToken32(62) });
      const oldSessionId = dev1.sessionId;
      dev1.ws.close(1000, 'before_evict');
      await dev1.messages.waitForClose();

      const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(deviceId));
      await evictDurableObject(stub);

      const dev2 = await connectDevice({
        deviceId,
        credential: cred,
        nonce: makeToken32(63),
        register: false,
      });
      const cap = 'cap_HIBRECONN0000000000001';
      await dev2.registerCapability(cap);

      const nav = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      const cmd = JSON.parse(splitMacWire(await dev2.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };

      // Stale session frame rejected
      await dev2.sendNavReply(
        cmd.correlation_id,
        { http_status: 200, body: 'STALE' },
        { session_id: oldSessionId, seq: 1 },
      );

      // Current session frame succeeds
      await dev2.sendNavReply(
        cmd.correlation_id,
        { http_status: 200, body: 'CURRENT_SESSION_OK' },
        { seq: 1 },
      );
      const res = await nav;
      expect(res.status).toBe(200);
      expect(await res.text()).toBe('CURRENT_SESSION_OK');
      dev2.ws.close(1000, 'done');
    });
  });

  describe('hibernation wake-up', () => {
    it('waking DO with prior hibernated socket permits a fresh valid delivery', async () => {
      const deviceId = 'dev_hib_wake_1';
      const dev = await connectDevice({ deviceId });
      const cap = 'cap_HIBWAKE000000000000001';
      await dev.registerCapability(cap);

      const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(deviceId));
      // Evict DO while keeping WebSocket hibernated
      await evictDurableObject(stub, { webSockets: 'hibernate' });

      // Wake DO via navigation request using the hibernated socket
      const nav = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      const cmd = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await dev.sendNavReply(cmd.correlation_id, {
        http_status: 200,
        body: 'HIBERNATED_WAKE_OK',
      });
      const res = await nav;
      expect(res.status).toBe(200);
      expect(await res.text()).toBe('HIBERNATED_WAKE_OK');
      dev.ws.close(1000, 'done');
    });

    it('waking DO rejects frames tagged with pre-hibernation stale session', async () => {
      const cred = makeToken32(64);
      const deviceId = 'dev_hib_stale_wake';
      const dev1 = await connectDevice({ deviceId, credential: cred, nonce: makeToken32(65) });
      const staleSessionId = dev1.sessionId;
      dev1.ws.close(1000, 'old');
      await dev1.messages.waitForClose();

      const dev2 = await connectDevice({
        deviceId,
        credential: cred,
        nonce: makeToken32(66),
        register: false,
      });
      const cap = 'cap_HIBSTALEWAKE0000000001';
      await dev2.registerCapability(cap);

      const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(deviceId));
      await evictDurableObject(stub, { webSockets: 'hibernate' });

      const nav = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      const cmd = JSON.parse(splitMacWire(await dev2.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };

      await dev2.sendNavReply(
        cmd.correlation_id,
        { http_status: 200, body: 'SHOULD_NOT_DELIVER' },
        { session_id: staleSessionId, seq: 1 },
      );

      await dev2.sendNavReply(
        cmd.correlation_id,
        { http_status: 200, body: 'VALID_AFTER_STALE' },
        { seq: 1 },
      );
      const res = await nav;
      expect(res.status).toBe(200);
      expect(await res.text()).toBe('VALID_AFTER_STALE');
      dev2.ws.close(1000, 'done');
    });

    it('waking DO rejects replayed sequence from pre-hibernation window', async () => {
      const deviceId = 'dev_hib_replay_wake';
      const dev = await connectDevice({ deviceId });
      const cap = 'cap_HIBREPLAYWAKE000000001';
      await dev.registerCapability(cap);

      // Consume seq=1 and seq=2 before hibernation
      for (const s of [1, 2]) {
        const nav = SELF.fetch(
          `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=${s}`,
        );
        const cmd = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
          correlation_id: string;
        };
        await dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: `OK_${s}` }, { seq: s });
        expect((await nav).status).toBe(200);
      }

      const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(deviceId));
      await evictDurableObject(stub, { webSockets: 'hibernate' });

      // Send older seq=1 after wake -> must be refused (4401)
      const now = Date.now();
      await dev.sendSigned({
        relay_version: '1.0',
        type: 'pong',
        device_id: dev.deviceId,
        session_id: dev.sessionId,
        seq: 1,
        issued_at: new Date(now).toISOString(),
        expires_at: new Date(now + 60_000).toISOString(),
      });
      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
    });
  });

  describe('stale socket', () => {
    it('socket closed before eviction/hibernation is not treated as live on wake and returns DEVICE_OFFLINE', async () => {
      const deviceId = 'dev_hib_closed_socket';
      const dev = await connectDevice({ deviceId });
      const cap = 'cap_HIBCLOSEDSOCK000000001';
      await dev.registerCapability(cap);

      dev.ws.close(1000, 'going offline');
      await dev.messages.waitForClose();

      const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(deviceId));
      await evictDurableObject(stub, { webSockets: 'hibernate' });

      const res = await SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      expect(res.status).toBe(503);
      assertCanonicalErrorBody(await res.json(), 'DEVICE_OFFLINE');
    });

    it('a new socket after wake supersedes the stale one (no dual-active)', async () => {
      const cred = makeToken32(67);
      const deviceId = 'dev_hib_supersede';
      const dev1 = await connectDevice({ deviceId, credential: cred, nonce: makeToken32(68) });
      const cap = 'cap_HIBSUPERSEDE0000000001';
      await dev1.registerCapability(cap);

      const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(deviceId));
      await evictDurableObject(stub, { webSockets: 'hibernate' });

      const dev2 = await connectDevice({
        deviceId,
        credential: cred,
        nonce: makeToken32(69),
        register: false,
      });

      const oldClosed = await dev1.messages.waitForClose();
      expect(oldClosed.code).toBe(4000);

      await runInDurableObject(stub, async (_instance, state) => {
        const openSockets = state.getWebSockets().filter((s) => s.readyState === WebSocket.OPEN);
        expect(openSockets.length).toBe(1);
      });

      const nav = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      const cmd = JSON.parse(splitMacWire(await dev2.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await dev2.sendNavReply(cmd.correlation_id, { http_status: 200, body: 'SINGLE_ACTIVE_OK' });
      const res = await nav;
      expect(res.status).toBe(200);
      expect(await res.text()).toBe('SINGLE_ACTIVE_OK');
      dev2.ws.close(1000, 'done');
    });
  });

  describe('storage invariants', () => {
    it('DO storage contains only allowed keys and no content, query, capability, credential, or MAC keys', async () => {
      const cred = makeToken32(70);
      const nonce = makeToken32(71);
      const deviceId = 'dev_hib_invariants';
      const dev = await connectDevice({ deviceId, credential: cred, nonce });
      const cap = 'cap_HIBINVARIANTS000000001';
      await dev.registerCapability(cap);

      const nav = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=set&field=src/secret.ts&value=PRIVATE_DATA&seq=1`,
      );
      const cmd = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: 'PRIVATE_REPLY' });
      expect((await nav).status).toBe(200);

      const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(deviceId));
      await evictDurableObject(stub, { webSockets: 'hibernate' });

      await runInDurableObject(stub, async (_instance, state) => {
        const entries = await state.storage.list();
        for (const key of entries.keys()) {
          expect(ALLOWED_DO_STORAGE_KEYS as readonly string[]).toContain(key);
        }
        const dumped = JSON.stringify(Object.fromEntries(entries));
        expect(dumped).not.toContain(cap);
        expect(dumped).not.toContain(cred);
        expect(dumped).not.toContain(nonce);
        expect(dumped).not.toContain('src/secret.ts');
        expect(dumped).not.toContain('PRIVATE_DATA');
        expect(dumped).not.toContain('PRIVATE_REPLY');
      });

      dev.ws.close(1000, 'done');
    });
  });
});
