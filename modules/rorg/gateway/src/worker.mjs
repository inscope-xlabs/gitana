/**
 * Cloudflare Workers deployment adapter (`P3.3`) for RORG Gateway Core v1.
 *
 * Required Worker Secret bindings (never stored in wrangler.toml, KV, or D1):
 *   - RORG_GATEWAY_ID               : immutable gateway ID (`gw_<id>`)
 *   - RORG_KEK_V1                   : 256-bit base64url AES-256-GCM Key Encryption Key
 *   - RORG_BOOTSTRAP_TOKEN_HASH     : lowercase hex SHA-256 of one-time bootstrap token
 *   - RORG_EXPECTED_CF_ACCOUNT_HASH : lowercase hex SHA-256 of owner's CF account ID
 *
 * Required D1 binding (free tier, strongly consistent):
 *   - RORG_DB                       : D1 database initialized with `migrations/0001_init.sql`
 */

import { createD1Store } from './adapters/cloudflare-d1-store.mjs';
import { base64UrlToBytes } from './crypto.mjs';
import { createRorgGateway } from './gateway.mjs';
import { createGitHubPatVerifier } from './pat-verifier.mjs';
import { errorResponse } from './response.mjs';
import { ERROR_CODES } from './types.mjs';

export default {
  async fetch(request, env) {
    const gatewayId = env?.RORG_GATEWAY_ID;
    const kekBytes = base64UrlToBytes(env?.RORG_KEK_V1);
    const bootstrapTokenHash = env?.RORG_BOOTSTRAP_TOKEN_HASH;
    const expectedAccountHash = env?.RORG_EXPECTED_CF_ACCOUNT_HASH ?? null;
    const db = env?.RORG_DB;

    if (!gatewayId || !kekBytes || kekBytes.byteLength !== 32 || !bootstrapTokenHash || !db) {
      return errorResponse({
        status: 500,
        code: ERROR_CODES.UPSTREAM_ERROR,
        message: 'Gateway Worker bindings are incomplete or invalid.',
        requestId: `req_${crypto.randomUUID().replace(/-/g, '')}`,
      });
    }

    const gateway = createRorgGateway({
      store: createD1Store(db),
      secrets: {
        gatewayId,
        kekBytes,
        kekVersion: 'v1',
        bootstrapTokenHash,
        expectedAccountHash,
      },
      patTransferVerifier: createGitHubPatVerifier(),
    });

    return gateway.fetch(request);
  },
};
