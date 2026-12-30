# RORG v1 Release Readiness Report

**Deliverable:** P9.5 ([`plan-completion-register.md`](plan-completion-register.md))  
**Status:** In review  
**Version:** 1.0.0 · **Date:** 2026-12-29  
**Authoritative plan:** [`modules/rorg/rorg-v1.md`](../rorg-v1.md) (Milestones M1–M4 & Production Release Gates A–C)  
**Companion deliverables:** [`P9.1 Security Assessment`](rorg-security-assessment-v1.md) · [`P9.2 E2E Test Report`](rorg-e2e-integration-test-report-v1.md) · [`P9.3 Deployment Guide`](rorg-deployment-and-installation-guide-v1.md) · [`P9.4 Agent Access Guide`](rorg-agent-access-guide-v1.md)

---

## 1. Release Verdict

> **Verdict: NO-GO for unconditional production release (GO for controlled owner pilot after redeploy).**

All automated RORG tests pass (**192/192** across 40 suites: `41/41` Node.js gateway, `144/144` `:rorg`, `3/3` `:bbranch` RORG, `4/4` `:app` RORG), the read-only PAT verifier is implemented and bundled in the APK (`RIR-006` closed 2026-12-29), and all 15 Gate C security scenarios in [`rorg-threat-model-v1.md`](rorg-threat-model-v1.md) §6 are covered by automated tests.

Unconditional production release **remains blocked** until the owner executes the live Cloudflare redeploy and private-repository validation checks listed in §5 below.

---

## 2. Milestone Summary (M1–M4)

| Milestone | Phases | Status | Key Evidence / Limits |
|---|---|---|---|
| **M1 — Foundation** | 1–3 | `Done` | `#160`; accepted P1.1–P1.5 contracts, Credential Vault, Gateway Core. `RIR-006` closed 2026-12-29; `RIR-008`, `RIR-009`, `RIR-013` still open. |
| **M2 — Installation** | 4–5 | `Done` | `#167`; 8-step orchestrator, D1 adapter, bundle SHA-256 manifest, provisioning/revocation lifecycle. `CR-RORG-003` proposed; `RIR-028` open. |
| **M3 — Integration** | 6–8 | `Done` | `#166`; task-scoped grants, `RorgTaskAccess` / `RorgAccessDialog` wiring (`RIR-029` closed), `RORG-DIRECT` / `RORG-LINK` / `RORG-PASTE`. Snapshots & connectors deferred. |
| **M4 — Production Readiness** | 9 | `In review` | `P9.1`–`P9.5` drafted 2026-12-29; `security-phase9.test.mjs` added (`41/41` gateway, `151/151` Kotlin RORG tests pass). Live private-repo & PR sign-off pending. |

---

## 3. Production Release Gates (`rorg-v1.md` lines 881–891)

| Gate | Requirement | Status | Blocker(s) |
|---|---|---|---|
| **Gate A — Deployment readiness** | Independent install & provisioning in user's Cloudflare account with secure credential transfer | **Partial / Open** | First-time public install passed (2026-12-28). **Missing:** redeploy with `pat-verifier.mjs`, live private PAT transfer, `keep_bindings` redeploy check (`RIR-015`), lost-`201` recovery check, free-tier CPU/subrequest measurement on larger files (`RIR-008`). |
| **Gate B — Functional readiness** | Public and private access, task authorization, Build Branch & GitBridge end to end | **Partial / Open** | Public link-mode + paste-mode SHA-256 + restart persistence passed (2026-12-28). **Missing:** live private-repo `direct`/`link`/`paste`, bridge sessions, task-end revocation, `RIR-013` rate-limit decision, `RIR-030` pre-grant visibility/path check. |
| **Gate C — Security readiness** | Read-only enforcement, credential isolation, task isolation, and revocation pass security testing | **Automated Pass; Live Pending** | All 15 §6 scenarios pass locally (`P9.1`). **Missing:** live `RIR-009` test with a stored PAT, live rotation/revocation check, `CR-RORG-003` approval, disposition of `RIR-031` (`redirect: 'follow'`) & `RIR-032` (`decodeURIComponent` / `410` parity). |

---

## 4. Open Issue & Change Request Disposition

| ID | Severity | Status | Disposition for v1 Release |
|---|---|---|---|
| `RIR-009` | High | Open | **Release blocker (Gate C):** verify live deployed gateway with a stored PAT refuses ungranted private reads (`401 GRANT_MISSING`). |
| `RIR-003` | Medium | Open | All automated tests exist across Phases 6–8; close after PR review & live `direct`/`link`/`paste` check. |
| `RIR-004` | Medium | Open | Envelope encryption & HMAC transfer verified in tests; close after live private PAT transfer. |
| `RIR-008` | Medium | Open | Snapshots deferred (`D-RORG-03` B); measure subrequests and larger files on Cloudflare free tier or accept current scope. |
| `RIR-013` | Medium | Open | Observed once live (2026-12-28); owner to decide retry guidance or public-repo token support (`pat-verifier` currently blocks public repos). |
| `RIR-030` | Medium | Open | Recommended fix before broad use: pre-check visibility and path existence in `RorgAccessDialog`. |
| `RIR-014`–`RIR-027` | High–Low | Open | Fixed in code & unit tests (`#167`); remain open pending PR/CI reference and targeted live/on-device confirmation. |
| `RIR-028` | Low | Open | Coding Standard 1 deviations (no Hilt/Koin, flat UI state, >500 L files in Phases 4–5); owner accept or schedule refactor. |
| `RIR-031` | Low | Open | **New (Phase 9 audit):** `github-adapter.mjs` uses `redirect: 'follow'` (unlike `pat-verifier.mjs` `'manual'`); align in hardening PR. |
| `RIR-032` | Low | Open | **New (Phase 9 audit):** wrap `decodeURIComponent` + `isSafeId` on 4 control-plane ID routes; align `410` Issues message in `pat-verifier.mjs`. |
| `CR-RORG-003` | — | Proposed | Owner decision needed to add pre-auth `20/min` IP rate limit and `403` revoked-`PUT` refusal to `rorg-api-contract-v1.md`. |

---

## 5. Owner Go / No-Go Sign-Off Checklist

Before promoting RORG v1 to `Done` and closing Gates A, B, and C:

- [ ] Build & install latest APK (includes `pat-verifier.mjs` in `assets/rorg_gateway/`) and **redeploy** the live Cloudflare Worker (confirm existing secrets survive `keep_bindings`, `RIR-015`).
- [ ] Run live **private-repository** end-to-end test: provision single-repo read-only fine-grained PAT (`CR-RORG-004`), verify over-scoped/write PAT refusal, verify ungranted private read returns `401 GRANT_MISSING` (`RIR-009`), test `direct`, `link` (`<= 900 s`), and `paste` (SHA-256), rotate PAT (`PUT`), and revoke PAT (`POST .../revoke`).
- [ ] Test a **GitBridge session** grant and verify automatic revocation/suspension after ending/pausing a task or session (including reconnect retry).
- [ ] Measure Cloudflare free-tier CPU & subrequests for a multi-entry `/tree` and a larger `/file` (`RIR-008`), and record `RIR-013` public-repo rate-limit behavior.
- [ ] Decide on `CR-RORG-003`, `RIR-028`, `RIR-030`, `RIR-031`, and `RIR-032`.
- [ ] Record owner approval date & PR link in [`plan-completion-register.md`](plan-completion-register.md) to move `P9.1`–`P9.5` and Gates A–C to `Done`.

## 6. Deferred v1 Scope (By Approved Decision)

- **Repository snapshots (`P8.3`):** `501 SNAPSHOT_DEFERRED` (`D-RORG-03` B, `ADD-RORG-002`).
- **Connector-mediated access (`P8.2`):** `NO_VIABLE_PATH` (`CONNECTOR_DEFERRED`, `P1.1` §7).
- **Agent-class auto-selection UI:** `AgentRouteSelector` exists in `:rorg` but has no app selector UI yet (owner picks direct/link/paste in `RorgAccessDialog`).
