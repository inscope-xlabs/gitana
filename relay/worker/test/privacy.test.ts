import { runInDurableObject, SELF } from 'cloudflare:test';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { ALLOWED_DO_STORAGE_KEYS } from '../src/device-session';
import { ROUTES } from '../src/limits';
import { logSink } from '../src/logger';
import { base64UrlEncode, splitMacWire } from '../src/mac';
import { resetEdgeRateLimit } from '../src/rate-limit';
import { capabilityHash } from '../src/registry';
import { connectDevice, makeToken32, relayEnv } from './helpers';

afterEach(() => {
  resetEdgeRateLimit();
  vi.restoreAllMocks();
});

describe('E1 — Privacy: logs and persistence', () => {
  describe('log capture — forbidden content', () => {
    it('logs only metadata across full round trip and error paths; zero secrets, queries, paths, or bodies appear', async () => {
      const captured: string[] = [];
      const spy = vi.spyOn(logSink, 'write').mockImplementation((entry) => {
        captured.push(JSON.stringify(entry));
      });

      const cred = makeToken32(81);
      const nonce = makeToken32(82);
      const deviceId = 'dev_privacy_logs';
      const cap = 'cap_PRIVACYLOGS00000000001';
      const secretPath = 'src/top-secret/repo-file.kt';
      const secretBody = 'SENSITIVE_REQUEST_BODY_VALUE_XYZ';
      const secretReply = 'SENSITIVE_REPLY_PANEL_CONTENT_ABC';

      const dev = await connectDevice({ deviceId, credential: cred, nonce });
      await dev.registerCapability(cap);

      const query = `?t=${cap}&cmd=set&field=${encodeURIComponent(secretPath)}&value=${secretBody}&seq=1`;
      const navPromise = SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}${query}`);
      const cmd = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: secretReply });
      const navRes = await navPromise;
      expect(navRes.status).toBe(200);

      // Also trigger auth failure & form failure & health check
      await SELF.fetch(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
        headers: {
          Upgrade: 'websocket',
          Authorization: `Bearer ${makeToken32(83)}`,
          'Gitana-Device-Nonce': makeToken32(84),
        },
      });
      await SELF.fetch(`https://relay.example${ROUTES.NAVIGATION}?t=bad&extra=${secretBody}`);
      await SELF.fetch(`https://relay.example${ROUTES.HEALTH}`);

      expect(spy).toHaveBeenCalled();
      const allLogs = captured.join('\n');

      // Verify none of the forbidden strings appear in any log entry
      expect(allLogs).not.toContain(query);
      expect(allLogs).not.toContain('cmd=');
      expect(allLogs).not.toContain(cap);
      expect(allLogs).not.toContain('cap_');
      expect(allLogs).not.toContain(cred);
      expect(allLogs).not.toContain(makeToken32(83));
      expect(allLogs).not.toContain(nonce);
      expect(allLogs).not.toContain(makeToken32(84));
      expect(allLogs).not.toContain(base64UrlEncode(dev.keys.phoneToRelay));
      expect(allLogs).not.toContain(base64UrlEncode(dev.keys.relayToPhone));
      expect(allLogs).not.toContain(secretPath);
      expect(allLogs).not.toContain('repo-file.kt');
      expect(allLogs).not.toContain(secretBody);
      expect(allLogs).not.toContain(secretReply);

      dev.ws.close(1000, 'done');
    });
  });

  describe('persistence — DO storage', () => {
    it('DO storage key set matches allow-list and contains no capability, credential, nonce, MAC key, query, path, or bodies', async () => {
      const cred = makeToken32(85);
      const nonce = makeToken32(86);
      const deviceId = 'dev_privacy_do_storage';
      const cap = 'cap_PRIVACYDOSTORE00000001';
      const secretPath = 'private/docs/secret.md';
      const secretValue = 'SECRET_DO_REQUEST_DATA';
      const secretReply = 'SECRET_DO_REPLY_DATA';

      const dev = await connectDevice({ deviceId, credential: cred, nonce });
      await dev.registerCapability(cap);

      const navPromise = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=set&field=${encodeURIComponent(secretPath)}&value=${secretValue}&seq=1`,
      );
      const cmd = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: secretReply });
      expect((await navPromise).status).toBe(200);

      const stub = relayEnv.DEVICE_SESSION.get(relayEnv.DEVICE_SESSION.idFromName(deviceId));
      await runInDurableObject(stub, async (_instance, state) => {
        const entries = await state.storage.list();
        const keys = [...entries.keys()];
        expect(keys.length).toBeGreaterThan(0);
        for (const key of keys) {
          expect(ALLOWED_DO_STORAGE_KEYS as readonly string[]).toContain(key);
        }

        const serialized = JSON.stringify(Object.fromEntries(entries));
        expect(serialized).not.toContain(cap);
        expect(serialized).not.toContain(cred);
        expect(serialized).not.toContain(nonce);
        expect(serialized).not.toContain(base64UrlEncode(dev.keys.phoneToRelay));
        expect(serialized).not.toContain(base64UrlEncode(dev.keys.relayToPhone));
        expect(serialized).not.toContain(secretValue);
        expect(serialized).not.toContain(secretReply);
        expect(serialized).not.toContain('cmd=');
        expect(serialized).not.toContain(secretPath);
      });

      dev.ws.close(1000, 'done');
    });
  });

  describe('persistence — KV (registry)', () => {
    it('capability and device registries store only hashes/metadata (no plaintext capability, credential, query, or body)', async () => {
      const cred = makeToken32(87);
      const nonce = makeToken32(88);
      const deviceId = 'dev_privacy_kv';
      const cap = 'cap_PRIVACYKVSTORE00000001';
      const expectedCapHash = await capabilityHash(cap);

      const dev = await connectDevice({ deviceId, credential: cred, nonce });
      await dev.registerCapability(cap);

      const capList = await relayEnv.CAPABILITY_REGISTRY.list();
      expect(capList.keys.some((k) => k.name === `cap:${expectedCapHash}`)).toBe(true);
      for (const key of capList.keys) {
        expect(key.name).toMatch(/^cap:[A-Za-z0-9_-]{43}$/);
        expect(key.name).not.toContain(cap);
        const val = await relayEnv.CAPABILITY_REGISTRY.get(key.name);
        expect(val).not.toBeNull();
        expect(val!).not.toContain(cap);
        expect(val!).not.toContain(cred);
        const parsed = JSON.parse(val!) as Record<string, unknown>;
        expect(Object.keys(parsed).sort()).toEqual(['deviceId', 'expiresAt']);
      }

      const devList = await relayEnv.DEVICE_REGISTRY.list();
      expect(devList.keys.length).toBeGreaterThan(0);
      for (const key of devList.keys) {
        expect(key.name).toMatch(/^dev:[A-Za-z0-9_-]{43}$/);
        expect(key.name).not.toContain(cred);
        const val = await relayEnv.DEVICE_REGISTRY.get(key.name);
        expect(val).not.toBeNull();
        expect(val!).not.toContain(cred);
      }

      dev.ws.close(1000, 'done');
    });
  });

  describe('response surface — no echo', () => {
    it('no success or error response echoes capability, Authorization header, or nonce', async () => {
      const cred = makeToken32(89);
      const nonce = makeToken32(90);
      const deviceId = 'dev_privacy_no_echo';
      const cap = 'cap_PRIVACYNOECHO000000001';

      const dev = await connectDevice({ deviceId, credential: cred, nonce });
      await dev.registerCapability(cap);

      // Success navigation
      const navPromise = SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${cap}&cmd=status&seq=1`,
      );
      const cmd = JSON.parse(splitMacWire(await dev.messages.next())!.envelopeJson) as {
        correlation_id: string;
      };
      await dev.sendNavReply(cmd.correlation_id, { http_status: 200, body: 'STATE ACTIVE\n' });
      const navOk = await navPromise;
      const navOkText = await navOk.text();
      expect(navOkText).not.toContain(cap);
      expect(navOkText).not.toContain(cred);
      expect(navOkText).not.toContain(nonce);

      // Unknown capability error
      const unknownCap = 'cap_UNKNOWNPRIVACY00000001';
      const navErr = await SELF.fetch(
        `https://relay.example${ROUTES.NAVIGATION}?t=${unknownCap}&cmd=status&seq=1`,
      );
      expect(await navErr.text()).not.toContain(unknownCap);

      // Auth failure error
      const authErr = await SELF.fetch(`https://relay.example${ROUTES.DEVICE_CONNECT}`, {
        headers: {
          Upgrade: 'websocket',
          Authorization: `Bearer ${cred}`,
          'Gitana-Device-Nonce': 'bad-nonce',
        },
      });
      const authErrText = await authErr.text();
      expect(authErrText).not.toContain(cred);
      expect(authErrText).not.toContain('bad-nonce');

      dev.ws.close(1000, 'done');
    });
  });

  describe('health surface', () => {
    it('/health reveals no device IDs, account identifiers, credential prefixes, or counts', async () => {
      const res = await SELF.fetch(`https://relay.example${ROUTES.HEALTH}`);
      expect(res.status).toBe(200);
      const text = await res.text();
      expect(JSON.parse(text)).toEqual({ status: 'ok' });
      expect(text).not.toMatch(/dev_|sess_|cap_|account|count|devices/i);
    });
  });
});
