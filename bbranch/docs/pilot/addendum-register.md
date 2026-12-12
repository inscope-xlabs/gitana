# Build Branch unified pilot: addendum register

Corrections and changes to [specification v2](unified-build-branch-pilot-architecture-specification-v2.md). The
specification file is not edited in place while the pilot runs; approved addenda are read with it.

## How to use it

- IDs are `ADD-nnn`, never reused. Anyone may propose; only the owner approves.
- **Status:** `Proposed` (not in force), `Approved` (in force), `Rejected`, `Folded in` (merged into a new version).
- State the section affected, the exact replacement text, the reason and the evidence.

## Summary

| ID | Title | Affects | Status | Blocks |
|---|---|---|---|---|
| ADD-001 | There are three contract models | §4 B9, §6.3 | Approved | P0.4, P2.1 |
| ADD-002 | The journal also records candidates | §4 B4, §14.1 | Approved | P0.5, P2.6 |
| ADD-003 | Acceptance if only one profile ships | §17.2 AC-01 | N/A (D-06 = A) | — |
| ADD-004 | Keystore-backed GitHub token (D-03 B) | §8.4, §8.5, CRD-1, P4.2 | Approved | P4.2 |

## Entries

### ADD-001: Three contract models

- **Reason:** specification §6.3 treats BTC 1.1 and 1.2 as `BuildTaskContract`. Version 1.2 is in fact a separate
  class, `bbranch/v31/contract/Btc12Contract`, holding a JSON document and its canonical bytes.
- **Replace** B9 with: "`TaskContract`, `BuildTaskContract` (BTC 1.1) and `Btc12Contract` (BTC 1.2) are separate
  models; `:bbranch` depends on no other Gitana module."
- **Add** to §6.3: "CON-1 and CON-2 apply to both BTC classes. Each keeps its own canonical byte form; both map to the
  one `TaskContract` subtype."
- **Decision:** Approved  
- **Date:** 2026-12-12

### ADD-002: Journal candidates

- **Reason:** B4 says the journal records only successes. `PatchApplicationService` also records a candidate commit
  before updating the ref.
- **Replace** B4 with: "The journal has no typed intent or outcome. Most entries mean success, but the patch path also
  records a candidate under the same `.done` name before the ref update."
- **Replace** the `operations/*.done` row of §14.1 with: "Classify by detail. A `COMMITTED:` entry, or a known success entry of the
  provisioner or committers, imports as `SUCCEEDED`; a `CANDIDATE:` or P1.2 intent entry imports as `OUTCOME_UNKNOWN`
  and is reconciled; an unrecognised entry is flagged. Nothing is assumed successful."
- **Decision:** Approved  
- **Date:** 2026-12-12

### ADD-003: AC-01 under a single profile

- **Reason:** AC-01 requires both profiles, while D-06 offers shipping one first.
- **If D-06 is B, replace** AC-01 with: "Several `single_branch` tasks are created and managed independently; existing
  dossier tasks are listed and readable."
- **Decision:** N/A (D-06 decided as A)  
- **Date:** 2026-12-12

### ADD-004: Keystore-backed GitHub token (implements D-03 B)

- **Reason:** Owner decided D-03 = B. Specification CRD-1 and §8.4/§8.5 currently state the token stays in memory
  only. A dedicated sub-phase is required before P4.2 can deliver credential-aware parking and resume.
- **Replace** CRD-1 with: "The GitHub token is stored in Keystore-backed private app storage (Android Keystore /
  EncryptedSharedPreferences or equivalent). It is independently revocable and rotatable. It is never placed in
  logs, URLs, query strings or command-line arguments. Background reconciliation of authenticated operations is
  permitted once the token is present."
- **Amend** §8.4 / §8.5: remove the assumption that authenticated work cannot resume unattended after process
  death; recovery may use the persisted token subject to the same access controls as foreground use.
- **New work package (proposed):** P4.0 — Token persistence and security review  
  - Deliver Keystore-backed storage, rotation/revocation, and the threat-model delta.  
  - Exit: security review recorded; CRD-1 satisfied; P4.2 unblocked.  
  - Standard: S2 before Phase 7.  
  - Depends on: P0.3 (threat model) and AUTH for the new package.
- **Decision:** Approved  
- **Date:** 2026-12-12
