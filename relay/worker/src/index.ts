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
import { noStoreHeaders, relayErrorResponse } from './errors';
import { checkNavigationRequest } from './form';
import { HEADERS, INTERNAL_HEADERS, LIMITS, ROUTES } from './limits';
import { capabilityHash, credentialVerifier, lookupCapability, lookupDevice } from './registry';
import type { Env, NavCommandPayload, NavReplyPayload } from './types';

export { DeviceSession };

/**
 * The relay Worker.
 *
 * The relay never logs a query string, a capability, a repository path, a
 * credential or a body (relay specification 10), so this handler records
 * nothing.
 */
export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    try {
      if (url.pathname === ROUTES.HEALTH) return handleHealth(request);
      if (url.pathname === ROUTES.DEVICE_CONNECT) return handleDeviceConnect(request, env);
      if (url.pathname === ROUTES.NAVIGATION) return handleNavigation(request, url, env);
      return relayErrorResponse('NOT_FOUND', 'No such route');
    } catch {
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
    return relayErrorResponse('METHOD_NOT_ALLOWED', 'Only GET is allowed on this route');
  }
  return new Response(JSON.stringify({ status: 'ok' }), {
    status: 200,
    headers: noStoreHeaders({ 'content-type': 'application/json; charset=utf-8' }),
  });
}

/**
 * The device connect route.
 *
 * The device credential is checked before the upgrade, so an unauthenticated
 * upgrade is refused (relay specification 9.3). The credential is never
 * accepted in a query string.
 */
async function handleDeviceConnect(request: Request, env: Env): Promise<Response> {
  if (request.method !== 'GET') {
    return relayErrorResponse('METHOD_NOT_ALLOWED', 'Only GET is allowed on this route');
  }

  const authorization = request.headers.get(HEADERS.AUTHORIZATION) ?? '';
  if (!authorization.startsWith('Bearer ')) {
    return relayErrorResponse('RELAY_AUTH_FAILED', 'The device credential is missing');
  }
  const credential = authorization.slice('Bearer '.length).trim();
  if (credential.length === 0) {
    return relayErrorResponse('RELAY_AUTH_FAILED', 'The device credential is missing');
  }
  if ((request.headers.get(HEADERS.DEVICE_NONCE) ?? '').length === 0) {
    return relayErrorResponse('RELAY_AUTH_FAILED', 'The device nonce is missing');
  }

  const deviceId = await lookupDevice(env, await credentialVerifier(credential));
  if (deviceId === null) {
    // An unknown credential and a wrong credential are indistinguishable.
    return relayErrorResponse('RELAY_AUTH_FAILED', 'The device credential is not accepted');
  }

  const stub = env.DEVICE_SESSION.get(env.DEVICE_SESSION.idFromName(deviceId));
  const headers = new Headers();
  // The upgrade header travels with the internal request, because the device
  // object returns the socket on its response.
  headers.set('Upgrade', 'websocket');
  headers.set(HEADERS.DEVICE_NONCE, request.headers.get(HEADERS.DEVICE_NONCE) ?? '');
  headers.set(INTERNAL_HEADERS.DEVICE_ID, deviceId);
  // The Durable Object namespace is reachable only through the Worker, so
  // the credential travels on an internal header and never on a public route.
  headers.set(INTERNAL_HEADERS.CREDENTIAL, credential);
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
    return relayErrorResponse('METHOD_NOT_ALLOWED', 'Only GET is allowed on this route');
  }

  const check = checkNavigationRequest(url);
  if (!check.ok) {
    return relayErrorResponse(check.code, check.message);
  }
  const form = check.value;

  const record = await lookupCapability(env, await capabilityHash(form.capability));
  if (record === null) {
    return relayErrorResponse('VALIDATION_FAILED', 'The capability is not known');
  }

  const payload: NavCommandPayload = { t: form.capability, params: form.params };
  if (form.command !== undefined) payload.cmd = form.command;
  if (form.seq !== undefined) payload.seq = form.seq;

  const stub = env.DEVICE_SESSION.get(env.DEVICE_SESSION.idFromName(record.deviceId));
  const response = await stub.fetch(
    new Request('https://device.internal/internal/nav', {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({
        payload,
        correlationId: `nav-${crypto.randomUUID().replace(/-/g, '')}`,
      }),
    }),
  );
  if (response.status !== 200) {
    // The device object already produced a relay error.
    return response;
  }

  const reply = (await response.json()) as NavReplyPayload;
  if (reply.body.length > LIMITS.MAX_NAV_REPLY_BYTES) {
    return relayErrorResponse('PAYLOAD_TOO_LARGE', 'The reply is larger than the relay allows');
  }
  return new Response(reply.body, {
    status: reply.http_status,
    headers: noStoreHeaders({ 'content-type': 'text/plain; charset=utf-8' }),
  });
}
