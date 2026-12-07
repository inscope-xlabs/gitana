/**
 * The device Durable Object: one instance per device.
 *
 * It holds the device's WebSocket, assigns the session sequence number, keeps
 * one navigation delivery in flight at a time, and verifies the per-message
 * MAC (O6 draft) on every frame the phone sends.
 *
 * Phase E1 (relay service) and E2 (capability routing) of
 * `docs/x31/merged-plan.md`.
 */

import { DurableObject } from 'cloudflare:workers';

import { relayErrorResponse } from './errors';
import {
  buildNavCommand,
  buildSessionHello,
  exceedsFrameLimit,
  majorVersion,
  parseDeviceControlFrame,
  parseNavReplyPayload,
  parseRelayEnvelope,
  validateFrameTimestamps,
} from './frames';
import { HEADERS, INTERNAL_HEADERS, LIMITS, NAV_REPLY_TIMEOUT_MS } from './limits';
import { emitLog } from './logger';
import {
  base64UrlDecode,
  base64UrlEncode,
  buildMacWire,
  computeMac,
  deriveRelayMacKeys,
  splitMacWire,
  verifyMacWire,
} from './mac';
import type { RelayMacKeys } from './mac';
import { gracePreviousCapability, registerCapability, revokeCapability } from './registry';
import type {
  DeviceControlFrame,
  Env,
  NavCommandPayload,
  NavReplyPayload,
  RelayEnvelope,
} from './types';

const TEXT_ENCODER = new TextEncoder();

/** Observable seam for MAC wire verification ordering assertions in tests. */
export const macVerificationHook = {
  verify: verifyMacWire,
};

/** Metadata-only storage keys permitted in Durable Object storage. */
export const ALLOWED_DO_STORAGE_KEYS = [
  'device_id',
  'session_id',
  'last_device_seq',
  'seq',
] as const;

/** State serialized onto the hibernatable WebSocket attachment. */
interface SocketAttachment {
  socketId: string;
  deviceId: string;
  sessionId: string;
  phoneToRelayB64: string;
  relayToPhoneB64: string;
  activeCapHash?: string;
  /** The replaced capability, still routable for the retry grace window (E8, IR-008). */
  previousCapHash?: string;
}

class DeliveryTimeoutError extends Error {
  constructor() {
    super('The device did not answer the delivery');
  }
}

class DeliveryDisconnectedError extends Error {
  constructor() {
    super('The device closed the connection');
  }
}

class DeliverySendError extends Error {
  constructor() {
    super('The device socket could not be written to');
  }
}

/** A navigation delivery waiting for the phone's reply. */
interface PendingDelivery {
  correlationId: string;
  resolve: (payload: NavReplyPayload) => void;
  reject: (reason: Error) => void;
  timer: ReturnType<typeof setTimeout>;
}

/**
 * One device session.
 *
 * The Durable Object is the single serialization point for a device: every
 * state change for that device happens here.
 */
export class DeviceSession extends DurableObject<Env> {
  private keys: RelayMacKeys | null = null;
  private deviceId = '';
  private sessionId = '';
  private activeSocketId = '';
  private activeCapabilityHash: string | null = null;
  private previousCapabilityHash: string | null = null;
  private seenControlRegistrations = new Set<string>();
  private lastDeviceSeq = -1;
  private pending: PendingDelivery | null = null;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
  }

  /**
   * Handles the internal routes of the device object.
   *
   * `/connect` performs the WebSocket upgrade; `/internal/nav` delivers one
   * navigation command and waits for the phone's reply.
   */
  override async fetch(request: Request): Promise<Response> {
    try {
      const url = new URL(request.url);
      if (url.pathname === '/connect') return await this.handleConnect(request);
      if (url.pathname === '/internal/nav') return await this.handleNav(request);
      return relayErrorResponse('NOT_FOUND', 'No such device route');
    } catch {
      emitLog({ event: 'do_internal_error', status: 500, errorCode: 'RELAY_INTERNAL' });
      return relayErrorResponse('RELAY_INTERNAL', 'The device session encountered an internal error');
    }
  }

  /**
   * Restores metadata and per-connection MAC keys after hibernation/eviction.
   */
  private async hydrateFromState(): Promise<void> {
    if (this.deviceId.length === 0) {
      const storedDeviceId = await this.ctx.storage.get<string>('device_id');
      if (typeof storedDeviceId === 'string') {
        this.deviceId = storedDeviceId;
      }
    }
    if (this.sessionId.length === 0) {
      const storedSessionId = await this.ctx.storage.get<string>('session_id');
      if (typeof storedSessionId === 'string') {
        this.sessionId = storedSessionId;
      }
    }
    if (this.lastDeviceSeq < 0) {
      this.lastDeviceSeq = await this.loadLastDeviceSeq();
    }

    if (this.keys === null || this.activeSocketId.length === 0) {
      const socket = this.currentSocket();
      if (socket !== null) {
        const attachment = this.readAttachment(socket);
        if (attachment !== null) {
          this.activeSocketId = attachment.socketId;
          if (this.deviceId.length === 0) this.deviceId = attachment.deviceId;
          if (this.sessionId.length === 0) this.sessionId = attachment.sessionId;
          if (
            this.activeCapabilityHash === null &&
            typeof attachment.activeCapHash === 'string' &&
            attachment.activeCapHash.length > 0
          ) {
            this.activeCapabilityHash = attachment.activeCapHash;
          }
          if (
            this.previousCapabilityHash === null &&
            typeof attachment.previousCapHash === 'string' &&
            attachment.previousCapHash.length > 0
          ) {
            this.previousCapabilityHash = attachment.previousCapHash;
          }
          const phoneToRelay = base64UrlDecode(attachment.phoneToRelayB64);
          const relayToPhone = base64UrlDecode(attachment.relayToPhoneB64);
          if (
            phoneToRelay !== null &&
            phoneToRelay.byteLength === 32 &&
            relayToPhone !== null &&
            relayToPhone.byteLength === 32
          ) {
            this.keys = { phoneToRelay, relayToPhone };
          }
        }
      }
    }
  }

  private readAttachment(ws: WebSocket): SocketAttachment | null {
    try {
      const raw = ws.deserializeAttachment() as Partial<SocketAttachment> | null;
      if (raw === null || typeof raw !== 'object') return null;
      if (
        typeof raw.socketId !== 'string' ||
        typeof raw.deviceId !== 'string' ||
        typeof raw.sessionId !== 'string' ||
        typeof raw.phoneToRelayB64 !== 'string' ||
        typeof raw.relayToPhoneB64 !== 'string'
      ) {
        return null;
      }
      return raw as SocketAttachment;
    } catch {
      return null;
    }
  }

  /**
   * Accepts the device WebSocket.
   *
   * The credential and the device nonce arrive on the upgrade request; the
   * relay answers with a `session_hello` carrying the relay nonce, which is
   * the last input both sides need to derive the MAC keys (O6 draft).
   */
  private async handleConnect(request: Request): Promise<Response> {
    const deviceId = request.headers.get(INTERNAL_HEADERS.DEVICE_ID) ?? '';
    const credential = request.headers.get(INTERNAL_HEADERS.CREDENTIAL) ?? '';
    const deviceNonceHeader = request.headers.get(HEADERS.DEVICE_NONCE) ?? '';
    if (deviceId.length === 0 || credential.length === 0 || deviceNonceHeader.length === 0) {
      return relayErrorResponse('RELAY_AUTH_FAILED', 'The device upgrade request is incomplete');
    }

    const storedDeviceId = await this.ctx.storage.get<string>('device_id');
    if (typeof storedDeviceId === 'string' && storedDeviceId.length > 0 && storedDeviceId !== deviceId) {
      return relayErrorResponse('RELAY_AUTH_FAILED', 'The device identifier does not match this session');
    }

    const deviceNonce = base64UrlDecode(deviceNonceHeader);
    const credentialBytes = base64UrlDecode(credential);
    if (deviceNonce === null || deviceNonce.byteLength !== 32) {
      return relayErrorResponse('RELAY_AUTH_FAILED', 'The device nonce is not valid');
    }
    if (credentialBytes === null || credentialBytes.byteLength !== 32) {
      return relayErrorResponse('RELAY_AUTH_FAILED', 'The device credential is not valid');
    }

    // Reject any pending delivery from a prior socket so reconnect never carries
    // over a stale in-flight delivery.
    if (this.pending !== null) {
      clearTimeout(this.pending.timer);
      await this.ctx.storage.deleteAlarm();
      const stalePending = this.pending;
      this.pending = null;
      stalePending.reject(new DeliveryDisconnectedError());
    }

    // Enforce one live socket per device: preserve any prior active capability
    // hash for rolling replacement, then supersede and close prior sockets.
    for (const oldSocket of this.ctx.getWebSockets()) {
      const priorAttachment = this.readAttachment(oldSocket);
      if (
        this.activeCapabilityHash === null &&
        priorAttachment?.activeCapHash !== undefined &&
        priorAttachment.activeCapHash.length > 0
      ) {
        this.activeCapabilityHash = priorAttachment.activeCapHash;
      }
      if (
        this.previousCapabilityHash === null &&
        priorAttachment?.previousCapHash !== undefined &&
        priorAttachment.previousCapHash.length > 0
      ) {
        this.previousCapabilityHash = priorAttachment.previousCapHash;
      }
      try {
        oldSocket.close(4000, 'superseded');
      } catch {
        // Ignore close errors on already-closed sockets.
      }
    }

    const sessionId = `sess_${crypto.randomUUID().replace(/-/g, '')}`;
    const socketId = crypto.randomUUID();
    this.deviceId = deviceId;
    this.sessionId = sessionId;
    this.activeSocketId = socketId;
    this.seenControlRegistrations.clear();
    this.lastDeviceSeq = -1;

    await this.ctx.storage.put('device_id', deviceId);
    await this.ctx.storage.put('session_id', sessionId);
    await this.ctx.storage.put('last_device_seq', -1);
    await this.ctx.storage.put('seq', 0);

    const relayNonce = crypto.getRandomValues(new Uint8Array(32));
    this.keys = await deriveRelayMacKeys(
      credentialBytes,
      deviceNonce,
      relayNonce,
      deviceId,
      this.sessionId,
    );

    const pair = new WebSocketPair();
    const client = pair[0];
    const server = pair[1];
    const attachment: SocketAttachment = {
      socketId,
      deviceId,
      sessionId,
      phoneToRelayB64: base64UrlEncode(this.keys.phoneToRelay),
      relayToPhoneB64: base64UrlEncode(this.keys.relayToPhone),
      ...(this.activeCapabilityHash !== null ? { activeCapHash: this.activeCapabilityHash } : {}),
      ...(this.previousCapabilityHash !== null
        ? { previousCapHash: this.previousCapabilityHash }
        : {}),
    };
    server.serializeAttachment(attachment);
    // The hibernation API keeps the socket without holding memory for it.
    this.ctx.acceptWebSocket(server);

    const hello = buildSessionHello(
      deviceId,
      this.sessionId,
      await this.nextSeq(),
      base64UrlEncode(relayNonce),
    );
    const helloJson = JSON.stringify(hello);
    const tag = await computeMac(this.keys.relayToPhone, TEXT_ENCODER.encode(helloJson));
    server.send(buildMacWire(tag, helloJson));

    emitLog({ event: 'device_connected', deviceId, sessionId });
    return new Response(null, { status: 101, webSocket: client });
  }

  /**
   * Delivers one navigation command to the device and waits for its reply.
   *
   * Only one delivery is in flight per session; a second one is refused
   * without consuming the capability (E1, XGN-20).
   */
  private async handleNav(request: Request): Promise<Response> {
    await this.hydrateFromState();

    const socket = this.currentSocket();
    if (socket === null) {
      return relayErrorResponse('DEVICE_OFFLINE', 'The device is not connected');
    }
    if (this.pending !== null) {
      return relayErrorResponse('RATE_LIMITED', 'A delivery is already in flight for this session', {
        'retry-after': '1',
      });
    }
    if (this.keys === null) {
      return relayErrorResponse('RELAY_INTERNAL', 'The device session has no MAC keys');
    }

    let body: { payload?: unknown; correlationId?: string };
    try {
      body = (await request.json()) as { payload?: unknown; correlationId?: string };
    } catch {
      return relayErrorResponse('VALIDATION_FAILED', 'The delivery could not be read');
    }
    const payload = body.payload as NavCommandPayload | undefined;
    if (payload === undefined || typeof payload.t !== 'string') {
      return relayErrorResponse('VALIDATION_FAILED', 'The delivery has no navigation payload');
    }

    const correlationId = body.correlationId ?? `nav-${Date.now().toString(36)}`;
    const envelope = buildNavCommand(
      this.deviceId,
      this.sessionId,
      await this.nextSeq(),
      payload,
      correlationId,
    );
    const json = JSON.stringify(envelope);
    const tag = await computeMac(this.keys.relayToPhone, TEXT_ENCODER.encode(json));

    try {
      const reply = await this.sendAndAwait(socket, correlationId, buildMacWire(tag, json));
      return new Response(JSON.stringify(reply), {
        status: 200,
        headers: { 'content-type': 'application/json; charset=utf-8' },
      });
    } catch (error) {
      if (error instanceof DeliverySendError) {
        return relayErrorResponse('DEVICE_OFFLINE', 'The device socket could not be written to');
      }
      if (error instanceof DeliveryTimeoutError) {
        emitLog({
          event: 'nav_delivery_timeout',
          deviceId: this.deviceId,
          sessionId: this.sessionId,
          correlationId,
          status: 504,
          errorCode: 'OUTCOME_UNKNOWN',
        });
        return relayErrorResponse('OUTCOME_UNKNOWN', 'The device did not answer the delivery in time');
      }
      if (error instanceof DeliveryDisconnectedError) {
        emitLog({
          event: 'nav_delivery_disconnected',
          deviceId: this.deviceId,
          sessionId: this.sessionId,
          correlationId,
          status: 504,
          errorCode: 'OUTCOME_UNKNOWN',
        });
        return relayErrorResponse('OUTCOME_UNKNOWN', 'The device disconnected while a delivery was in flight');
      }
      return relayErrorResponse('RELAY_INTERNAL', 'The delivery failed unexpectedly');
    }
  }

  /** Sends [wire] and waits for the matching `nav_reply`. */
  private async sendAndAwait(
    socket: WebSocket,
    correlationId: string,
    wire: string,
  ): Promise<NavReplyPayload> {
    const deadline = Date.now() + NAV_REPLY_TIMEOUT_MS;
    await this.ctx.storage.setAlarm(deadline);
    try {
      return await new Promise<NavReplyPayload>((resolve, reject) => {
        const timer = setTimeout(() => {
          void this.failPendingWithTimeout(correlationId, true);
        }, NAV_REPLY_TIMEOUT_MS);
        this.pending = { correlationId, resolve, reject, timer };
        try {
          socket.send(wire);
        } catch {
          clearTimeout(timer);
          if (this.pending?.correlationId === correlationId) {
            this.pending = null;
          }
          reject(new DeliverySendError());
        }
      });
    } catch (error) {
      if (error instanceof DeliverySendError) {
        await this.ctx.storage.deleteAlarm();
      }
      throw error;
    }
  }

  /** Fails the matching in-flight delivery as a timeout. */
  private async failPendingWithTimeout(
    correlationId: string,
    clearAlarm: boolean,
  ): Promise<void> {
    if (this.pending === null || this.pending.correlationId !== correlationId) return;
    const pending = this.pending;
    this.pending = null;
    clearTimeout(pending.timer);
    if (clearAlarm) {
      await this.ctx.storage.deleteAlarm();
    }
    pending.reject(new DeliveryTimeoutError());
  }

  /** Handles Durable Object alarm expiry for an in-flight delivery timeout. */
  override async alarm(): Promise<void> {
    if (this.pending !== null) {
      await this.failPendingWithTimeout(this.pending.correlationId, false);
    }
  }

  /**
   * Handles a frame from the device.
   *
   * A missing, malformed or wrong tag closes the socket with code 4401 and
   * sends no error detail (O6 draft).
   */
  override async webSocketMessage(ws: WebSocket, message: ArrayBuffer | string): Promise<void> {
    await this.hydrateFromState();

    const text =
      typeof message === 'string' ? message : new TextDecoder().decode(message);
    if (exceedsFrameLimit(TEXT_ENCODER.encode(text).byteLength)) {
      ws.close(4401, 'frame too large');
      return;
    }
    if (this.keys === null) {
      ws.close(4401, 'no session');
      return;
    }
    if (!(await macVerificationHook.verify(text, this.keys.phoneToRelay))) {
      ws.close(4401, 'mac');
      return;
    }
    const wire = splitMacWire(text);
    if (wire === null) {
      ws.close(4401, 'malformed');
      return;
    }

    const envelope = parseRelayEnvelope(wire.envelopeJson);
    if (envelope !== null) {
      await this.handleEnvelope(ws, envelope);
      return;
    }
    const control = parseDeviceControlFrame(wire.envelopeJson);
    if (control !== null) {
      try {
        await this.handleControl(ws, control);
      } catch {
        emitLog({
          event: 'do_control_error',
          deviceId: this.deviceId,
          status: 500,
          errorCode: 'RELAY_INTERNAL',
        });
      }
      return;
    }
    ws.close(4401, 'malformed');
  }

  /** Handles an envelope from the device. */
  private async handleEnvelope(ws: WebSocket, envelope: RelayEnvelope): Promise<void> {
    // An unknown major version fails closed (relay specification 6.3).
    if (majorVersion(envelope.relay_version) !== 1) {
      ws.close(4401, 'version');
      return;
    }
    if (envelope.device_id !== this.deviceId) {
      ws.close(4401, 'device_mismatch');
      return;
    }
    // Stale-session frames are rejected non-fatally so they never clear the
    // current live session or corrupt its sequence state.
    if (envelope.session_id !== this.sessionId) {
      emitLog({
        event: 'stale_session_frame_rejected',
        deviceId: this.deviceId,
        sessionId: this.sessionId,
      });
      return;
    }

    const timestampStatus = validateFrameTimestamps(envelope);
    if (timestampStatus === 'invalid') {
      ws.close(4401, 'invalid_timestamp');
      return;
    }

    if (this.lastDeviceSeq >= 0) {
      // Duplicate of last accepted sequence is dropped non-fatally (ReplayGuard contract).
      if (envelope.seq === this.lastDeviceSeq) {
        return;
      }
      // Older sequence is a replay and closes the socket.
      if (envelope.seq < this.lastDeviceSeq) {
        ws.close(4401, 'replay');
        return;
      }
      // Sequence gap outside the accepted window is refused.
      if (envelope.seq - this.lastDeviceSeq > LIMITS.RELAY_SEQ_WINDOW) {
        ws.close(4401, 'seq_window');
        return;
      }
    }

    if (timestampStatus === 'expired') {
      return;
    }

    this.lastDeviceSeq = envelope.seq;
    await this.saveLastDeviceSeq(this.lastDeviceSeq);

    if (envelope.type === 'nav_reply') {
      const payload = parseNavReplyPayload(envelope.payload);
      const pending = this.pending;
      if (payload === null || pending === null) return;
      if (pending.correlationId !== envelope.correlation_id) return;
      clearTimeout(pending.timer);
      this.pending = null;
      await this.ctx.storage.deleteAlarm();
      pending.resolve(payload);
    }
  }

  /**
   * Handles a device control frame.
   *
   * The phone registers only the hash of a capability, the device it belongs
   * to and its expiry. The relay never receives the capability value (E2).
   */
  private async handleControl(ws: WebSocket, control: DeviceControlFrame): Promise<void> {
    if (this.deviceId.length === 0) return;
    if (control.kind === 'capability_register') {
      if (control.expires_at <= Date.now()) return;
      const replayKey = `${control.hash}:${control.expires_at}`;
      if (this.seenControlRegistrations.has(replayKey)) return;

      if (this.activeCapabilityHash !== null && this.activeCapabilityHash !== control.hash) {
        // Only one replaced capability is kept (E8, IR-008). An older one is revoked at once.
        if (
          this.previousCapabilityHash !== null &&
          this.previousCapabilityHash !== control.hash &&
          this.previousCapabilityHash !== this.activeCapabilityHash
        ) {
          await revokeCapability(this.env, this.previousCapabilityHash);
        }
        // The replaced capability stays routable for the retry grace window, so a byte-identical
        // retry reaches the phone, which answers it from its cache or refuses it as reuse.
        await gracePreviousCapability(
          this.env,
          this.activeCapabilityHash,
          Date.now(),
          LIMITS.RETRY_GRACE_SECONDS * 1000,
        );
        this.previousCapabilityHash = this.activeCapabilityHash;
      } else if (this.previousCapabilityHash === control.hash) {
        this.previousCapabilityHash = null;
      }

      await registerCapability(this.env, control.hash, this.deviceId, control.expires_at);
      this.activeCapabilityHash = control.hash;
      if (this.seenControlRegistrations.size > 128) {
        this.seenControlRegistrations.clear();
      }
      this.seenControlRegistrations.add(replayKey);
      this.updateSocketCapAttachment(ws, control.hash, this.previousCapabilityHash ?? undefined);
      return;
    }

    if (control.kind === 'capability_revoke') {
      await revokeCapability(this.env, control.hash);
      if (this.activeCapabilityHash === control.hash) {
        this.activeCapabilityHash = null;
      }
      if (this.previousCapabilityHash === control.hash) {
        this.previousCapabilityHash = null;
      }
      this.updateSocketCapAttachment(
        ws,
        this.activeCapabilityHash ?? undefined,
        this.previousCapabilityHash ?? undefined,
      );
      return;
    }

    if (control.kind === 'session_end') {
      const toRevoke = [this.activeCapabilityHash, this.previousCapabilityHash];
      this.activeCapabilityHash = null;
      this.previousCapabilityHash = null;
      this.updateSocketCapAttachment(ws, undefined, undefined);
      for (const hash of toRevoke) {
        if (hash !== null) await revokeCapability(this.env, hash);
      }
    }
  }

  private updateSocketCapAttachment(
    ws: WebSocket,
    activeCapHash: string | undefined,
    previousCapHash?: string,
  ): void {
    const existing = this.readAttachment(ws);
    if (existing === null) return;
    const updated: SocketAttachment = {
      socketId: existing.socketId,
      deviceId: existing.deviceId,
      sessionId: existing.sessionId,
      phoneToRelayB64: existing.phoneToRelayB64,
      relayToPhoneB64: existing.relayToPhoneB64,
      ...(activeCapHash !== undefined ? { activeCapHash } : {}),
      ...(previousCapHash !== undefined ? { previousCapHash } : {}),
    };
    ws.serializeAttachment(updated);
  }

  /** Handles the close of the device socket. */
  override async webSocketClose(ws: WebSocket, code: number, reason: string): Promise<void> {
    await this.handleSocketDisconnect(ws);
    try {
      const safeCode = code === 1005 || code === 1006 || code === 1015 ? 1000 : code;
      ws.close(safeCode, reason);
    } catch {
      // Ignore if the socket is already closed.
    }
  }

  /** Handles an error on the device socket. */
  override async webSocketError(ws: WebSocket): Promise<void> {
    await this.handleSocketDisconnect(ws);
  }

  private async handleSocketDisconnect(ws: WebSocket): Promise<void> {
    await this.hydrateFromState();
    const attachment = this.readAttachment(ws);
    if (
      attachment !== null &&
      this.activeSocketId.length > 0 &&
      attachment.socketId !== this.activeSocketId
    ) {
      // Superseded old socket closing: must not affect the new live session.
      return;
    }
    if (this.pending !== null) {
      clearTimeout(this.pending.timer);
      const pending = this.pending;
      this.pending = null;
      await this.ctx.storage.deleteAlarm();
      pending.reject(new DeliveryDisconnectedError());
    }
  }

  /** The live socket of this device, or null when the device is offline. */
  private currentSocket(): WebSocket | null {
    const sockets = this.ctx.getWebSockets();
    for (let i = sockets.length - 1; i >= 0; i -= 1) {
      const socket = sockets[i];
      if (socket !== undefined && socket.readyState === WebSocket.OPEN) {
        return socket;
      }
    }
    return null;
  }

  /** The last sequence number the device used. */
  private async loadLastDeviceSeq(): Promise<number> {
    const stored = await this.ctx.storage.get<number>('last_device_seq');
    return typeof stored === 'number' ? stored : -1;
  }

  /** Stores the last sequence number the device used. */
  private async saveLastDeviceSeq(value: number): Promise<void> {
    await this.ctx.storage.put('last_device_seq', value);
  }

  /** The next sequence number for this device session. */
  private async nextSeq(): Promise<number> {
    const stored = await this.ctx.storage.get<number>('seq');
    const next = (typeof stored === 'number' ? stored : 0) + 1;
    await this.ctx.storage.put('seq', next);
    return next;
  }
}
