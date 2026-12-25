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

## Entries

### ADD-RORG-001: Tiering, credential lifecycle, transfer gate and grant binding

**Status:** Approved by the owner, 2026-12-25. Read with the plan; where they differ, this addendum governs.

1. Base features operate on the Cloudflare free tier. Non-free components are used only if the user explicitly enables them (D-RORG-05).
2. The RORG UI stores the user's Cloudflare credentials and supports add, test, update, replace and revoke (D-RORG-06).
3. A long-lived PAT can be added to an existing gateway after provisioning, and later updated or revoked in the UI (D-RORG-08, 09).
4. **Mandatory:** PAT transfer fails closed. Refuse any token not shown to be read-only as permitted and scoped to the intended repository (D-RORG-10). No token can be shown to pass until RIR-006 is closed.
5. Task grants are not bound to an agent identity (D-RORG-07).

## History

| Date | Change |
|---|---|
| 2026-12-25 | Register established empty. Authoritative plan left unchanged. |
| 2026-12-25 | ADD-RORG-001 added and approved. |
