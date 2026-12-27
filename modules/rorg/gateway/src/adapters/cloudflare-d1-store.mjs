/**
 * Strongly consistent Cloudflare D1 adapter (`P3.3`, free tier per `D-RORG-05`).
 *
 * Expects schema from `migrations/0001_init.sql`.
 */

export function createD1Store(db) {
  function rowToCredential(row) {
    if (!row) return null;
    return {
      credentialId: row.credential_id,
      credentialVersion: row.credential_version,
      canonicalRepoId: row.canonical_repo_id,
      displayName: row.display_name,
      tokenType: row.token_type,
      expectedPermissions: JSON.parse(row.expected_permissions_json || '[]'),
      kekVersion: row.kek_version,
      wrappedDek: row.wrapped_dek,
      dekIv: row.dek_iv,
      patCiphertext: row.pat_ciphertext,
      patIv: row.pat_iv,
      status: row.status,
      probeStatus: row.probe_status,
      createdAt: row.created_at,
      updatedAt: row.updated_at,
      lastValidatedAt: row.last_validated_at,
      expiresAt: row.expires_at,
    };
  }

  function rowToGrant(row) {
    if (!row) return null;
    return {
      grantId: row.grant_id,
      taskId: row.task_id,
      gatewayId: row.gateway_id,
      canonicalRepoId: row.canonical_repo_id,
      visibility: row.visibility,
      credentialId: row.credential_id,
      credentialVersion: row.credential_version,
      ref: row.ref,
      baseSha: row.base_sha,
      allowedPaths: JSON.parse(row.allowed_paths_json || '[]'),
      permissions: JSON.parse(row.permissions_json || '["read"]'),
      routeMode: row.route_mode,
      tokenHash: row.token_hash,
      createdAt: row.created_at,
      expiresAt: row.expires_at,
      ttlSeconds: row.ttl_seconds,
      status: row.status,
    };
  }

  return {
    async getGatewayMeta() {
      const row = await db.prepare('SELECT * FROM gateway_meta WHERE id = 1').first();
      if (!row) return null;
      return {
        gatewayId: row.gateway_id,
        controlKeyId: row.control_key_id,
        wrappedControlKey: row.wrapped_control_key,
        controlKeyIv: row.control_key_iv,
        clientLabel: row.client_label,
        registeredAt: row.registered_at,
      };
    },

    async setGatewayMeta(meta) {
      await db
        .prepare(
          `INSERT INTO gateway_meta (id, gateway_id, control_key_id, wrapped_control_key, control_key_iv, client_label, registered_at)
           VALUES (1, ?, ?, ?, ?, ?, ?)
           ON CONFLICT(id) DO UPDATE SET
             control_key_id = excluded.control_key_id,
             wrapped_control_key = excluded.wrapped_control_key,
             control_key_iv = excluded.control_key_iv,
             client_label = excluded.client_label,
             registered_at = excluded.registered_at`,
        )
        .bind(
          meta.gatewayId,
          meta.controlKeyId,
          meta.wrappedControlKey,
          meta.controlKeyIv,
          meta.clientLabel,
          meta.registeredAt,
        )
        .run();
    },

    async consumeNonce(nonce, nowMs, windowMs) {
      await db.prepare('DELETE FROM control_nonces WHERE expires_at_ms <= ?').bind(nowMs).run();
      try {
        await db
          .prepare('INSERT INTO control_nonces (nonce, expires_at_ms) VALUES (?, ?)')
          .bind(nonce, nowMs + windowMs)
          .run();
        return true;
      } catch {
        return false;
      }
    },

    async getTransfer(transferId) {
      const row = await db
        .prepare('SELECT status_code, body_json FROM credential_transfers WHERE transfer_id = ?')
        .bind(transferId)
        .first();
      if (!row) return null;
      return { status: row.status_code, body: JSON.parse(row.body_json) };
    },

    async saveTransfer(transferId, responseSnapshot) {
      await db
        .prepare(
          `INSERT OR IGNORE INTO credential_transfers (transfer_id, status_code, body_json, created_at)
           VALUES (?, ?, ?, ?)`,
        )
        .bind(
          transferId,
          responseSnapshot.status,
          JSON.stringify(responseSnapshot.body),
          new Date().toISOString(),
        )
        .run();
    },

    async getCredential(credentialId) {
      const row = await db
        .prepare('SELECT * FROM credentials WHERE credential_id = ?')
        .bind(credentialId)
        .first();
      return rowToCredential(row);
    },

    async listCredentials() {
      const { results } = await db
        .prepare('SELECT * FROM credentials ORDER BY created_at DESC')
        .all();
      return (results ?? []).map(rowToCredential);
    },

    async saveCredential(c) {
      await db
        .prepare(
          `INSERT INTO credentials (
             credential_id, credential_version, canonical_repo_id, display_name, token_type,
             expected_permissions_json, kek_version, wrapped_dek, dek_iv, pat_ciphertext, pat_iv,
             status, probe_status, created_at, updated_at, last_validated_at, expires_at
           ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
           ON CONFLICT(credential_id) DO UPDATE SET
             credential_version = excluded.credential_version,
             display_name = excluded.display_name,
             kek_version = excluded.kek_version,
             wrapped_dek = excluded.wrapped_dek,
             dek_iv = excluded.dek_iv,
             pat_ciphertext = excluded.pat_ciphertext,
             pat_iv = excluded.pat_iv,
             status = excluded.status,
             probe_status = excluded.probe_status,
             updated_at = excluded.updated_at,
             last_validated_at = excluded.last_validated_at,
             expires_at = excluded.expires_at`,
        )
        .bind(
          c.credentialId,
          c.credentialVersion,
          c.canonicalRepoId,
          c.displayName,
          c.tokenType,
          JSON.stringify(c.expectedPermissions ?? []),
          c.kekVersion,
          c.wrappedDek,
          c.dekIv,
          c.patCiphertext,
          c.patIv,
          c.status,
          c.probeStatus,
          c.createdAt,
          c.updatedAt,
          c.lastValidatedAt,
          c.expiresAt,
        )
        .run();
    },

    async getGrantById(grantId) {
      const row = await db
        .prepare('SELECT * FROM grants WHERE grant_id = ?')
        .bind(grantId)
        .first();
      return rowToGrant(row);
    },

    async getGrantByTokenHash(tokenHash) {
      const row = await db
        .prepare('SELECT * FROM grants WHERE token_hash = ?')
        .bind(tokenHash)
        .first();
      return rowToGrant(row);
    },

    async listGrants({ taskId = null, status = null } = {}) {
      const clauses = [];
      const params = [];
      if (taskId) {
        clauses.push('task_id = ?');
        params.push(taskId);
      }
      if (status) {
        clauses.push('status = ?');
        params.push(status);
      }
      const where = clauses.length ? `WHERE ${clauses.join(' AND ')}` : '';
      const stmt = db.prepare(`SELECT * FROM grants ${where} ORDER BY created_at DESC`);
      const { results } = await (params.length ? stmt.bind(...params) : stmt).all();
      return (results ?? []).map(rowToGrant);
    },

    // Compare-and-set, so a slower suspend/resume can never overwrite a revocation.
    async transitionGrantStatus(grantId, fromStatus, toStatus) {
      const res = await db
        .prepare('UPDATE grants SET status = ? WHERE grant_id = ? AND status = ?')
        .bind(toStatus, grantId, fromStatus)
        .run();
      return (res.meta?.changes ?? 0) > 0;
    },

    async saveGrant(g) {
      await db
        .prepare(
          `INSERT INTO grants (
             grant_id, task_id, gateway_id, canonical_repo_id, visibility, credential_id,
             credential_version, ref, base_sha, allowed_paths_json, permissions_json,
             route_mode, token_hash, created_at, expires_at, ttl_seconds, status
           ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
           ON CONFLICT(grant_id) DO UPDATE SET status = excluded.status`,
        )
        .bind(
          g.grantId,
          g.taskId,
          g.gatewayId,
          g.canonicalRepoId,
          g.visibility,
          g.credentialId,
          g.credentialVersion,
          g.ref,
          g.baseSha,
          JSON.stringify(g.allowedPaths),
          JSON.stringify(g.permissions),
          g.routeMode,
          g.tokenHash,
          g.createdAt,
          g.expiresAt,
          g.ttlSeconds,
          g.status,
        )
        .run();
    },

    async revokeGrantsByCredential(credentialId, { onlyBelowVersion = null } = {}) {
      const stmt =
        onlyBelowVersion !== null
          ? db
              .prepare(
                `UPDATE grants SET status = 'REVOKED'
                 WHERE credential_id = ? AND credential_version < ? AND status IN ('ACTIVE', 'SUSPENDED')`,
              )
              .bind(credentialId, onlyBelowVersion)
          : db
              .prepare(
                `UPDATE grants SET status = 'REVOKED'
                 WHERE credential_id = ? AND status IN ('ACTIVE', 'SUSPENDED')`,
              )
              .bind(credentialId);
      const res = await stmt.run();
      return res?.meta?.changes ?? 0;
    },

    async checkRateLimit(key, limit, nowMs, windowMs) {
      const row = await db
        .prepare('SELECT window_start_ms, count FROM rate_windows WHERE bucket_key = ?')
        .bind(key)
        .first();
      if (!row || nowMs - row.window_start_ms >= windowMs) {
        await db
          .prepare(
            `INSERT INTO rate_windows (bucket_key, window_start_ms, count)
             VALUES (?, ?, 1)
             ON CONFLICT(bucket_key) DO UPDATE SET window_start_ms = excluded.window_start_ms, count = 1`,
          )
          .bind(key, nowMs)
          .run();
        return { allowed: true, retryAfterSeconds: 0 };
      }
      if (row.count >= limit) {
        const retryAfterSeconds = Math.max(1, Math.ceil((row.window_start_ms + windowMs - nowMs) / 1000));
        return { allowed: false, retryAfterSeconds };
      }
      await db
        .prepare('UPDATE rate_windows SET count = count + 1 WHERE bucket_key = ?')
        .bind(key)
        .run();
      return { allowed: true, retryAfterSeconds: 0 };
    },

    async recordAudit(event) {
      await db
        .prepare(
          `INSERT INTO audit_events (
             timestamp, request_id, gateway_id, event_type, outcome, http_status,
             task_id, grant_id, credential_id, canonical_repo_id, base_sha, path,
             route_mode, error_code
           ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        )
        .bind(
          event.timestamp,
          event.requestId,
          event.gatewayId,
          event.eventType,
          event.outcome,
          event.httpStatus,
          event.taskId,
          event.grantId,
          event.credentialId,
          event.canonicalRepoId,
          event.baseSha,
          event.path,
          event.routeMode,
          event.errorCode,
        )
        .run();
    },
  };
}
