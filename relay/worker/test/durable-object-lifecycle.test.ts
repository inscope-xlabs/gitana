import { runInDurableObject, SELF } from 'cloudflare:test';
import { afterEach, describe, expect, it, vi } from 'vitest';

import type { DeviceSession } from '../src/device-session';
import { LIMITS, ROUTES } from '../src/limits';
import { buildMacWire, computeMac, splitMacWire } from '../src/mac';
import { resetEdgeRateLimit } from '../src/rate-limit';
import { lookupCapability } from '../src/registry';
import {
  assertCanonicalErrorBody,
  connectDevice,
  makeToken32,
  relayEnv,
} from './helpers';

const encoder = new TextEncoder();

afterEach(() => {
  resetEdgeRateLimit();
  vi.useRealTimers();
});

describe('E1 — Durable Object lifecycle', () => {
  describe('one-in-flight enforcement', () => {
    it('second nav_command while first is pending returns RATE_LIMITED (contract one-in-flight error)', async () => {
      const dev = await connectDevice({ deviceId: 'dev_inflight_1' });
      const cap = 'cap_INFLIGHT00000000000001';
      await dev.registerCapability(cap);

      const firstPromise = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      const firstWire = splitMacWire(await dev.messages.next());
      const firstCmd = JSON.parse(firstWire!.envelopeJson) as { correlation_id: string };

      const secondRes = await SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=2`,
      );
      expect(secondRes.status).toBe(429);
      expect(secondRes.headers.get('retry-after')).not.toBeNull();
      assertCanonicalErrorBody(await secondRes.json(), 'RATE_LIMITED');

      await dev.sendNavReply(firstCmd.correlation_id, { http_status: 200, body: 'STATE ACTIVE\n' });
      const firstRes = await firstPromise;
      expect(firstRes.status).toBe(200);
      dev.ws.close(1000, 'done');
    });

    it('after first completes, second is delivered', async () => {
      const dev = await connectDevice({ deviceId: 'dev_inflight_seq' });
      const cap = 'cap_INFLIGHT00000000000002';
      await dev.registerCapability(cap);

      for (const n of [1, 2]) {
        const nav = SELF.fetch(
          `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=${n}`,
        );
        const wire = splitMacWire(await dev.messages.next());
        const cmd = JSON.parse(wire!.envelopeJson) as { correlation_id: string };
        await dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: `REPLY ${n}\n` });
        const res = await nav;
        expect(res.status).toBe(200);
        expect(await res.text()).toBe(`REPLY ${n}\n`);
      }
      dev.ws.close(1000, 'done');
    });

    it('after first errors (4xx reply), second is delivered', async () => {
      const dev = await connectDevice({ deviceId: 'dev_inflight_err' });
      const cap = 'cap_INFLIGHT00000000000003';
      await dev.registerCapability(cap);

      const firstNav = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      const firstWire = splitMacWire(await dev.messages.next());
      const firstCmd = JSON.parse(firstWire!.envelopeJson) as { correlation_id: string };
      await dev.sendNavReply(firstCmd.correlation_id, {
        http_status: 400,
        body: 'ERROR bad command\n',
        error_code: 'VALIDATION_FAILED',
      });
      const firstRes = await firstNav;
      expect(firstRes.status).toBe(400);

      const secondNav = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=2`,
      );
      const secondWire = splitMacWire(await dev.messages.next());
      const secondCmd = JSON.parse(secondWire!.envelopeJson) as { correlation_id: string };
      await dev.sendNavReply(secondCmd.correlation_id, { http_status: 200, body: 'OK\n' });
      const secondRes = await secondNav;
      expect(secondRes.status).toBe(200);
      dev.ws.close(1000, 'done');
    });
  });

  describe('socket close during pending delivery', () => {
    it('pending delivery resolves with contract OUTCOME_UNKNOWN error on socket close', async () => {
      const dev = await connectDevice({ deviceId: 'dev_close_pending' });
      const cap = 'cap_CLOSEPENDING0000000001';
      await dev.registerCapability(cap);

      const navPromise = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      await dev.messages.next(); // command was sent to socket
      dev.ws.close(1001, 'going away');

      const res = await navPromise;
      expect(res.status).toBe(504);
      expect(res.headers.get('cache-control')).toBe('no-store');
      assertCanonicalErrorBody(await res.json(), 'OUTCOME_UNKNOWN');
    });

    it('DO pending state is cleared on socket close and later reconnect + valid frame succeeds', async () => {
      const cred = makeToken32(31);
      const deviceId = 'dev_close_reconnect';
      const dev1 = await connectDevice({ deviceId, credential: cred, nonce: makeToken32(32) });
      const cap = 'cap_CLOSERECONN00000000001';
      await dev1.registerCapability(cap);

      const nav1 = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      await dev1.messages.next();
      dev1.ws.close(1001, 'dropped');
      const res1 = await nav1;
      expect(res1.status).toBe(504);

      const dev2 = await connectDevice({
        deviceId,
        credential: cred,
        nonce: makeToken32(33),
        register: false,
      });
      const nav2 = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=2`,
      );
      const cmd2 = JSON.parse(splitMacWire(await dev2.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await dev2.sendNavReply(cmd2.correlation_id, { http_status: 200, body: 'RECOVERED\n' });
      const res2 = await nav2;
      expect(res2.status).toBe(200);
      expect(await res2.text()).toBe('RECOVERED\n');
      dev2.ws.close(1000, 'done');
    });
  });

  describe('malformed frame from phone', () => {
    it('non-JSON payload refused without invoking command path', async () => {
      const dev = await connectDevice({ deviceId: 'dev_malformed_nonjson' });
      await dev.sendSigned('not-json{{{');
      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
    });

    it('valid JSON but missing required envelope fields refused', async () => {
      const dev = await connectDevice({ deviceId: 'dev_malformed_fields' });
      await dev.sendSigned({ relay_version: '1.0', type: 'nav_reply' });
      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
    });

    it('unknown frame type refused', async () => {
      const dev = await connectDevice({ deviceId: 'dev_unknown_type' });
      const now = Date.now();
      await dev.sendSigned({
        relay_version: '1.0',
        type: 'unknown_future_frame',
        device_id: dev.deviceId,
        session_id: dev.sessionId,
        seq: 1,
        issued_at: new Date(now).toISOString(),
        expires_at: new Date(now + 60_000).toISOString(),
      });
      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
    });

    it('oversized payload (> MAX_FRAME_BYTES) refused with 4401', async () => {
      const dev = await connectDevice({ deviceId: 'dev_oversized_ws' });
      const huge = 'x'.repeat(LIMITS.MAX_FRAME_BYTES + 100);
      dev.sendRaw(huge);
      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
    });
  });

  describe('invalid MAC', () => {
    it('frame with invalid MAC is rejected before parse (does not mutate capability registry or seq)', async () => {
      const dev = await connectDevice({ deviceId: 'dev_bad_mac' });
      const unregCap = 'cap_BADMAC0000000000000001';
      const { capabilityHash } = await import('../src/registry');
      const hash = await capabilityHash(unregCap);
      const control = JSON.stringify({
        kind: 'capability_register',
        hash,
        expires_at: Date.now() + 600_000,
      });
      const wrongTag = new Uint8Array(32).fill(0xaa);
      dev.sendRaw(buildMacWire(wrongTag, control));
      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
      expect(await lookupCapability(relayEnv, hash)).toBeNull();
    });

    it('frame with missing MAC rejected', async () => {
      const dev = await connectDevice({ deviceId: 'dev_missing_mac' });
      dev.sendRaw(JSON.stringify({ kind: 'capability_register', hash: 'abc', expires_at: Date.now() + 10_000 }));
      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
    });

    it('frame with MAC computed with wrong direction key rejected', async () => {
      const dev = await connectDevice({ deviceId: 'dev_wrong_dir_mac' });
      const now = Date.now();
      const json = JSON.stringify({
        relay_version: '1.0',
        type: 'pong',
        device_id: dev.deviceId,
        session_id: dev.sessionId,
        seq: 1,
        issued_at: new Date(now).toISOString(),
        expires_at: new Date(now + 60_000).toISOString(),
      });
      // Sign with relayToPhone instead of phoneToRelay
      const wrongDirTag = await computeMac(dev.keys.relayToPhone, encoder.encode(json));
      dev.sendRaw(buildMacWire(wrongDirTag, json));
      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
    });
  });

  describe('expired frame', () => {
    it('frame whose expires_at <= now or issuedAt+maxLifetime < now is dropped and does not resolve delivery', async () => {
      const dev = await connectDevice({ deviceId: 'dev_expired_frame' });
      const cap = 'cap_EXPIREDFRAME0000000001';
      await dev.registerCapability(cap);

      const navPromise = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      const cmd = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };

      // Send an expired nav_reply (issued 60s ago, expired 10s ago -> valid 50s lifetime, already expired)
      const now = Date.now();
      await dev.sendNavReply(
        cmd.correlation_id,
        { http_status: 200, body: 'EXPIRED_REPLY' },
        {
          seq: 1,
          issued_at: new Date(now - 60_000).toISOString(),
          expires_at: new Date(now - 10_000).toISOString(),
        },
      );

      // Now send a fresh valid reply with seq 1 (expired frame must NOT have consumed seq 1)
      await dev.sendNavReply(
        cmd.correlation_id,
        { http_status: 200, body: 'FRESH_REPLY' },
        { seq: 1 },
      );
      const res = await navPromise;
      expect(res.status).toBe(200);
      expect(await res.text()).toBe('FRESH_REPLY');
      dev.ws.close(1000, 'done');
    });

    it('frame with negative lifetime refused', async () => {
      const dev = await connectDevice({ deviceId: 'dev_neg_lifetime' });
      const now = Date.now();
      await dev.sendNavReply(
        'corr-neg',
        { http_status: 200, body: 'x' },
        {
          seq: 1,
          issued_at: new Date(now).toISOString(),
          expires_at: new Date(now - 5_000).toISOString(),
        },
      );
      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
    });

    it('frame with future issuedAt beyond tolerance refused', async () => {
      const dev = await connectDevice({ deviceId: 'dev_future_issued' });
      const now = Date.now();
      const futureIssued = now + (LIMITS.CLOCK_SKEW_TOLERANCE_SECONDS + 30) * 1000;
      await dev.sendNavReply(
        'corr-future',
        { http_status: 200, body: 'x' },
        {
          seq: 1,
          issued_at: new Date(futureIssued).toISOString(),
          expires_at: new Date(futureIssued + 60_000).toISOString(),
        },
      );
      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
    });
  });

  describe('replayed frame', () => {
    it('duplicate of last-accepted sequence dropped non-fatally (no reply)', async () => {
      const dev = await connectDevice({ deviceId: 'dev_dup_seq' });
      const cap = 'cap_DUPSEQ0000000000000001';
      await dev.registerCapability(cap);

      // First valid delivery with phone seq=1
      const nav1 = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      const cmd1 = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await dev.sendNavReply(cmd1.correlation_id, { http_status: 200, body: 'FIRST\n' }, { seq: 1 });
      expect((await nav1).status).toBe(200);

      // Start second delivery and send duplicate seq=1 -> dropped non-fatally (socket stays open)
      const nav2 = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=2`,
      );
      const cmd2 = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await dev.sendNavReply(cmd2.correlation_id, { http_status: 200, body: 'DUP\n' }, { seq: 1 });

      // Socket must still be open, so seq=2 succeeds
      await dev.sendNavReply(cmd2.correlation_id, { http_status: 200, body: 'SECOND\n' }, { seq: 2 });
      const res2 = await nav2;
      expect(res2.status).toBe(200);
      expect(await res2.text()).toBe('SECOND\n');
      expect(dev.messages.isClosed()).toBe(false);
      dev.ws.close(1000, 'done');
    });

    it('older sequence outside window refused per ReplayGuard contract', async () => {
      const dev = await connectDevice({ deviceId: 'dev_older_seq' });
      const now = Date.now();
      await dev.sendSigned({
        relay_version: '1.0',
        type: 'pong',
        device_id: dev.deviceId,
        session_id: dev.sessionId,
        seq: 5,
        issued_at: new Date(now).toISOString(),
        expires_at: new Date(now + 60_000).toISOString(),
      });
      await dev.sendSigned({
        relay_version: '1.0',
        type: 'pong',
        device_id: dev.deviceId,
        session_id: dev.sessionId,
        seq: 4,
        issued_at: new Date(now).toISOString(),
        expires_at: new Date(now + 60_000).toISOString(),
      });
      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
    });

    it('gap outside window refused', async () => {
      const dev = await connectDevice({ deviceId: 'dev_gap_seq' });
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
      await dev.sendSigned({
        relay_version: '1.0',
        type: 'pong',
        device_id: dev.deviceId,
        session_id: dev.sessionId,
        seq: 1 + LIMITS.RELAY_SEQ_WINDOW + 1,
        issued_at: new Date(now).toISOString(),
        expires_at: new Date(now + 60_000).toISOString(),
      });
      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
    });
  });

  describe('reconnect and stale-session frame', () => {
    it('reconnect preserves in-flight=0 and permitted session metadata without carrying stale pending delivery', async () => {
      const cred = makeToken32(41);
      const deviceId = 'dev_reconn_clean';
      const dev1 = await connectDevice({ deviceId, credential: cred, nonce: makeToken32(42) });
      const cap = 'cap_RECONNCLEAN00000000001';
      await dev1.registerCapability(cap);

      // Start an in-flight delivery on dev1
      const staleNav = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      await dev1.messages.next();

      // Reconnect while first delivery is pending
      const dev2 = await connectDevice({
        deviceId,
        credential: cred,
        nonce: makeToken32(43),
        register: false,
      });
      const staleRes = await staleNav;
      expect(staleRes.status).toBe(504);
      expect(dev2.sessionId).not.toBe(dev1.sessionId);

      // Inspect DO storage: only permitted metadata, pending=null
      const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(deviceId));
      await runInDurableObject(stub, async (instance, state) => {
        const storedSession = await state.storage.get<string>('session_id');
        expect(storedSession).toBe(dev2.sessionId);
        expect((instance as unknown as { pending: unknown }).pending).toBeNull();
      });

      dev2.ws.close(1000, 'done');
    });

    it('frame with mismatched device ID refused', async () => {
      const dev = await connectDevice({ deviceId: 'dev_mismatch_src' });
      const now = Date.now();
      await dev.sendSigned({
        relay_version: '1.0',
        type: 'pong',
        device_id: 'dev_other_device',
        session_id: dev.sessionId,
        seq: 1,
        issued_at: new Date(now).toISOString(),
        expires_at: new Date(now + 60_000).toISOString(),
      });
      const closed = await dev.messages.waitForClose();
      expect(closed.code).toBe(4401);
    });

    it('stale-session frame rejected without clearing current live session', async () => {
      const cred = makeToken32(44);
      const deviceId = 'dev_stale_sess_frame';
      const dev1 = await connectDevice({ deviceId, credential: cred, nonce: makeToken32(45) });
      const oldSessionId = dev1.sessionId;
      dev1.ws.close(1000, 'reconnect');
      await dev1.messages.waitForClose();

      const dev2 = await connectDevice({
        deviceId,
        credential: cred,
        nonce: makeToken32(46),
        register: false,
      });
      const cap = 'cap_STALESESSION0000000001';
      await dev2.registerCapability(cap);

      const nav = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      const cmd = JSON.parse(splitMacWire(await dev2.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };

      // Send a frame tagged with the PREVIOUS session_id over dev2
      await dev2.sendNavReply(
        cmd.correlation_id,
        { http_status: 200, body: 'STALE_SHOULD_FAIL' },
        { session_id: oldSessionId, seq: 1 },
      );

      // Current live session must remain intact and accept valid frame with current sessionId
      await dev2.sendNavReply(
        cmd.correlation_id,
        { http_status: 200, body: 'LIVE_SESSION_OK' },
        { seq: 1 },
      );
      const res = await nav;
      expect(res.status).toBe(200);
      expect(await res.text()).toBe('LIVE_SESSION_OK');
      expect(dev2.messages.isClosed()).toBe(false);
      dev2.ws.close(1000, 'done');
    });
  });

  describe('concurrency (same device DO)', () => {
    it('two concurrent nav_commands: exactly one is forwarded, other refused, and DO remains usable', async () => {
      const dev = await connectDevice({ deviceId: 'dev_concurrent_1' });
      const cap = 'cap_CONCURRENT000000000001';
      await dev.registerCapability(cap);

      const p1 = SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`);
      const cmd1Wire = splitMacWire(await dev.messages.next());
      const cmd1 = JSON.parse(cmd1Wire!.envelopeJson) as { correlation_id: string };

      const p2 = SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=2`);
      const res2 = await p2;
      expect(res2.status).toBe(429);
      assertCanonicalErrorBody(await res2.json(), 'RATE_LIMITED');

      await dev.sendNavReply(cmd1.correlation_id, { http_status: 200, body: 'FIRST_OK' });
      const res1 = await p1;
      expect(res1.status).toBe(200);
      expect(await res1.text()).toBe('FIRST_OK');

      // DO remains usable after concurrent-attempt refusal
      const p3 = SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=3`);
      const cmd3 = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await dev.sendNavReply(cmd3.correlation_id, { http_status: 200, body: 'AFTER_REFUSAL_OK' });
      const res3 = await p3;
      expect(res3.status).toBe(200);
      expect(await res3.text()).toBe('AFTER_REFUSAL_OK');
      dev.ws.close(1000, 'done');
    });
  });
});
