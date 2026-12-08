/**
 * The Gitana trusted relay.
 *
 * The Worker is the public entrypoint. It authenticates the device, resolves
 * the target device and forwards to that device's Durable Object. It serves
 * exactly three routes and never proxies an arbitrary path (E1,
 * RTB-19).
 *
 * Phase E1 (relay service) and E2 (capability routing) of
 * `docs/x31/merged-plan.md`.
 */

import { DeviceSession } from './device-session';
import { handleBrokerGrant, handleBrokerWrite } from './broker';
import { noStoreHeaders, relayErrorResponse } from './errors';
import { checkNavigationRequest } from './form';
import { HEADERS, INTERNAL_HEADERS, LIMITS, ROUTES } from './limits';
import { emitLog } from './logger';
import { base64UrlDecode } from './mac';
import { checkEdgeRateLimit } from './rate-limit';
import { capabilityHash, credentialVerifier, lookupCapability, lookupDevice } from './registry';
import type { Env, NavCommandPayload, NavReplyPayload } from './types';

export { DeviceSession };

const TEXT_ENCODER = new TextEncoder();
const BASE64URL_32_BYTES_LENGTH = 43;

/**
 * The relay Worker.
 *
 * The relay never logs a query string, a capability, a repository path, a
 * credential, a nonce, or a body (relay specification 10), so only sanitized
 * metadata events are sent through `emitLog`.
 */
export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    try {
      if (url.pathname === ROUTES.HEALTH) return handleHealth(request);
      if (url.pathname === ROUTES.DEVICE_CONNECT) return await handleDeviceConnect(request, env);
      if (url.pathname === ROUTES.NAVIGATION) return await handleNavigation(request, url, env);
      if (url.pathname === ROUTES.BROKER_GRANT) return await handleBrokerGrant(request, env);
      if (url.pathname === ROUTES.BROKER_WRITE) return await handleBrokerWrite(request, env);
      emitLog({ event: 'route_not_found', method: request.method, status: 404, errorCode: 'NOT_FOUND' });
      return relayErrorResponse('NOT_FOUND', 'No such route');
    } catch {
      emitLog({ event: 'worker_internal_error', route: url.pathname, method: request.method, status: 500, errorCode: 'RELAY_INTERNAL' });
      return relayErrorResponse('RELAY_INTERNAL', 'The relay could not serve the request');
    }
  },
} satisfies ExportedHandler<Env>;

/**
 * The liveness route.
 *
 * It reveals nothing about any device, credential or configuration
 * (RTB-18).
 */
function handleHealth(request: Request): Response {
  if (request.method !== 'GET') {
    emitLog({ event: 'method_not_allowed', route: ROUTES.HEALTH, method: request.method, status: 405, errorCode: 'METHOD_NOT_ALLOWED' });
    return relayErrorResponse('METHOD_NOT_ALLOWED', 'Only GET is allowed on this route', {
      allow: 'GET',
    });
  }
  emitLog({ event: 'health_ok', route: ROUTES.HEALTH, method: request.method, status: 200 });
  return new Response(JSON.stringify({ status: 'ok' }), {
    status: 200,
    headers: noStoreHeaders({ 'content-type': 'application/json; charset=utf-8' }),
  });
}

/** Validates an unpadded base64url 32-byte header token. */
function isValidBase64Url32(value: string): boolean {
  if (value.length !== BASE64URL_32_BYTES_LENGTH) return false;
  const decoded = base64UrlDecode(value);
  return decoded !== null && decoded.byteLength === 32;
}

/**
 * The device connect route.
 *
 * The device credential is checked before the upgrade, so an unauthenticated
 * or malformed upgrade is refused without contacting any Durable Object
 * (relay specification 9.3). The credential is never accepted in a query string.
 */
async function handleDeviceConnect(request: Request, env: Env): Promise<Response> {
  if (request.method !== 'GET') {
    emitLog({ event: 'method_not_allowed', route: ROUTES.DEVICE_CONNECT, method: request.method, status: 405, errorCode: 'METHOD_NOT_ALLOWED' });
    return relayErrorResponse('METHOD_NOT_ALLOWED', 'Only GET is allowed on this route', {
      allow: 'GET',
    });
  }

  const authorization = request.headers.get(HEADERS.AUTHORIZATION) ?? '';
  if (!authorization.startsWith('Bearer ')) {
    emitLog({ event: 'device_auth_failed', route: ROUTES.DEVICE_CONNECT, status: 401, errorCode: 'RELAY_AUTH_FAILED', reason: 'missing_or_bad_scheme' });
    return relayErrorResponse('RELAY_AUTH_FAILED', 'The device credential is missing or malformed');
  }
  const credential = authorization.slice('Bearer '.length);
  if (!isValidBase64Url32(credential)) {
    emitLog({ event: 'device_auth_failed', route: ROUTES.DEVICE_CONNECT, status: 401, errorCode: 'RELAY_AUTH_FAILED', reason: 'malformed_credential' });
    return relayErrorResponse('RELAY_AUTH_FAILED', 'The device credential is malformed');
  }

  const deviceNonce = request.headers.get(HEADERS.DEVICE_NONCE) ?? '';
  if (!isValidBase64Url32(deviceNonce)) {
    emitLog({ event: 'device_auth_failed', route: ROUTES.DEVICE_CONNECT, status: 401, errorCode: 'RELAY_AUTH_FAILED', reason: 'malformed_nonce' });
    return relayErrorResponse('RELAY_AUTH_FAILED', 'The device nonce is missing or malformed');
  }

  const deviceId = await lookupDevice(env, await credentialVerifier(credential));
  if (deviceId === null) {
    // An unknown credential, wrong credential, expired registration, and
    // revoked credential are indistinguishable.
    emitLog({ event: 'device_auth_failed', route: ROUTES.DEVICE_CONNECT, status: 401, errorCode: 'RELAY_AUTH_FAILED', reason: 'unrecognized_or_revoked' });
    return relayErrorResponse('RELAY_AUTH_FAILED', 'The device credential is not accepted');
  }

  const stub = env.DEVICE_SESSION.get(env.DEVICE_SESSION.idFromName(deviceId));
  const headers = new Headers();
  // The upgrade header travels with the internal request, because the device
  // object returns the socket on its response.
  headers.set('Upgrade', 'websocket');
  headers.set(HEADERS.DEVICE_NONCE, deviceNonce);
  headers.set(INTERNAL_HEADERS.DEVICE_ID, deviceId);
  // The Durable Object namespace is reachable only through the Worker, so
  // the credential travels on an internal header and never on a public route.
  headers.set(INTERNAL_HEADERS.CREDENTIAL, credential);
  emitLog({ event: 'device_connect_forward', route: ROUTES.DEVICE_CONNECT, deviceId });
  return stub.fetch(new Request('https://device.internal/connect', { method: 'GET', headers }));
}

/**
 * The navigation route.
 *
 * The relay checks form only: route, method, parameter names and order,
 * sizes and rate. It never judges operations, paths or branches. An unknown
 * capability is refused without contacting a device (E1, E2).
 */
async function handleNavigation(request: Request, url: URL, env: Env): Promise<Response> {
  if (request.method !== 'GET') {
    emitLog({ event: 'method_not_allowed', route: ROUTES.NAVIGATION, method: request.method, status: 405, errorCode: 'METHOD_NOT_ALLOWED' });
    return relayErrorResponse('METHOD_NOT_ALLOWED', 'Only GET is allowed on this route', {
      allow: 'GET',
    });
  }

  const clientKey =
    request.headers.get('cf-connecting-ip') ??
    request.headers.get('x-forwarded-for') ??
    'default';
  const rateDecision = checkEdgeRateLimit(clientKey);
  if (!rateDecision.allowed) {
    emitLog({ event: 'edge_rate_limited', route: ROUTES.NAVIGATION, status: 429, errorCode: 'RATE_LIMITED' });
    return relayErrorResponse('RATE_LIMITED', 'Too many navigation requests', {
      'retry-after': String(rateDecision.retryAfterSeconds),
    });
  }

  const check = checkNavigationRequest(url);
  if (!check.ok) {
    const status = check.code === 'PAYLOAD_TOO_LARGE' ? 413 : 400;
    emitLog({ event: 'nav_form_rejected', route: ROUTES.NAVIGATION, status, errorCode: check.code });
    return relayErrorResponse(check.code, check.message);
  }
  const form = check.value;

  const record = await lookupCapability(env, await capabilityHash(form.capability));
  if (record === null) {
    emitLog({ event: 'nav_unknown_capability', route: ROUTES.NAVIGATION, status: 400, errorCode: 'VALIDATION_FAILED' });
    return relayErrorResponse('VALIDATION_FAILED', 'The capability is not known');
  }

  const payload: NavCommandPayload = { t: form.capability, params: form.params };
  if (form.command !== undefined) payload.cmd = form.command;
  if (form.seq !== undefined) payload.seq = form.seq;

  const correlationId = `nav-${crypto.randomUUID().replace(/-/g, '')}`;
  const stub = env.DEVICE_SESSION.get(env.DEVICE_SESSION.idFromName(record.deviceId));
  const response = await stub.fetch(
    new Request('https://device.internal/internal/nav', {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ payload, correlationId }),
    }),
  );
  if (response.status !== 200) {
    // The device object already produced a relay error.
    emitLog({ event: 'nav_do_error', route: ROUTES.NAVIGATION, deviceId: record.deviceId, correlationId, status: response.status });
    return response;
  }

  const reply = (await response.json()) as NavReplyPayload;
  const replyBytes = TEXT_ENCODER.encode(reply.body).byteLength;
  if (replyBytes > LIMITS.MAX_NAV_REPLY_BYTES) {
    emitLog({ event: 'nav_reply_too_large', route: ROUTES.NAVIGATION, deviceId: record.deviceId, correlationId, status: 413, errorCode: 'PAYLOAD_TOO_LARGE', bytes: replyBytes });
    return relayErrorResponse('PAYLOAD_TOO_LARGE', 'The reply is larger than the relay allows');
  }

  emitLog({ event: 'nav_reply_ok', route: ROUTES.NAVIGATION, deviceId: record.deviceId, correlationId, status: reply.http_status, bytes: replyBytes });
  return new Response(reply.body, {
    status: reply.http_status,
    headers: noStoreHeaders({ 'content-type': 'text/plain; charset=utf-8' }),
  });
}
