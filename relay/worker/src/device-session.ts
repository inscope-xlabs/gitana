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
  base64UrlDecode,
  base64UrlEncode,
  computeMac,
  deriveRelayMacKeys,
  splitMacWire,
  verifyMacWire,
} from './mac';
import type { RelayMacKeys } from './mac';
import { HEADERS, INTERNAL_HEADERS, LIMITS } from './limits';
import {
  buildNavCommand,
  buildSessionHello,
  exceedsFrameLimit,
  isExpired,
  majorVersion,
  parseDeviceControlFrame,
  parseNavReplyPayload,
  parseRelayEnvelope,
} from './frames';
import { registerCapability } from './registry';
import { buildMacWire } from './mac';
import type {
  DeviceControlFrame,
  Env,
  NavCommandPayload,
  NavReplyPayload,
  RelayEnvelope,
} from './types';

const TEXT_ENCODER = new TextEncoder();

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
    const url = new URL(request.url);
    if (url.pathname === '/connect') return this.handleConnect(request);
    if (url.pathname === '/internal/nav') return this.handleNav(request);
    return new Response('Not found', { status: 404 });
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

    const deviceNonce = base64UrlDecode(deviceNonceHeader);
    const credentialBytes = base64UrlDecode(credential);
    if (deviceNonce === null || deviceNonce.byteLength !== 32) {
      return relayErrorResponse('RELAY_AUTH_FAILED', 'The device nonce is not valid');
    }
    if (credentialBytes === null || credentialBytes.byteLength !== 32) {
      return relayErrorResponse('RELAY_AUTH_FAILED', 'The device credential is not valid');
    }

    this.deviceId = deviceId;
    this.sessionId = await this.loadSessionId();
    this.lastDeviceSeq = await this.loadLastDeviceSeq();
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

    return new Response(null, { status: 101, webSocket: client });
  }

  /**
   * Delivers one navigation command to the device and waits for its reply.
   *
   * Only one delivery is in flight per session; a second one is refused
   * without consuming the capability (E1, XGN-20).
   */
  private async handleNav(request: Request): Promise<Response> {
    const socket = this.currentSocket();
    if (socket === null) {
      return relayErrorResponse('DEVICE_OFFLINE', 'The device is not connected');
    }
    if (this.pending !== null) {
      return relayErrorResponse('RATE_LIMITED', 'A delivery is already in flight for this session');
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

    const reply = await this.sendAndAwait(socket, correlationId, buildMacWire(tag, json));
    return new Response(JSON.stringify(reply), {
      status: 200,
      headers: { 'content-type': 'application/json; charset=utf-8' },
    });
  }

  /** Sends [wire] and waits for the matching `nav_reply`. */
  private sendAndAwait(
    socket: WebSocket,
    correlationId: string,
    wire: string,
  ): Promise<NavReplyPayload> {
    return new Promise<NavReplyPayload>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending = null;
        reject(new Error('The device did not answer the delivery'));
      }, LIMITS.NAV_REPLY_TIMEOUT_SECONDS * 1000);
      this.pending = { correlationId, resolve, reject, timer };
      try {
        socket.send(wire);
      } catch {
        clearTimeout(timer);
        this.pending = null;
        reject(new Error('The device socket could not be written to'));
      }
    });
  }

  /**
   * Handles a frame from the device.
   *
   * A missing, malformed or wrong tag closes the socket with code 4401 and
   * sends no error detail (O6 draft).
   */
  override async webSocketMessage(ws: WebSocket, message: ArrayBuffer | string): Promise<void> {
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
    if (!(await verifyMacWire(text, this.keys.phoneToRelay))) {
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
      await this.handleControl(control);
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
    // The phone's sequence numbers are strictly increasing; a replay closes
    // the socket (O6 draft).
    if (envelope.seq <= this.lastDeviceSeq) {
      ws.close(4401, 'replay');
      return;
    }
    this.lastDeviceSeq = envelope.seq;
    await this.saveLastDeviceSeq(this.lastDeviceSeq);

    if (isExpired(envelope)) return;
    if (envelope.type === 'nav_reply') {
      const payload = parseNavReplyPayload(envelope.payload);
      const pending = this.pending;
      if (payload === null || pending === null) return;
      if (pending.correlationId !== envelope.correlation_id) return;
      clearTimeout(pending.timer);
      this.pending = null;
      pending.resolve(payload);
    }
  }

  /**
   * Handles a device control frame.
   *
   * The phone registers only the hash of a capability, the device it belongs
   * to and its expiry. The relay never receives the capability value (E2).
   */
  private async handleControl(control: DeviceControlFrame): Promise<void> {
    if (this.deviceId.length === 0) return;
    await registerCapability(this.env, control.hash, this.deviceId, control.expires_at);
  }

  /** Handles the close of the device socket. */
  override async webSocketClose(ws: WebSocket): Promise<void> {
    if (this.pending !== null) {
      clearTimeout(this.pending.timer);
      const pending = this.pending;
      this.pending = null;
      pending.reject(new Error('The device closed the connection'));
    }
  }

  /** The live socket of this device, or null when the device is offline. */
  private currentSocket(): WebSocket | null {
    const sockets = this.ctx.getWebSockets();
    for (const socket of sockets) {
      if (socket.readyState === WebSocket.OPEN) return socket;
    }
    return null;
  }

  /** The session identifier, created once and kept in metadata storage. */
  private async loadSessionId(): Promise<string> {
    const stored = await this.ctx.storage.get<string>('session_id');
    if (typeof stored === 'string' && stored.length > 0) return stored;
    const sessionId = `sess_${crypto.randomUUID().replace(/-/g, '')}`;
    await this.ctx.storage.put('session_id', sessionId);
    return sessionId;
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
