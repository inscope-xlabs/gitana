# RORG v1: addendum register

Proposed or approved additions outside the authoritative plan [rorg-v1.md](../rorg-v1.md). The plan file is not edited for these items; approved addenda are read with it.

## How to use it

- IDs are `ADD-RORG-nnn`, never reused. Anyone may propose; only the owner approves.
- **Status:** `Proposed` (not in force), `Approved` (in force), `Rejected`, `Folded in` (merged into a new version), `Superseded`.
- State the section affected, the reason and the evidence. Do not invent approvals.

## Summary

| ID | Title | Affects | Status | Blocks |
|---|---|---|---|---|
| ADD-RORG-001 | Tiering, credential lifecycle, transfer gate and grant binding | §2, Phases 2 to 6, 8 | Approved | — |
| ADD-RORG-002 | Class B link delivery and snapshot deferral | §5, Phases 1, 3, 8, 9 | Approved | — |
| ADD-RORG-003 | Automatic task access and task-length link lifetime | §5, Phases 7, 8 | Approved | — |

## Entries

### ADD-RORG-001: Tiering, credential lifecycle, transfer gate and grant binding

**Status:** Approved by the owner, 2026-12-25. Read with the plan; where they differ, this addendum governs.

1. Base features operate on the Cloudflare free tier. Non-free components are used only if the user explicitly enables them (D-RORG-05).
2. The RORG UI stores the user's Cloudflare credentials and supports add, test, update, replace and revoke (D-RORG-06).
3. A long-lived PAT can be added to an existing gateway after provisioning, and later updated or revoked in the UI (D-RORG-08, 09).
4. **Mandatory:** PAT transfer fails closed. Refuse any token not shown to be read-only as permitted and scoped to the intended repository (D-RORG-10). No token can be shown to pass until RIR-006 is closed.
5. Task grants are not bound to an agent identity (D-RORG-07).

### ADD-RORG-002: Class B link delivery and snapshot deferral

**Status:** Approved by the owner, 2026-12-25. Read with the plan; where they differ, this addendum governs.

1. A Class B agent may receive its access link in ordinary chat (D-RORG-12). This is a narrow exception to the Phase 8 bar on bearer tokens in ordinary handoff text. The link must be read-only, revocable, pinned to one commit and approved paths, expire within 15 minutes, and be revoked when the task ends. It must not be placed in a publicly readable task README. All other Phase 8 protections stand.
2. Snapshots are deferred from v1 for now (D-RORG-03). Snapshot generation, retrieval, packaging, delivery and their tests are not v1 acceptance criteria. Class C agents use alternative handoff only (pasted or attached content), and environments with no viable method are reported as unsupported. Individual file retrieval is unaffected.

### ADD-RORG-003: Automatic task access and task-length link lifetime

**Status:** Approved by the owner, 2027-01-01. Read with the plan; where they differ, this addendum governs.

1. Build Branch adds a read-only access link to the handoff of every task when a gateway is available. The operator can turn this off for a task.
2. The link ends at the task deadline (`created_at` plus `max_duration_seconds`), with a ceiling of 24 hours. This replaces the 15-minute limit in ADD-RORG-002 item 1. The gateway default stays 15 minutes.
3. All other terms of ADD-RORG-002 item 1 stand: read-only, revocable, pinned to one commit and approved paths, revoked when the task ends, never committed and never in a publicly readable task README.
4. The usage pages on the task branch describe how to use a link and hold no link.

### ADD-RORG-004: Gateway read token and agent resilience

**Status:** Requested by the owner, 2027-01-01. Approved on merge. Where this differs from the plan or earlier addenda, this governs.

1. Every GitHub call is authenticated. A private grant uses its own credential; all other calls use the Worker Secret `RORG_GITHUB_READ_TOKEN`. Without it those calls fail closed.
2. The gateway token serves public repositories only. The gateway checks visibility (cached for up to 5 minutes) and answers `NOT_FOUND` for a private repository.
3. Link reads ignore `Authorization` headers, page large files, offer usage help and readable errors, and tolerate harmless path variants. Scope, pinning, expiry and read-only rules are unchanged.

## History

| Date | Change |
|---|---|
| 2026-12-25 | Register established empty. Authoritative plan left unchanged. |
| 2026-12-25 | ADD-RORG-001 added and approved. |
| 2026-12-25 | ADD-RORG-002 added and approved. |
| 2027-01-01 | ADD-RORG-003 added and approved. |
| 2027-01-01 | ADD-RORG-004 added. |
