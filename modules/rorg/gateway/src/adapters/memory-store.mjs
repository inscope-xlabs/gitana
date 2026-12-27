/**
 * In-memory StateStorePort, RateLimitPort, and AuditPort implementation.
 *
 * Used strictly by automated unit/integration tests (`P3.5`).
 */

export function createMemoryStore() {
  let meta = null;
  const nonces = new Map(); // nonce -> expiresAtMs
  const credentials = new Map(); // credentialId -> record
  const transfers = new Map(); // transferId -> { status, body }
  const grants = new Map(); // grantId -> record
  const grantTokenIndex = new Map(); // tokenHash -> grantId
  const rateWindows = new Map(); // key -> { windowStartMs, count }
  const auditEvents = [];

  return {
    auditEvents,

    // --- Gateway registration metadata ---
    async getGatewayMeta() {
      return meta ? { ...meta } : null;
    },
    async setGatewayMeta(nextMeta) {
      meta = { ...nextMeta };
    },

    // --- Control-plane replay nonces ---
    async consumeNonce(nonce, nowMs, windowMs) {
      for (const [k, exp] of nonces.entries()) {
        if (exp <= nowMs) nonces.delete(k);
      }
      if (nonces.has(nonce)) return false;
      nonces.set(nonce, nowMs + windowMs);
      return true;
    },

    // --- Provisioned credentials ---
    async getTransfer(transferId) {
      const hit = transfers.get(transferId);
      return hit ? structuredClone(hit) : null;
    },
    async saveTransfer(transferId, responseSnapshot) {
      transfers.set(transferId, structuredClone(responseSnapshot));
    },
    async getCredential(credentialId) {
      const c = credentials.get(credentialId);
      return c ? structuredClone(c) : null;
    },
    async listCredentials() {
      return [...credentials.values()].map((c) => structuredClone(c));
    },
    async saveCredential(record) {
      credentials.set(record.credentialId, structuredClone(record));
    },

    // --- Task grants ---
    async getGrantById(grantId) {
      const g = grants.get(grantId);
      return g ? structuredClone(g) : null;
    },
    async getGrantByTokenHash(tokenHash) {
      const id = grantTokenIndex.get(tokenHash);
      if (!id) return null;
      return this.getGrantById(id);
    },
    async listGrants({ taskId = null, status = null } = {}) {
      return [...grants.values()]
        .filter((g) => (!taskId || g.taskId === taskId) && (!status || g.status === status))
        .map((g) => structuredClone(g));
    },
    async transitionGrantStatus(grantId, fromStatus, toStatus) {
      const g = grants.get(grantId);
      if (!g || g.status !== fromStatus) return false;
      grants.set(grantId, { ...g, status: toStatus });
      return true;
    },
    async saveGrant(record) {
      grants.set(record.grantId, structuredClone(record));
      grantTokenIndex.set(record.tokenHash, record.grantId);
    },
    async revokeGrantsByCredential(credentialId, { onlyBelowVersion = null } = {}) {
      let count = 0;
      for (const [id, g] of grants.entries()) {
        if (g.credentialId !== credentialId) continue;
        if (onlyBelowVersion !== null && g.credentialVersion >= onlyBelowVersion) continue;
        if (g.status === 'ACTIVE' || g.status === 'SUSPENDED') {
          grants.set(id, { ...g, status: 'REVOKED' });
          count++;
        }
      }
      return count;
    },

    // --- Rate limiting ---
    async checkRateLimit(key, limit, nowMs, windowMs) {
      const bucket = rateWindows.get(key);
      if (!bucket || nowMs - bucket.windowStartMs >= windowMs) {
        rateWindows.set(key, { windowStartMs: nowMs, count: 1 });
        return { allowed: true, retryAfterSeconds: 0 };
      }
      if (bucket.count >= limit) {
        const retryAfterSeconds = Math.max(1, Math.ceil((bucket.windowStartMs + windowMs - nowMs) / 1000));
        return { allowed: false, retryAfterSeconds };
      }
      bucket.count++;
      return { allowed: true, retryAfterSeconds: 0 };
    },

    // --- Audit log ---
    async recordAudit(event) {
      auditEvents.push(structuredClone(event));
    },
  };
}
