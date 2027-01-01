/**
 * RORG Gateway Core v1 (`P3.1`) — hosting-independent request router.
 *
 * All platform specifics (Cloudflare Workers, D1, secrets, fetch, clock) are
 * injected via narrow ports per P1.1 §4.1.
 */

import { createUuid } from './crypto.mjs';
import { defaultFailClosedPatVerifier, handleControlPlane } from './control-plane.mjs';
import { handleDataPlane } from './data-plane.mjs';
import { createGitHubReadOnlyAdapter } from './github-adapter.mjs';
import { errorResponse, jsonResponse } from './response.mjs';
import { API_VERSION, ERROR_CODES } from './types.mjs';

export function createRorgGateway({
  store,
  secrets,
  provider = createGitHubReadOnlyAdapter(),
  clock = () => Date.now(),
  patTransferVerifier = defaultFailClosedPatVerifier,
  requireHttps = true,
}) {
  return {
    async fetch(request) {
      try {
        return await route(request);
      } catch {
        return errorResponse({
          status: 500,
          code: ERROR_CODES.INTERNAL_ERROR,
          message: 'The gateway failed to handle the request. Retry once.',
          requestId: `req_${createUuid().replace(/-/g, '')}`,
          retryable: true,
        });
      }
    },
  };

  async function route(request) {
    const requestId = `req_${createUuid().replace(/-/g, '')}`;
    let url;
    try {
      url = new URL(request.url);
    } catch {
      return errorResponse({
        status: 400,
        code: ERROR_CODES.INVALID_REQUEST,
        message: 'Malformed request URL.',
        requestId,
      });
    }

    // Enforce HTTPS transport (P1.2 §1)
    if (requireHttps && url.protocol !== 'https:') {
      return errorResponse({
        status: 400,
        code: ERROR_CODES.INVALID_REQUEST,
        message: 'HTTPS (TLS 1.2+) is required.',
        requestId,
      });
    }

    const path = url.pathname;
    const method = request.method.toUpperCase();

    // Unauthenticated liveness probe (zero sensitive metadata, P1.2 §3.1)
    if (path === '/v1/health') {
      if (method !== 'GET' && method !== 'HEAD') {
        return errorResponse({
          status: 405,
          code: ERROR_CODES.METHOD_NOT_ALLOWED,
          message: 'Only GET/HEAD allowed on /v1/health.',
          requestId,
          extraHeaders: { Allow: 'GET, HEAD' },
        });
      }
      const { response } = jsonResponse(
        { status: 'ok', apiVersion: API_VERSION, snapshotsSupported: false },
        { status: 200, requestId },
      );
      return method === 'HEAD' ? new Response(null, { status: 200, headers: response.headers }) : response;
    }

    // Control & provisioning plane: /v1/admin/*
    if (path.startsWith('/v1/admin/')) {
      return handleControlPlane({
        request,
        url,
        requestId,
        store,
        secrets,
        provider,
        clock,
        patTransferVerifier,
        gatewayOrigin: url.origin,
      });
    }

    // Data plane (RORG-DIRECT): /v1/repo/*
    if (path.startsWith('/v1/repo/')) {
      return handleDataPlane({
        request,
        url,
        requestId,
        store,
        secrets,
        provider,
        clock,
        routeMode: 'direct',
        subPath: path.slice('/v1/repo'.length),
      });
    }

    // Data plane (RORG-LINK, Class B, D-RORG-12): /v1/l/{link_token}/*
    const linkMatch = path.match(/^\/v1\/l\/([^/]+)(\/.*)?$/);
    if (linkMatch) {
      return handleDataPlane({
        request,
        url,
        requestId,
        store,
        secrets,
        provider,
        clock,
        routeMode: 'link',
        subPath: linkMatch[2] ?? '/',
        linkToken: linkMatch[1],
      });
    }

    return errorResponse({
      status: 404,
      code: ERROR_CODES.NOT_FOUND,
      message: 'Route not found.',
      requestId,
    });
  }
}
