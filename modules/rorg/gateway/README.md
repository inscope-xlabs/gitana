# RORG Gateway Core v1 — Configuration Specification (`P3.4`)

This directory contains the independently deployable, read-only **Repository Operations Gateway (RORG)** service implementing Phase 3 (`modules/rorg/rorg-v1.md`) and the accepted Phase 1 contracts (`P1.1`–`P1.5` v1.0.0).

## Layout

| Path | Purpose |
|---|---|
| `src/gateway.mjs` | Hosting-independent router (`P3.1`) separating `/v1/health`, `/v1/admin/*`, `/v1/repo/*`, and `/v1/l/{token}/*`. |
| `src/control-plane.mjs` | Signed registration (`P1.2` §2.2), HMAC control plane (`P1.2` §2.1), credential provisioning/rotation/revocation, repo pre-grant lookups, and task grant lifecycle. |
| `src/data-plane.mjs` | Read-only `GET`/`HEAD` data plane following the exact 9-step check order (`P1.3` §6), pinned `baseSha`, strict path scope, and `501 SNAPSHOT_DEFERRED`. |
| `src/data-plane-text.mjs` | Lenient path input, text paging and the usage page for the data plane. |
| `src/github-adapter.mjs` | Read-only GitHub REST adapter (`P3.2`) restricted structurally to the `P1.2` §7 `GET` allowlist, 10 s timeout, authenticated reads, and streamed `format=raw`. |
| `src/crypto.mjs` | Web Crypto (`crypto.subtle`) envelope encryption (DEK wrapped by `RORG_KEK_V1` + AAD), control-key wrapping, HMAC-SHA256, and constant-time comparisons. |
| `src/validation.mjs` | Canonical repo/SHA/path normalization, segment-boundary prefix match, strict duplicate-key-rejecting JSON parser, fine-grained PAT check, and `/v1/l/<REDACTED>/` scrubber. |
| `src/adapters/cloudflare-d1-store.mjs` | Strongly consistent Cloudflare D1 adapter (`P3.3`, free tier per `D-RORG-05`). |
| `src/adapters/memory-store.mjs` | In-memory adapter used strictly by automated tests. |
| `src/worker.mjs` | Cloudflare Workers entrypoint binding Worker Secrets and `RORG_DB`. |
| `migrations/0001_init.sql` | Initial D1 schema. |
| `wrangler.toml` | Cloudflare Workers deployment template (zero secrets committed). |
| `test/gateway.test.mjs` | Automated API and security test suite (`P3.5`), zero external dependencies. |

## Required Worker Secret Bindings

Set strictly as **Cloudflare Worker Secrets** (never in `wrangler.toml`, KV, or D1):

| Secret Name | Format | Purpose |
|---|---|---|
| `RORG_GATEWAY_ID` | `gw_<id>` | Immutable gateway identifier verified on `/v1/admin/register` and every grant. |
| `RORG_GITHUB_READ_TOKEN` | fine-grained PAT, public repositories, read-only | Used for every GitHub call that has no grant credential. Required. |
| `RORG_KEK_V1` | 256-bit base64url (32 raw bytes) | Master Key Encryption Key wrapping per-credential DEKs and the control HMAC key. |
| `RORG_BOOTSTRAP_TOKEN_HASH` | 64-char lowercase hex SHA-256 | Hash of the one-time bootstrap bearer token for `/v1/admin/register`. |
| `RORG_EXPECTED_CF_ACCOUNT_HASH` | 64-char lowercase hex SHA-256 | Hash of the owner's Cloudflare account ID returned by `/v1/admin/identity`. |

## Required D1 Binding

- Binding name: `RORG_DB`
- Initialize with: `migrations/0001_init.sql`
- Free-tier strongly consistent storage (`D-RORG-05`).

## Enforced Security & Free-Tier Invariants

- **Fail-closed `RIR-006` transfer gate (`D-RORG-10`):** The default `patTransferVerifier` rejects all live PAT transfers with `403 PAT_VALIDATION_FAILED` until real-token non-mutating write probes and repository-scope tests pass and the owner accepts probe limits.
- **Default-deny data plane (`RIR-009`):** Both public and private repository reads require a valid, active, un-expired grant (`401 GRANT_MISSING` otherwise).
- **Read-only boundary:** `POST`/`PUT`/`PATCH`/`DELETE` and mutating `X-HTTP-Method-Override` headers return `405 METHOD_NOT_ALLOWED`.
- **Snapshots deferred (`D-RORG-03` B, `ADD-RORG-002`):** `/v1/repo/snapshot` and `/v1/l/{token}/snapshot` always return `501 SNAPSHOT_DEFERRED`.
- **Class B link limit (`D-RORG-12`):** `routeMode: "link"` enforces `ttlSeconds` in `1..86400` (default `900`, ADD-RORG-003), ignores `Authorization` headers, rejects `direct` tokens (`403 ROUTE_MISMATCH`), and redacts tokens from audit logs.
- **Zero-secret audit events (`P1.3` §7):** No PATs, grant tokens, link tokens, KEKs, wrapped DEKs, or file contents are logged or returned in errors.
- **Free-tier bounds (`P1.2` §6):** 64 KiB control body cap, 1 MiB whole-file JSON cap (paged reads up to 5 MiB), 5 MiB raw streaming file cap, 50/100 directory listing page cap, 10 s upstream timeout, 30 req/min admin cap, 60 req/min per-grant cap.

## Local Verification

Requires Node.js 22+ (uses built-in Web Crypto and `node:test`, zero npm install):

```bash
npm test
```

## Remaining Deployment-Only Checks

- `RIR-008`: Measure actual Cloudflare Workers free-tier CPU (`10 ms`) and subrequest (`50`) usage from a deployed Worker.
- `RIR-013`: Confirm authenticated GitHub reads from a deployed Worker with `RORG_GITHUB_READ_TOKEN` set.
- `RIR-006`: Execute disposable-repo real-token write probes and repo-scope checks before enabling live PAT transfer.
