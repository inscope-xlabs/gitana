/**
 * Cloudflare Workers deployment adapter (`P3.3`) for RORG Gateway Core v1.
 *
 * Required Worker Secret bindings (never stored in wrangler.toml, KV, or D1):
 *   - RORG_GATEWAY_ID               : immutable gateway ID (`gw_<id>`)
 *   - RORG_KEK_V1                   : 256-bit base64url AES-256-GCM Key Encryption Key
 *   - RORG_BOOTSTRAP_TOKEN_HASH     : lowercase hex SHA-256 of one-time bootstrap token
 *   - RORG_EXPECTED_CF_ACCOUNT_HASH : lowercase hex SHA-256 of owner's CF account ID
 *   - RORG_GITHUB_READ_TOKEN        : fine-grained PAT, public repositories, read-only;
 *                                     used for every GitHub call without a grant PAT
 *
 * Required D1 binding (free tier, strongly consistent):
 *   - RORG_DB                       : D1 database initialized with `migrations/0001_init.sql`
 */

import { createD1Store } from './adapters/cloudflare-d1-store.mjs';
import { base64UrlToBytes } from './crypto.mjs';
import { createRorgGateway } from './gateway.mjs';
import { createGitHubReadOnlyAdapter } from './github-adapter.mjs';
import { createGitHubPatVerifier } from './pat-verifier.mjs';
import { errorResponse } from './response.mjs';
import { ERROR_CODES } from './types.mjs';

// One adapter per isolate, so the public-repository check is cached across requests.
let cached = null;

function providerFor(gatewayToken) {
  if (!cached || cached.gatewayToken !== gatewayToken) {
    cached = { gatewayToken, provider: createGitHubReadOnlyAdapter({ gatewayToken, requireToken: true }) };
  }
  return cached.provider;
}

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
      provider: providerFor(env.RORG_GITHUB_READ_TOKEN?.trim() || null),
      patTransferVerifier: createGitHubPatVerifier(),
    });

    return gateway.fetch(request);
  },
};
