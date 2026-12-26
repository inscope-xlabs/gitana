-- RORG Gateway Core v1 — Cloudflare D1 Schema (Free Tier, D-RORG-05)
-- Stores encrypted PAT envelopes (DEK wrapped by Worker Secret RORG_KEK_V1),
-- SHA-256 hashes of grant tokens (never plaintext), replay nonces, rate windows,
-- and zero-secret structured audit events.

CREATE TABLE IF NOT EXISTS gateway_meta (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  gateway_id TEXT NOT NULL,
  control_key_id TEXT NOT NULL,
  wrapped_control_key TEXT NOT NULL,
  control_key_iv TEXT NOT NULL,
  client_label TEXT,
  registered_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS control_nonces (
  nonce TEXT PRIMARY KEY,
  expires_at_ms INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_control_nonces_exp ON control_nonces(expires_at_ms);

CREATE TABLE IF NOT EXISTS credentials (
  credential_id TEXT PRIMARY KEY,
  credential_version INTEGER NOT NULL DEFAULT 1,
  canonical_repo_id TEXT NOT NULL,
  display_name TEXT NOT NULL,
  token_type TEXT NOT NULL,
  expected_permissions_json TEXT NOT NULL DEFAULT '[]',
  kek_version TEXT NOT NULL,
  wrapped_dek TEXT,
  dek_iv TEXT,
  pat_ciphertext TEXT,
  pat_iv TEXT,
  status TEXT NOT NULL,
  probe_status TEXT NOT NULL,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  last_validated_at TEXT,
  expires_at TEXT
);
CREATE INDEX IF NOT EXISTS idx_credentials_repo ON credentials(canonical_repo_id, status);

CREATE TABLE IF NOT EXISTS credential_transfers (
  transfer_id TEXT PRIMARY KEY,
  status_code INTEGER NOT NULL,
  body_json TEXT NOT NULL,
  created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS grants (
  grant_id TEXT PRIMARY KEY,
  task_id TEXT NOT NULL,
  gateway_id TEXT NOT NULL,
  canonical_repo_id TEXT NOT NULL,
  visibility TEXT NOT NULL,
  credential_id TEXT,
  credential_version INTEGER,
  ref TEXT,
  base_sha TEXT NOT NULL,
  allowed_paths_json TEXT NOT NULL,
  permissions_json TEXT NOT NULL,
  route_mode TEXT NOT NULL,
  token_hash TEXT NOT NULL UNIQUE,
  created_at TEXT NOT NULL,
  expires_at TEXT NOT NULL,
  ttl_seconds INTEGER NOT NULL,
  status TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_grants_task ON grants(task_id);
CREATE INDEX IF NOT EXISTS idx_grants_cred ON grants(credential_id, credential_version);

CREATE TABLE IF NOT EXISTS rate_windows (
  bucket_key TEXT PRIMARY KEY,
  window_start_ms INTEGER NOT NULL,
  count INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS audit_events (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  timestamp TEXT NOT NULL,
  request_id TEXT NOT NULL,
  gateway_id TEXT NOT NULL,
  event_type TEXT NOT NULL,
  outcome TEXT NOT NULL,
  http_status INTEGER NOT NULL,
  task_id TEXT,
  grant_id TEXT,
  credential_id TEXT,
  canonical_repo_id TEXT,
  base_sha TEXT,
  path TEXT,
  route_mode TEXT,
  error_code TEXT
);
CREATE INDEX IF NOT EXISTS idx_audit_ts ON audit_events(timestamp DESC);
